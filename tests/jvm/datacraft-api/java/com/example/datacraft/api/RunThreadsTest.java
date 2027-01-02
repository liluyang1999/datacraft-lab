package com.example.datacraft.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.engine.DataJob;
import com.example.datacraft.engine.JobExecutionRequest;
import com.example.datacraft.engine.JobExecutionResult;
import com.example.datacraft.engine.JobRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Runs that compute without ever waiting must leave the server able to answer: a container with two
 * processors and two such runs would otherwise fail its health check and be restarted. The number
 * of threads that carry virtual threads is fixed when a JVM starts, so the check has one of its
 * own.
 */
@Timeout(120)
class RunThreadsTest {

  @Test
  void theServerAnswersWhileEveryProcessorIsBusyWithARun() throws Exception {
    // Windows: the pipe behind a selector is a socket file, which not every TEMP can host.
    String sockets = "jdk.net.unixdomain.tmpdir";
    Process process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-D"
                    + sockets
                    + "="
                    + System.getProperty(sockets, System.getProperty("java.io.tmpdir")),
                "-Djdk.virtualThreadScheduler.parallelism=1",
                "-Djdk.virtualThreadScheduler.maxPoolSize=1",
                "-cp",
                System.getProperty(
                    "surefire.test.class.path", System.getProperty("java.class.path")),
                Busy.class.getName())
            .redirectErrorStream(true)
            .start();
    try {
      String output = new String(process.getInputStream().readAllBytes());
      assertTrue(process.waitFor(30, TimeUnit.SECONDS), output);
      assertEquals(0, process.exitValue(), output);
      assertEquals("health 200, run 200", output.strip());
    } finally {
      process.destroyForcibly();
    }
  }

  /** The program of that JVM: one run that spins, and a health check beside it. */
  static final class Busy implements DataJob {
    private static volatile boolean started;
    private static volatile boolean stop;

    public static void main(String[] arguments) throws Exception {
      JobRegistry registry = new JobRegistry();
      registry.register(new Busy());
      Thread watchdog = new Thread(Busy::giveUp);
      watchdog.setDaemon(true);
      watchdog.start();
      try (HttpClient client =
              HttpClient.newBuilder().executor(command -> new Thread(command).start()).build();
          EngineHttpServer server =
              EngineHttpServer.start(EngineHttpServerConfig.localEphemeral(), registry)) {
        CompletableFuture<HttpResponse<String>> run =
            client.sendAsync(
                HttpRequest.newBuilder(server.uri("/jobs/busy/runs"))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        while (!started) {
          Thread.sleep(10);
        }
        int health = health(client, server.uri("/health"));
        stop = true;
        System.out.println("health " + health + ", run " + run.join().statusCode());
      }
      System.exit(0);
    }

    private static int health(HttpClient client, URI uri) throws Exception {
      return client
          .send(
              HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).GET().build(),
              HttpResponse.BodyHandlers.ofString())
          .statusCode();
    }

    private static void giveUp() {
      try {
        Thread.sleep(60_000);
      } catch (InterruptedException interrupted) {
        return;
      }
      System.out.println("no answer while a run computes");
      Runtime.getRuntime().halt(1);
    }

    @Override
    public String name() {
      return "busy";
    }

    @Override
    public String description() {
      return "Computes until told to stop.";
    }

    @Override
    public JobExecutionResult run(JobExecutionRequest request) {
      Instant startedAt = Instant.now();
      started = true;
      long spins = 0;
      while (!stop) {
        spins++;
      }
      return JobExecutionResult.success(name(), "spun " + (spins > 0), startedAt, Instant.now());
    }
  }
}
