package com.example.datacraft.desktop.api;

import static com.example.datacraft.desktop.service.FakeBackends.mappedPage;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.AirflowModels.LogChunk;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AirflowClientTest {

  private static final Instant NOW = Instant.parse("2026-10-27T10:00:00Z");
  private final HttpTransport transport = new HttpTransport();
  private final StubServer server = new StubServer();
  private final AtomicInteger logins = new AtomicInteger();

  @AfterEach
  void close() {
    server.close();
    transport.close();
  }

  private AirflowClient client(Clock clock) {
    return new AirflowClient(transport, server.uri(), "admin", Optional.of("pw"), clock);
  }

  private void issuesTokens(Duration lifetime) {
    server.on(
        "POST /auth/token",
        request -> {
          int number = logins.incrementAndGet();
          return StubServer.Answer.json(
              201, "{\"access_token\":\"" + jwt(number, NOW.plus(lifetime)) + "\"}");
        });
  }

  @Test
  void signsInOnceAndListsTheDags() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags",
        200,
        "{\"total_entries\":1,\"dags\":[{\"dag_id\":\"datacraft_spark_etl\",\"dag_display_name\":\"datacraft_spark_etl\","
            + "\"is_paused\":true,\"description\":null,\"timetable_summary\":null,"
            + "\"tags\":[{\"name\":\"spark\",\"dag_id\":\"datacraft_spark_etl\"}],\"has_import_errors\":false,"
            + "\"next_dagrun_run_after\":null}]}");
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    var dags = client.dags().join();
    client.dags().join();
    assertEquals(1, logins.get(), "the token is reused");
    assertTrue(dags.complete());
    assertEquals("datacraft_spark_etl", dags.rows().getFirst().dagId());
    assertTrue(dags.rows().getFirst().paused());
    assertEquals(List.of("spark"), dags.rows().getFirst().tags());
    var login = server.requests().getFirst();
    assertEquals("{\"username\":\"admin\",\"password\":\"pw\"}", login.body());
    assertTrue(server.requests().get(1).header("Authorization").startsWith("Bearer "));
    assertEquals("limit=100&order_by=dag_id&exclude_stale=true", server.requests().get(1).query());
  }

  @Test
  void aDagListThatWasCutShortSaysHowManyThereAre() {
    issuesTokens(Duration.ofHours(1));
    server.on("GET /api/v2/dags", 200, "{\"total_entries\":140,\"dags\":[{\"dag_id\":\"a\"}]}");
    var dags = client(Clock.fixed(NOW, ZoneOffset.UTC)).dags().join();
    assertFalse(dags.complete());
    assertEquals(140, dags.totalEntries().orElseThrow());
  }

  @Test
  void requestsThatNeedASignInAtTheSameTimeShareOne() {
    CountDownLatch held = new CountDownLatch(1);
    server.on(
        "POST /auth/token",
        request -> {
          logins.incrementAndGet();
          await(held);
          return StubServer.Answer.json(
              201, "{\"access_token\":\"" + jwt(1, NOW.plus(Duration.ofHours(1))) + "\"}");
        });
    server.on("GET /api/v2/version", 200, "{\"version\":\"3.4.1\"}");
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    var abandoned = client.version();
    var others = Stream.generate(client::version).limit(8).toList();
    abandoned.cancel(true);
    held.countDown();
    others.forEach(version -> assertEquals("3.4.1", version.join()));
    assertEquals(1, logins.get(), "giving up one request does not end the sign-in of the others");
  }

  @Test
  void aTokenRefusedForSeveralRequestsIsRenewedOnce() {
    issuesTokens(Duration.ofHours(1));
    CyclicBarrier both = new CyclicBarrier(2);
    server.on(
        "GET /api/v2/version",
        request -> {
          if (request.header("Authorization").contains(jwt(2, NOW.plus(Duration.ofHours(1))))) {
            return StubServer.Answer.json(200, "{\"version\":\"3.4.1\"}");
          }
          await(both); // both requests carry the first token before either is refused
          return StubServer.Answer.json(401, "{\"detail\":\"Invalid JWT token\"}");
        });
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    client.login().join();
    var first = client.version();
    var second = client.version();
    assertEquals("3.4.1", first.join());
    assertEquals("3.4.1", second.join());
    assertEquals(2, logins.get(), "the second refusal is about the old token");
  }

  @Test
  void refusedCredentialsAreSentAgainOnlyAfterAGrowingPause() {
    AtomicReference<Instant> now = new AtomicReference<>(NOW);
    InstantSource clock = now::get;
    for (int status : List.of(401, 429)) {
      logins.set(0);
      server.on(
          "POST /auth/token",
          request -> {
            logins.incrementAndGet();
            return StubServer.Answer.json(status, "{\"detail\":\"refused\"}");
          });
      AirflowClient client = client(clock.withZone(ZoneOffset.UTC));
      for (int poll = 0; poll < 5; poll++) {
        ApiException failure = failure(() -> client.version().join());
        assertEquals(status == 401 ? ApiError.UNAUTHORIZED : ApiError.THROTTLED, failure.error());
      }
      assertEquals(1, logins.get(), "polling does not hammer the sign-in");
      now.updateAndGet(at -> at.plus(AirflowClient.REFUSAL_PAUSE));
      failure(() -> client.version().join());
      assertEquals(2, logins.get());
      now.updateAndGet(at -> at.plus(AirflowClient.REFUSAL_PAUSE));
      failure(() -> client.version().join());
      assertEquals(2, logins.get(), "the second pause is longer");
      now.updateAndGet(at -> at.plus(AirflowClient.MAX_REFUSAL_PAUSE));
      failure(() -> client.version().join());
      assertEquals(3, logins.get());
    }
  }

  @Test
  void anUnansweredSignInIsTriedAgainAtOnce() {
    server.on(
        "POST /auth/token",
        request ->
            logins.incrementAndGet() == 1
                ? StubServer.Answer.disconnect()
                : StubServer.Answer.json(
                    201, "{\"access_token\":\"" + jwt(2, NOW.plusSeconds(3600)) + "\"}"));
    server.on("GET /api/v2/version", 200, "{\"version\":\"3.4.1\"}");
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    assertEquals(ApiError.INTERRUPTED, failure(() -> client.version().join()).error());
    assertEquals("3.4.1", client.version().join());
  }

  @Test
  void aClosedTransportFailsTheSignInInsteadOfRepeatingIt() {
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    transport.close();
    assertEquals(ApiError.UNREACHABLE, failure(() -> client.version().join()).error());
  }

  @Test
  void anAuthorizedReadMustHaveAJsonObjectBody() {
    issuesTokens(Duration.ofHours(1));
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    for (String body : List.of("", " ", "null", "[]", "42")) {
      server.on("GET /api/v2/version", 200, body);
      assertEquals(ApiError.PROTOCOL, failure(() -> client.version().join()).error(), body);
    }
  }

  @Test
  void aPauseCanAcknowledgeWithoutABody() {
    issuesTokens(Duration.ofHours(1));
    server.on("PATCH /api/v2/dags/test", 200, "");
    client(Clock.fixed(NOW, ZoneOffset.UTC)).setPaused("test", true).join();
    assertEquals("{\"is_paused\":true}", server.requests().getLast().body());
  }

  @Test
  void aTokenAboutToExpireIsRenewedBeforeTheRequest() {
    issuesTokens(Duration.ofSeconds(30));
    server.on("GET /api/v2/version", 200, "{\"version\":\"3.3.2\",\"git_version\":null}");
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    assertEquals("3.3.2", client.version().join());
    assertEquals("3.3.2", client.version().join());
    assertEquals(2, logins.get(), "a token valid for less than 60 s is not used");
  }

  @Test
  void a401SignsInAgainOnceAndThenGivesUp() {
    issuesTokens(Duration.ofHours(1));
    AtomicInteger calls = new AtomicInteger();
    server.on(
        "GET /api/v2/version",
        request ->
            calls.incrementAndGet() == 1
                ? StubServer.Answer.json(401, "{\"detail\":\"Invalid JWT token\"}")
                : StubServer.Answer.json(200, "{\"version\":\"3.3.2\"}"));
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    assertEquals("3.3.2", client.version().join());
    assertEquals(2, logins.get());

    server.on("GET /api/v2/version", 401, "{\"detail\":\"Invalid JWT token\"}");
    ApiException failure = failure(() -> client.version().join());
    assertEquals(ApiError.UNAUTHORIZED, failure.error());
    assertEquals(3, logins.get(), "one more sign-in, not a loop");
  }

  @Test
  void aWrongPasswordIsUnauthorized() {
    server.on("POST /auth/token", 401, "{\"detail\":\"Invalid credentials\"}");
    ApiException failure = failure(() -> client(Clock.systemUTC()).dags().join());
    assertEquals(ApiError.UNAUTHORIZED, failure.error());
    assertEquals("Invalid credentials", failure.detail());
  }

  @Test
  void aMissingPasswordFailsBeforeAnyRequest() {
    AirflowClient client =
        new AirflowClient(transport, server.uri(), "admin", Optional.empty(), Clock.systemUTC());
    assertEquals(ApiError.UNAUTHORIZED, failure(() -> client.dags().join()).error());
    assertTrue(server.requests().isEmpty());
  }

  @Test
  void triggeringSendsANullLogicalDateTheConfAndTheNote() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "POST /api/v2/dags/datacraft_spark_etl/dagRuns",
        200,
        "{\"dag_run_id\":\"manual__2026-10-27T10:00:00+00:00\",\"dag_id\":\"datacraft_spark_etl\",\"state\":\"queued\","
            + "\"run_type\":\"manual\",\"run_after\":\"2026-10-27T10:00:00Z\",\"conf\":{\"input\":\"/a.csv\"},"
            + "\"queued_at\":\"2026-10-27T10:00:01.123456Z\",\"start_date\":null,\"end_date\":null,\"duration\":null}");
    var run =
        client(Clock.fixed(NOW, ZoneOffset.UTC))
            .trigger(
                "datacraft_spark_etl",
                "manual__2026-10-27T10:00:00+00:00",
                Map.of("input", "/a.csv"),
                " 桌面端触发 ")
            .join();
    assertEquals(
        "{\"dag_run_id\":\"manual__2026-10-27T10:00:00+00:00\",\"logical_date\":null,\"conf\":{\"input\":\"/a.csv\"},\"note\":\"桌面端触发\"}",
        server.requests().get(1).body());
    assertEquals(RunTone.WAITING, run.tone());
    assertEquals(Map.of("input", "/a.csv"), run.conf());
    assertEquals(Optional.of(Instant.parse("2026-10-27T10:00:01.123456Z")), run.queuedAt());
  }

  @Test
  void aRunWhoseConfHoldsANullIsStillListed() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/datacraft_spark_etl/dagRuns",
        200,
        "{\"dag_runs\":[{\"dag_run_id\":\"manual__1\",\"dag_id\":\"datacraft_spark_etl\",\"state\":\"success\","
            + "\"run_type\":\"manual\",\"run_after\":\"2026-10-27T10:00:00Z\","
            + "\"conf\":{\"input\":\"/a.csv\",\"schema\":null},\"start_date\":null,\"end_date\":null,"
            + "\"duration\":null}],\"total_entries\":1}");
    var runs = client(Clock.fixed(NOW, ZoneOffset.UTC)).runs("datacraft_spark_etl", 20).join();
    assertEquals(1, runs.size());
    assertTrue(runs.getFirst().conf().containsKey("schema"));
    assertEquals(List.of("input", "schema"), List.copyOf(runs.getFirst().conf().keySet()));
  }

  @Test
  void runIdsAreEncodedAsOnePathSegment() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/d/dagRuns/manual__2026-10-27T10%3A00%3A00%2B00%3A00/taskInstances",
        200,
        "{\"task_instances\":[{\"dag_id\":\"d\",\"dag_run_id\":\"manual__2026-10-27T10:00:00+00:00\",\"task_id\":\"convert\",\"task_display_name\":\"convert\",\"map_index\":-1,"
            + "\"state\":null,\"try_number\":0,\"max_tries\":1,\"duration\":1.5,\"operator_name\":\"BashOperator\"}]}");
    var tasks =
        client(Clock.fixed(NOW, ZoneOffset.UTC))
            .taskInstances("d", "manual__2026-10-27T10:00:00+00:00")
            .join()
            .rows();
    assertEquals(RunTone.NONE, tasks.getFirst().tone());
    assertEquals(Optional.of(Duration.ofMillis(1500)), tasks.getFirst().duration());
    assertEquals("BashOperator", tasks.getFirst().operator());
  }

  @Test
  void runCoverageUsesTheActualOffsetAndStopsAfterTwoRequests() {
    issuesTokens(Duration.ofHours(1));
    var client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    String path = "GET /api/v2/dags/d/dagRuns/r/taskInstances";
    for (int total : List.of(0, 99, 100, 101, 200, 201)) {
      int start = server.requests().size();
      server.on(
          path,
          request -> {
            int offset = request.query().contains("offset=100") ? 100 : 0;
            return StubServer.Answer.json(
                200,
                mappedPage(
                    "d", "r", offset, Math.min(100, total - offset), Integer.toString(total)));
          });
      var page = client.taskInstances("d", "r").join();
      assertEquals(Math.min(total, 200), page.rows().size());
      assertEquals(total, page.totalEntries().orElseThrow());
      assertEquals(total <= 200, page.complete());
      var queries =
          server.requests().stream()
              .skip(start)
              .filter(r -> r.method().equals("GET"))
              .map(r -> r.query())
              .toList();
      String base = "limit=100&order_by=id";
      assertEquals(total <= 100 ? List.of(base) : List.of(base, base + "&offset=100"), queries);
    }
    server.on(
        path,
        request ->
            StubServer.Answer.json(
                200, mappedPage("d", "r", request.query().contains("offset=2") ? 2 : 0, 2, "4")));
    assertTrue(
        client.taskInstances("d", "r").join().complete(), "server may enforce a lower limit");
  }

  @Test
  void runPagesFailClosedOnInvalidIdentityAndDoNotTreatBoundsAsTotals() {
    issuesTokens(Duration.ofHours(1));
    var client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    String path = "GET /api/v2/dags/d/dagRuns/r/taskInstances";
    String one = mappedPage("d", "r", 0, 1, "1");
    for (String bad :
        List.of(
            mappedPage("wrong", "r", 0, 1, "1"),
            mappedPage("d", "wrong", 0, 1, "1"),
            mappedPage("d", "r", 0, 101, "101"),
            mappedPage("d", "r", 0, 1, "2"),
            one.replace("\"map_index\":0", "\"map_index\":0.5"),
            one.replace("\"try_number\":2", "\"try_number\":-1"))) {
      server.on(path, 200, bad);
      assertEquals(ApiError.PROTOCOL, failure(() -> client.taskInstances("d", "r").join()).error());
    }
    for (String unknown :
        List.of("null", "0", "1.0", "1,\"total_entries_limit\":1", "-1", "9223372036854775808")) {
      server.on(path, 200, mappedPage("d", "r", 0, 1, unknown));
      var page = client.taskInstances("d", "r").join();
      assertEquals(1, page.rows().size());
      assertTrue(page.totalEntries().isEmpty());
      assertFalse(page.complete());
    }
    server.on(
        path,
        request ->
            StubServer.Answer.json(
                200,
                request.query().contains("offset=")
                    ? mappedPage("d", "r", 1, 1, "3")
                    : mappedPage("d", "r", 0, 1, "2")));
    var unstable = client.taskInstances("d", "r").join();
    assertEquals(1, unstable.rows().size());
    assertTrue(unstable.totalEntries().isEmpty());
  }

  @Test
  void aValidationErrorIsRejectedWithItsFields() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "POST /api/v2/dags/d/dagRuns",
        422,
        "{\"detail\":[{\"loc\":[\"body\",\"conf\",\"input\"],\"msg\":\"field required\",\"type\":\"missing\"}]}");
    ApiException failure =
        failure(() -> client(Clock.fixed(NOW, ZoneOffset.UTC)).trigger("d", Map.of(), "").join());
    assertEquals(ApiError.REJECTED, failure.error());
    assertEquals("conf.input: field required", failure.detail());
  }

  @Test
  void aRunIdConflictIsRejectedWithTheReasonAndWithoutTheStatement() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "POST /api/v2/dags/d/dagRuns",
        409,
        "{\"detail\":{\"reason\":\"Unique constraint violation\","
            + "\"statement\":\"INSERT INTO dag_run (dag_id, run_id) VALUES (?, ?)\","
            + "\"orig_error\":\"duplicate key value violates unique constraint\"}}");
    ApiException failure =
        failure(() -> client(Clock.fixed(NOW, ZoneOffset.UTC)).trigger("d", Map.of(), "").join());
    assertEquals(ApiError.REJECTED, failure.error());
    assertEquals(409, failure.status());
    assertEquals("Unique constraint violation", failure.detail());
  }

  @Test
  void healthReadsEveryComponentWithoutSigningIn() {
    server.on(
        "GET /api/v2/monitor/health",
        200,
        "{\"metadatabase\":{\"status\":\"healthy\"},"
            + "\"scheduler\":{\"status\":\"healthy\",\"latest_scheduler_heartbeat\":\"2026-10-27T09:59:58+00:00\"},"
            + "\"triggerer\":{\"status\":\"unhealthy\",\"latest_triggerer_heartbeat\":null},\"dag_processor\":null}");
    var health = client(Clock.systemUTC()).health().join();
    assertFalse(health.healthy());
    assertEquals(
        Optional.of(Instant.parse("2026-10-27T09:59:58Z")), health.scheduler().heartbeat());
    assertTrue(health.dagProcessor().isEmpty());
    assertEquals(0, logins.get());
  }

  @Test
  void logsAreReadInPartsAndStructuredEntriesBecomeLines() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/d/dagRuns/r/taskInstances/t/logs/1",
        request ->
            StubServer.Answer.json(
                200,
                request.query().contains("token=")
                    ? "{\"content\":[\"plain line\"],\"continuation_token\":null}"
                    : "{\"content\":[{\"timestamp\":\"2026-10-27T10:00:00Z\",\"level\":\"info\",\"event\":\"Task started\"}],"
                        + "\"continuation_token\":\"abc\"}"));
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    var first = client.log("d", "r", "t", -1, 1, null).join();
    assertEquals(List.of("2026-10-27T10:00:00Z  INFO  Task started"), first.lines());
    var second = client.log("d", "r", "t", -1, 1, first.next().orElseThrow()).join();
    assertEquals(List.of("plain line"), second.lines());
    assertTrue(second.next().isEmpty());
  }

  @Test
  void theTracebackOfAFailedTaskIsPartOfItsLog() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/d/dagRuns/r/taskInstances/t/logs/1",
        200,
        """
        {"continuation_token":null,"content":[{"timestamp":"2026-10-27T10:00:00Z","level":"error",
          "event":"Task failed with exception","error_detail":[
            {"exc_type":"ValueError","exc_value":"bad rows","exc_notes":["row 7"],"is_cause":false,
             "frames":[{"filename":"/opt/dags/etl.py","lineno":12,"name":"load","line":"  parse(row)"}]},
            {"exc_type":"KeyError","exc_value":"'id'","exc_notes":[],"is_cause":true,"frames":[]}]}]}
        """);
    var chunk = client(Clock.fixed(NOW, ZoneOffset.UTC)).log("d", "r", "t", -1, 1, null).join();
    assertEquals(
        List.of(
            "2026-10-27T10:00:00Z  ERROR  Task failed with exception",
            "  ValueError: bad rows",
            "    row 7",
            "    File \"/opt/dags/etl.py\", line 12, in load",
            "      parse(row)",
            "  Caused by: KeyError: 'id'"),
        chunk.lines());
  }

  @Test
  void aMessageOfSeveralLinesIsSeveralLinesOfTheLog() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/d/dagRuns/r/taskInstances/t/logs/1",
        200,
        """
        {"continuation_token":null,"content":["plain\\r\\n\\nafter a gap\\n",
          {"timestamp":"2026-10-27T10:00:00Z","level":"info","event":"Running:\\nSELECT 1\\n  FROM t"},
          {"event":"failed","error_detail":[{"exc_type":"DatabaseError",
            "exc_value":"syntax error\\nLINE 1: SELEC","exc_notes":["first\\nsecond"],"frames":[]}]},""]}
        """);
    var chunk = client(Clock.fixed(NOW, ZoneOffset.UTC)).log("d", "r", "t", -1, 1, null).join();
    assertEquals(
        List.of(
            "plain",
            "",
            "after a gap",
            "2026-10-27T10:00:00Z  INFO  Running:",
            "SELECT 1",
            "  FROM t",
            "failed",
            "  DatabaseError: syntax error",
            "  LINE 1: SELEC",
            "    first",
            "    second",
            ""),
        chunk.lines());
  }

  @Test
  void ofAMessageWithCountlessLinesOnlyTheNewestAreKept() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/d/dagRuns/r/taskInstances/t/logs/1",
        200,
        "{\"continuation_token\":null,\"content\":[\"first\",\""
            + "\\n".repeat(LogChunk.MAX_LINES + 4)
            + "last\"]}");
    var chunk = client(Clock.fixed(NOW, ZoneOffset.UTC)).log("d", "r", "t", -1, 1, null).join();
    assertEquals(LogChunk.MAX_LINES, chunk.lines().size());
    assertEquals("last", chunk.lines().getLast());
    assertEquals(6, chunk.dropped(), "the reader learns how many are missing");
  }

  @Test
  void aMappedTaskLogAsksForItsMapIndex() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/d/dagRuns/r/taskInstances/t/logs/2",
        200,
        "{\"content\":[\"mapped\"],\"continuation_token\":null}");
    var chunk = client(Clock.fixed(NOW, ZoneOffset.UTC)).log("d", "r", "t", 3, 2, null).join();
    assertEquals(List.of("mapped"), chunk.lines());
    assertTrue(
        server.requests().getLast().query().contains("map_index=3"),
        server.requests().getLast().query());
  }

  @Test
  void theTasksOfADagComeWithTheirDownstreamTasks() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/datacraft_spark_etl/tasks",
        200,
        "{\"tasks\":["
            + "{\"task_id\":\"csv_to_parquet\",\"task_display_name\":\"csv_to_parquet\","
            + "\"downstream_task_ids\":[\"row_count\"],\"operator_name\":\"_ArgvBashOperator\"},"
            + "{\"task_id\":\"row_count\",\"task_display_name\":\"Row count\","
            + "\"downstream_task_ids\":[],\"operator_name\":\"_ArgvBashOperator\"}],"
            + "\"total_entries\":2}");
    var tasks = client(Clock.fixed(NOW, ZoneOffset.UTC)).tasks("datacraft_spark_etl").join();
    assertEquals(
        List.of(
            new AirflowModels.Task(
                "csv_to_parquet", "csv_to_parquet", List.of("row_count"), "_ArgvBashOperator"),
            new AirflowModels.Task("row_count", "Row count", List.of(), "_ArgvBashOperator")),
        tasks);
  }

  @Test
  void theExpiryIsReadFromTheTokenItself() {
    assertEquals(Optional.of(NOW), AirflowClient.expiry(jwt(1, NOW)));
    assertEquals(Optional.empty(), AirflowClient.expiry("not-a-jwt"));
  }

  private static String jwt(int number, Instant expiresAt) {
    Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    String header = encoder.encodeToString("{\"alg\":\"HS512\"}".getBytes(StandardCharsets.UTF_8));
    String claims =
        encoder.encodeToString(
            ("{\"sub\":\"admin\",\"n\":" + number + ",\"exp\":" + expiresAt.getEpochSecond() + "}")
                .getBytes(StandardCharsets.UTF_8));
    return header + "." + claims + ".signature";
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(10, TimeUnit.SECONDS));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static void await(CyclicBarrier barrier) {
    try {
      barrier.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (BrokenBarrierException | TimeoutException alone) {
      throw new IllegalStateException(alone);
    }
  }

  private static ApiException failure(Runnable call) {
    CompletionException wrapped = assertThrows(CompletionException.class, call::run);
    return ApiException.of(wrapped)
        .orElseThrow(() -> new AssertionError("not an ApiException", wrapped));
  }

  @Test
  void terminalColoursAreNotPartOfALogLine() {
    issuesTokens(Duration.ofHours(1));
    server.on(
        "GET /api/v2/dags/d/dagRuns/r/taskInstances/t/logs/1",
        200,
        "{\"continuation_token\":null,\"content\":[\"\\u001b[1;31mfailed\\u001b[0m here\","
            + "{\"level\":\"info\",\"event\":\"\\u001b[34mblue\\u001b[0m\"}]}");
    var lines =
        client(Clock.fixed(NOW, ZoneOffset.UTC)).log("d", "r", "t", -1, 1, null).join().lines();
    assertEquals("failed here", lines.getFirst());
    assertTrue(lines.get(1).endsWith("blue"), lines.get(1));
  }

  @Test
  void aThrottledSignInWaitsEvenWhenTheUserAsksAgain() {
    server.on(
        "POST /auth/token",
        request -> {
          logins.incrementAndGet();
          return StubServer.Answer.json(429, "{\"detail\":\"slow down\"}");
        });
    AirflowClient client = client(Clock.fixed(NOW, ZoneOffset.UTC));
    assertEquals(ApiError.THROTTLED, failure(() -> client.version().join()).error());
    client.retrySignIn();
    assertEquals(ApiError.THROTTLED, failure(() -> client.version().join()).error());
    assertEquals(1, logins.get());
  }
}
