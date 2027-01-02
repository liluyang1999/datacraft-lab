package com.example.datacraft.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.StubServer.Answer;
import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.store.ActivityRepository.Level;
import com.example.datacraft.desktop.store.ActivityRepository.Source;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.store.SettingsRepository;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TriggerServiceTest {
  private static final String DAG = "example";
  private static final String PATH = "/api/v2/dags/example/dagRuns";
  private static final Profile.Secrets LOGIN =
      new Profile.Secrets(Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD));
  private final FakeBackends servers = new FakeBackends();
  @TempDir Path home;
  private AppContext context;
  private TriggerService service;
  private Session.Connection connection;

  @BeforeEach
  void open() {
    context = AppContext.open(new AppPaths(home));
    context.profiles().save(profile("A"), LOGIN).join();
    bind();
  }

  private Profile profile(String name) {
    return new Profile(
        Profile.NEW, name, servers.engine.uri(), servers.airflow.uri(), "admin", true);
  }

  private void bind() {
    service = context.pipelines().triggers();
    connection = context.session().current().orElseThrow();
  }

  @AfterEach
  void close() {
    context.close();
    servers.close();
  }

  private static String receipt(String id) {
    return """
        {"dag_id":"example","dag_run_id":"%s","state":"queued","run_type":"manual",
         "run_after":"2026-10-27T10:00:00Z"}
        """
        .formatted(id);
  }

  private long posts() {
    return servers.airflow.requests().stream()
        .filter(r -> r.path().equals(PATH) && r.method().equals("POST"))
        .count();
  }

  private void checkHistory(Level expected) {
    var entries = context.activity().recent(100).join();
    assertFalse(entries.toString().contains("synthetic-"));
    assertEquals(
        expected,
        entries.stream()
            .filter(e -> e.source() == Source.AIRFLOW && e.text().endsWith(" " + DAG))
            .findFirst()
            .orElseThrow()
            .level());
  }

  @Test
  void conflictDoesNotConfirmOrReplayAndOnlyAnExactReadCanResolveTheIntent() {
    servers.airflow.on(
        "POST " + PATH,
        request -> {
          servers.airflow.on("GET " + PATH + "/" + request.runId(), 404, "{}");
          return Answer.json(409, "{\"detail\":\"synthetic-secret\"}");
        });
    var pending =
        assertInstanceOf(
            TriggerService.Pending.class,
            service
                .submit(connection, DAG, Map.of("conf", "synthetic-secret"), "synthetic-note")
                .join());
    String id = pending.runId();
    String read = "GET " + PATH + "/" + id;
    checkHistory(Level.WARNING);
    assertFalse(pending.toString().contains("synthetic-"));
    assertTrue(service.pending(connection, "other").join().isEmpty());
    assertTrue(
        new SettingsRepository(context.store())
            .all().join().keySet().stream().noneMatch(k -> k.startsWith("airflow.pending.")));
    assertEquals(
        id,
        assertInstanceOf(
                TriggerService.Pending.class, service.submit(connection, DAG, Map.of(), "").join())
            .runId());
    for (int status : new int[] {403, 404, 503}) {
      servers.airflow.on(read, status, "{\"detail\":\"synthetic-secret\"}");
      assertInstanceOf(TriggerService.Pending.class, service.confirm(connection, DAG, id).join());
    }
    for (String body :
        java.util.List.of(
            receipt("wrong"),
            receipt(id).replace("example", "other"),
            receipt(id).replace("manual", "scheduled"),
            receipt(id).replace("queued", ""),
            receipt(id).replace("run_after", "other"),
            "{}")) {
      servers.airflow.on(read, 200, body);
      assertInstanceOf(TriggerService.Pending.class, service.confirm(connection, DAG, id).join());
      assertEquals(Optional.of(id), service.pending(connection, DAG).join());
    }
    checkHistory(Level.WARNING);
    servers.airflow.on(read, 200, receipt(id));
    assertInstanceOf(TriggerService.Confirmed.class, service.confirm(connection, DAG, id).join());
    checkHistory(Level.SUCCESS);
    assertTrue(service.pending(connection, DAG).join().isEmpty());
    assertEquals(1, posts());
  }

  @Test
  void pendingSurvivesRestartAndANewIntentRequiresAnExactRelease() {
    servers.airflow.on("POST " + PATH, 503, "{}");
    String id =
        assertInstanceOf(
                TriggerService.Pending.class, service.submit(connection, DAG, Map.of(), "").join())
            .runId();
    context.close();
    context = AppContext.open(new AppPaths(home));
    context.profiles().restore().join();
    bind();
    assertEquals(Optional.of(id), service.pending(connection, DAG).join());
    assertFalse(service.abandon(connection, DAG, "wrong").join());
    assertThrows(CompletionException.class, () -> service.confirm(connection, DAG, "wrong").join());
    assertTrue(service.abandon(connection, DAG, id).join());
    String next =
        assertInstanceOf(
                TriggerService.Pending.class, service.submit(connection, DAG, Map.of(), "").join())
            .runId();
    assertNotEquals(id, next);
    assertFalse(service.abandon(connection, DAG, id).join());
    assertEquals(Optional.of(next), service.pending(connection, DAG).join());
    assertEquals(2, posts());
    context.profiles().delete(connection.profile()).join();
    assertTrue(service.pending(connection, DAG).join().isEmpty());
  }

  @Test
  void loginOutageBeforeSubmissionDoesNotInventAnUncertainRun() {
    servers.airflow.on("POST /auth/token", 503, "{}");
    assertInstanceOf(
        TriggerService.Rejected.class, service.submit(connection, DAG, Map.of(), "").join());
    assertEquals(0, posts());
    assertTrue(service.pending(connection, DAG).join().isEmpty());
    assertFalse(servers.airflow.requests().stream().anyMatch(r -> r.path().startsWith(PATH + "/")));
    checkHistory(Level.ERROR);
  }

  @Test
  void aRequestThatAirflowNeverTookLeavesNothingToConfirm() {
    connection.airflow().login().join();
    servers.airflow.on("POST " + PATH, 429, "{\"detail\":\"synthetic-secret\"}");
    assertInstanceOf(
        TriggerService.Rejected.class, service.submit(connection, DAG, Map.of(), null).join());
    assertTrue(service.pending(connection, DAG).join().isEmpty(), "429: refused before it ran");
    // The sign-in is still valid, but nobody listens any more: the request cannot leave.
    servers.airflow.close();
    assertInstanceOf(
        TriggerService.Rejected.class, service.submit(connection, DAG, Map.of(), null).join());
    assertTrue(service.pending(connection, DAG).join().isEmpty(), "no connection, no request");
    checkHistory(Level.ERROR);
  }

  @Test
  void explicitRejectionNeverReadsOrPersistsServerText() {
    for (int status : new int[] {400, 403, 404, 422}) {
      servers.airflow.on("POST " + PATH, status, "{\"detail\":\"synthetic-secret\"}");
      var result =
          service
              .submit(connection, DAG, Map.of("key", "synthetic-secret"), "synthetic-note")
              .join();
      assertInstanceOf(TriggerService.Rejected.class, result);
      assertFalse(result.toString().contains("synthetic-"));
      checkHistory(Level.ERROR);
      assertTrue(service.pending(connection, DAG).join().isEmpty());
    }
    assertEquals(4, posts());
    assertFalse(servers.airflow.requests().stream().anyMatch(r -> r.path().startsWith(PATH + "/")));
  }

  @Test
  void tokenRefreshReusesTheOriginalRunIdAndBody() {
    var count = new AtomicInteger();
    servers.airflow.on(
        "POST " + PATH,
        request ->
            count.incrementAndGet() == 1
                ? Answer.json(401, "{}")
                : Answer.json(200, receipt(request.runId())));
    assertInstanceOf(
        TriggerService.Confirmed.class, service.submit(connection, DAG, Map.of(), "").join());
    assertEquals(2, posts());
    assertEquals(
        1,
        servers.airflow.requests().stream()
            .filter(r -> r.path().equals(PATH))
            .map(r -> r.body())
            .distinct()
            .count());
  }

  @Test
  void anInFlightIntentCannotBeRepeatedOrCheckedAgainstTheNextConnection() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    servers.airflow.on(
        "POST " + PATH,
        request -> {
          entered.countDown();
          try {
            if (!release.await(60, TimeUnit.SECONDS)) {
              return Answer.json(504, "{}");
            }
          } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
          }
          return Answer.disconnect();
        });
    var first = service.submit(connection, DAG, Map.of(), "");
    try {
      assertTrue(entered.await(30, TimeUnit.SECONDS));
      assertThrows(
          CompletionException.class, () -> service.submit(connection, DAG, Map.of(), "").join());
      context.profiles().saveAndActivate(profile("B"), LOGIN).join();
    } finally {
      release.countDown();
    }
    var pending = assertInstanceOf(TriggerService.Pending.class, first.join());
    assertTrue(service.pending(context.session().current().orElseThrow(), DAG).join().isEmpty());
    assertThrows(
        CompletionException.class, () -> service.confirm(connection, DAG, pending.runId()).join());
    assertFalse(servers.airflow.requests().stream().anyMatch(r -> r.path().startsWith(PATH + "/")));
    assertEquals(1, posts());
    context.profiles().activate(connection.profile()).join();
    bind();
    assertEquals(Optional.of(pending.runId()), service.pending(connection, DAG).join());
    checkHistory(Level.WARNING);
  }

  @Test
  void theHistoryNamesTheConnectionAsItIsCalledNow() {
    servers.airflow.on("POST " + PATH, 403, "{}");
    Profile renamed = connection.profile();
    context
        .profiles()
        .save(
            new Profile(
                renamed.id(),
                "B",
                renamed.engineUrl(),
                renamed.airflowUrl(),
                renamed.airflowUser(),
                true),
            LOGIN)
        .join();
    service.submit(connection, DAG, Map.of(), "").join();
    var entry =
        context.activity().recent(10).join().stream()
            .filter(item -> item.text().equals("未触发 " + DAG))
            .findFirst()
            .orElseThrow();
    assertTrue(entry.detail().startsWith("连接 B\n"), entry.detail());
  }
}
