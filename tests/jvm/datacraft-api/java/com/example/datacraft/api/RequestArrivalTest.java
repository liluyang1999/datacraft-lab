package com.example.datacraft.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.engine.DataJob;
import com.example.datacraft.engine.JobExecutionRequest;
import com.example.datacraft.engine.JobExecutionResult;
import com.example.datacraft.engine.JobRegistry;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * How long a request may take to arrive, and that the limit ends there: it must neither leave a
 * half-sent request waiting nor cut off the run a complete request asked for. The JDK reads the
 * limit once per process, so the module's build sets it for the whole test JVM.
 */
@Timeout(30)
class RequestArrivalTest {

  private static final int LIMIT_SECONDS = 2;

  @BeforeAll
  static void theBuildSetsTheLimitBeforeTheFirstServerStarts() {
    assertEquals(
        Integer.toString(LIMIT_SECONDS),
        System.getProperty(EngineHttpServer.REQUEST_ARRIVAL_PROPERTY),
        "run this class through Maven, whose surefire configuration sets the limit");
  }

  @Test
  void aRequestThatNeverFinishesArrivingIsClosedAndHoldsNoPlace() throws Exception {
    AtomicInteger runs = new AtomicInteger();
    try (HttpClient client = HttpClient.newHttpClient();
        EngineHttpServer server = start(new PausingJob(runs, Duration.ZERO))) {
      URI root = server.uri("/");
      try (Socket headers = new Socket(root.getHost(), root.getPort());
          Socket body = new Socket(root.getHost(), root.getPort())) {
        long sent = System.nanoTime();
        write(headers, "GET /health HTTP/1.1\r\nHost: localhost\r\nX-Unfinished: ");
        write(
            body,
            "POST /jobs/pause/runs HTTP/1.1\r\nHost: localhost\r\nContent-Length: 10\r\n\r\nabc");

        // The only place is free while the body is still outstanding.
        assertEquals(200, run(client, server, HttpRequest.BodyPublishers.noBody()).statusCode());

        assertClosedWithoutAnswer(headers);
        assertClosedWithoutAnswer(body);
        Duration waited = Duration.ofNanos(System.nanoTime() - sent);
        assertTrue(waited.compareTo(Duration.ofSeconds(LIMIT_SECONDS + 8)) < 0, "took " + waited);
        assertEquals(1, runs.get(), "the unfinished request must not have run");
      }
    }
  }

  @Test
  void aRunLongerThanTheLimitAnswersAlthoughItsRequestCarriedABody() throws Exception {
    AtomicInteger runs = new AtomicInteger();
    Duration longerThanTheLimit = Duration.ofSeconds(LIMIT_SECONDS).plusMillis(2_500);
    try (HttpClient client = HttpClient.newHttpClient();
        EngineHttpServer server = start(new PausingJob(runs, longerThanTheLimit))) {
      HttpResponse<String> response =
          run(client, server, HttpRequest.BodyPublishers.ofString("{\"ignored\":true}"));

      assertEquals(200, response.statusCode(), response.body());
      assertEquals(1, runs.get());
    }
  }

  @Test
  void aBodyBeyondTheBoundGets413AndRunsNothing() throws Exception {
    AtomicInteger runs = new AtomicInteger();
    byte[] largest = new byte[EngineHttpServer.MAX_IGNORED_BODY_BYTES];
    try (HttpClient client = HttpClient.newHttpClient();
        EngineHttpServer server = start(new PausingJob(runs, Duration.ZERO))) {
      HttpResponse<String> refused =
          run(
              client,
              server,
              HttpRequest.BodyPublishers.ofByteArrays(List.of(largest, new byte[] {'x'})));

      assertEquals(413, refused.statusCode());
      assertEquals("{\"error\":\"request_too_large\"}", refused.body());
      assertEquals(0, runs.get());

      HttpResponse<String> accepted =
          run(client, server, HttpRequest.BodyPublishers.ofByteArray(largest));
      assertEquals(200, accepted.statusCode(), accepted.body());
      assertEquals(1, runs.get());
    }
  }

  private static EngineHttpServer start(DataJob job) throws IOException {
    JobRegistry registry = new JobRegistry();
    registry.register(job);
    return EngineHttpServer.start(
        EngineHttpServerConfig.localEphemeral().withMaxConcurrentRuns(1), registry);
  }

  private static HttpResponse<String> run(
      HttpClient client, EngineHttpServer server, HttpRequest.BodyPublisher body)
      throws IOException, InterruptedException {
    return client.send(
        HttpRequest.newBuilder(server.uri("/jobs/pause/runs"))
            .timeout(Duration.ofSeconds(15))
            .POST(body)
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private static void write(Socket socket, String text) throws IOException {
    socket.setSoTimeout(15_000);
    socket.getOutputStream().write(text.getBytes(StandardCharsets.US_ASCII));
    socket.getOutputStream().flush();
  }

  /** The end of the stream, or a reset when the server closed with unread bytes of ours. */
  private static void assertClosedWithoutAnswer(Socket socket) throws IOException {
    try {
      assertEquals(-1, socket.getInputStream().read());
    } catch (SocketException reset) {
      assertNotNull(reset.getMessage());
    }
  }

  private record PausingJob(AtomicInteger runs, Duration pause) implements DataJob {
    @Override
    public String name() {
      return "pause";
    }

    @Override
    public String description() {
      return "waits, then succeeds";
    }

    @Override
    public JobExecutionResult run(JobExecutionRequest request) {
      runs.incrementAndGet();
      try {
        Thread.sleep(pause);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return JobExecutionResult.failure(
            request.jobName(), "interrupted", request.startedAt(), Instant.now());
      }
      return JobExecutionResult.success(
          request.jobName(), "done", request.startedAt(), Instant.now());
    }
  }
}
