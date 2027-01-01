package com.example.datacraft.desktop.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.StubServer;
import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.service.BackendStatus.State;
import com.example.datacraft.desktop.service.ConnectionMonitor;
import com.example.datacraft.desktop.service.FakeBackends;
import com.example.datacraft.desktop.service.ManualTicker;
import com.example.datacraft.desktop.store.Profile;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MonitorModelTest {

  @TempDir Path home;
  private final FakeBackends backends = new FakeBackends().withPipelines();
  private final ManualTicker ticker = new ManualTicker();
  private final UiQueue ui = new UiQueue();
  private final java.util.concurrent.atomic.AtomicReference<java.time.Instant> time =
      new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.now());
  private AppContext context;
  private MonitorModel model;

  @BeforeEach
  void open() {
    context = AppContext.open(new AppPaths(home));
    context
        .profiles()
        .save(
            new Profile(
                Profile.NEW, "A", backends.engine.uri(), backends.airflow.uri(), "admin", true),
            new Profile.Secrets(
                Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD)))
        .join();
    model =
        new MonitorModel(
            context.live(),
            new StatusModel(context.monitor(), ui),
            context.session(),
            context.preferences(),
            ticker,
            Clock.systemUTC(),
            ui);
  }

  @AfterEach
  void close() {
    model.windowShown(false);
    context.close();
    backends.close();
  }

  private static String status(String startedAt, int rejected) {
    return "{\"status\":\"UP\",\"service\":\"datacraft-api\",\"version\":\"1.4.2\","
        + "\"startedAt\":\""
        + startedAt
        + "\",\"uptimeMillis\":1000,\"jobs\":7,\"maxConcurrentRuns\":4,"
        + "\"runs\":{\"active\":0,\"started\":9,\"succeeded\":9,\"failed\":0,\"rejected\":"
        + rejected
        + "},\"activeRuns\":[]}";
  }

  @Test
  void aHealthNotificationCarriesTheSameStatusesAsTheBadgesAndAlerts() throws Exception {
    backends.engine.on("GET /health", 200, "{\"status\":\"DOWN\"}");
    ConnectionMonitor monitor =
        new ConnectionMonitor(
            context.session(),
            ticker,
            Clock.systemUTC(),
            context.activity(),
            () -> Duration.ofSeconds(5));
    StatusModel status = new StatusModel(monitor, ui);
    MonitorModel live =
        new MonitorModel(
            context.live(),
            status,
            context.session(),
            context.preferences(),
            ticker,
            Clock.systemUTC(),
            ui);
    List<Boolean> consistent = new java.util.ArrayList<>();
    status
        .snapshot()
        .addListener(
            (property, before, now) -> {
              if (now.engine().state() == State.DEGRADED) {
                consistent.add(
                    now.engine().equals(status.engine().get())
                        && now.airflow().equals(status.airflow().get())
                        && live.alerts().stream()
                            .anyMatch(alert -> alert.key().equals("engine:degraded")));
              }
            });
    monitor.start();
    ticker.advance(Duration.ZERO);
    ui.until("the failed engine check arrived", () -> !consistent.isEmpty());
    monitor.pause();
    assertTrue(consistent.getFirst());
  }

  @Test
  void aPartialPollKeepsTheLastDataWithAWarningUntilRecovery() throws Exception {
    model.apply(context.live().live().join());
    backends.airflow.on("GET /api/v2/pools", 503, "{}");
    backends.engine.on("GET /status", 404, "{}");
    model.apply(context.live().live().join());
    assertEquals("default_pool", model.pools().getFirst().name());
    assertFalse(model.poolsProblem().get().isBlank());
    assertEquals(List.of("incomplete"), model.alerts().stream().map(Alerts.Alert::key).toList());
    assertEquals("", model.engineVersion().get());
    backends.airflow.on("GET /api/v2/pools", 200, "{\"pools\":[],\"total_entries\":0}");
    model.apply(context.live().live().join());
    assertTrue(model.pools().isEmpty());
    assertTrue(model.alerts().isEmpty());
  }

  @Test
  void anEmptyOrTruncatedPageIsNotProofOfHealthAndFailuresKeepOnlyTheLastValidRows() {
    String pools = "GET /api/v2/pools";
    String errors = "GET /api/v2/importErrors";
    String tasks = "GET /api/v2/dags/~/dagRuns/~/taskInstances";
    backends.airflow.on(
        pools,
        200,
        """
        {"pools":[{"name":"busy","slots":1,"open_slots":0,"queued_slots":2}],"total_entries":2}
        """);
    backends.airflow.on(
        errors,
        200,
        """
        {"import_errors":[]}
        """);
    backends.airflow.on(tasks, 200, FakeBackends.activeTaskPage(1, "9223372036854775807"));
    model.apply(context.live().live().join());
    var keys = model.alerts().stream().map(Alerts.Alert::key).toList();
    assertTrue(
        keys.containsAll(List.of("pool-coverage", "import-coverage", "task-coverage", "pool:busy")),
        keys.toString());
    assertTrue(model.taskCount().get().length() < 16);
    assertTrue(model.alerts().stream().anyMatch(a -> a.detail().contains("9223372036854775807")));

    backends.airflow.on(
        pools,
        200,
        """
        {"pools":[{"name":"a"},{"name":"a"}],"total_entries":2}
        """);
    backends.airflow.on(errors, 503, "{}");
    backends.airflow.on(
        tasks, 200, FakeBackends.activeTaskPage(2, "2").replace("queued_1", "queued_0"));
    model.apply(context.live().live().join());
    assertEquals("busy", model.pools().getFirst().name());
    assertEquals(1, model.tasks().size());
    assertFalse(model.poolsProblem().get().isEmpty());
    assertFalse(model.tasksProblem().get().isEmpty());
    assertFalse(model.importProblem().get().isEmpty());
    assertEquals(List.of("incomplete"), model.alerts().stream().map(Alerts.Alert::key).toList());

    backends.airflow.on(pools, 200, "{\"pools\":[],\"total_entries\":0}");
    backends.airflow.on(errors, 200, "{\"import_errors\":[],\"total_entries\":0}");
    backends.airflow.on(tasks, 200, FakeBackends.activeTaskPage(0, "0"));
    model.apply(context.live().live().join());
    assertTrue(model.alerts().isEmpty());
    assertTrue(model.pools().isEmpty());
    assertTrue(model.tasks().isEmpty());
  }

  @Test
  void overLimitOrMissingKeysCannotReplaceAGoodSampleWithAnAllClear() {
    String tasks = "GET /api/v2/dags/~/dagRuns/~/taskInstances";
    model.apply(context.live().live().join());
    for (String invalid :
        List.of(
            FakeBackends.activeTaskPage(51, "51"),
            FakeBackends.activeTaskPage(1, "1").replace("manual__1", ""),
            "{\"task_instances\":[{}],\"total_entries\":0}")) {
      backends.airflow.on(tasks, 200, invalid);
      model.apply(context.live().live().join());
      assertFalse(model.alerts().isEmpty());
      assertFalse(model.tasksProblem().get().isEmpty());
    }
  }

  @Test
  void aHumanWaitIsVisibleWithoutDeclaringAPoolOrBackendFailure() {
    String route = "GET /api/v2/dags/~/dagRuns/~/taskInstances";
    backends.airflow.on(
        route,
        request ->
            StubServer.Answer.json(
                200,
                request.query().contains("state=awaiting_input")
                    ? FakeBackends.activeTaskPage(1, "1")
                        .replace("\"queued\"", "\"awaiting_input\"")
                    : FakeBackends.activeTaskPage(0, "0")));
    model.apply(context.live().live().join());
    assertEquals(List.of("human-input"), model.alerts().stream().map(Alerts.Alert::key).toList());
    assertEquals(Alerts.Level.WARNING, model.alerts().getFirst().level());
    assertEquals("awaiting_input", model.tasks().getFirst().state());
    assertEquals(13, model.pools().getFirst().open());
  }

  @Test
  void cappedTaskCoverageIsVisibleAndNeverClaimsAnAllClear() {
    String route = "GET /api/v2/dags/~/dagRuns/~/taskInstances";
    for (int size : List.of(49, 50)) {
      backends.airflow.on(route, 200, FakeBackends.activeTaskPage(size, Integer.toString(size)));
      model.apply(context.live().live().join());
      assertEquals(size, model.tasks().size());
      assertEquals(Integer.toString(size), model.taskCount().get());
      assertTrue(model.alerts().isEmpty());
    }

    // Oldest running and retrying tasks may be beyond the first page of NULL start dates.
    backends.airflow.on(route, 200, FakeBackends.activeTaskPage(50, "51"));
    model.apply(context.live().live().join());
    assertEquals("50 / 51", model.taskCount().get());
    assertEquals(List.of("task-coverage"), model.alerts().stream().map(Alerts.Alert::key).toList());
    assertTrue(model.alerts().getFirst().detail().contains("50 / 51"));

    for (String total : List.of("null", "49", "50.5")) {
      backends.airflow.on(route, 200, FakeBackends.activeTaskPage(50, total));
      model.apply(context.live().live().join());
      assertEquals("50", model.taskCount().get());
      assertEquals(
          List.of("task-coverage"), model.alerts().stream().map(Alerts.Alert::key).toList());
      assertTrue(model.alerts().getFirst().detail().contains("Airflow 未提供有效总数"));
    }

    backends.airflow.on(route, 503, "{}");
    model.apply(context.live().live().join());
    assertEquals(50, model.tasks().size());
    assertEquals("50", model.taskCount().get());
    assertEquals(List.of("incomplete"), model.alerts().stream().map(Alerts.Alert::key).toList());

    backends.airflow.on(route, 200, FakeBackends.activeTaskPage(0, "0"));
    model.apply(context.live().live().join());
    assertTrue(model.tasks().isEmpty());
    assertEquals("", model.taskCount().get());
    assertTrue(model.alerts().isEmpty());
  }

  @Test
  void aPollFillsEveryPartAndTheBackendVersions() throws Exception {
    model.shown();
    ticker.advance(Duration.ZERO);
    ui.until("the live data arrived", () -> model.loaded().get());

    assertEquals("1.4.2", model.engine().get().version());
    assertEquals(1, model.engine().get().active().size());
    assertEquals(List.of("csv_to_parquet"), model.tasks().stream().map(t -> t.taskId()).toList());
    assertEquals("default_pool", model.pools().getFirst().name());
    assertTrue(model.importErrors().isEmpty());
    assertEquals("", model.tasksProblem().get());
    assertEquals(0, model.alertCount().get());
    assertEquals("1.4.2", model.engineVersion().get());
    ui.until("Airflow's version arrived", () -> !model.airflowVersion().get().isEmpty());
    assertEquals("3.4.1", model.airflowVersion().get());
  }

  @Test
  void importErrorsRaiseAnAlertAndAMissingStatusRouteIsNotAProblem() throws Exception {
    backends.airflow.on(
        "GET /api/v2/importErrors",
        200,
        "{\"import_errors\":[{\"import_error_id\":3,\"timestamp\":\"2026-11-20T09:00:00Z\","
            + "\"filename\":\"/dags/broken.py\",\"stack_trace\":\"SyntaxError\"}],"
            + "\"total_entries\":1}");
    backends.engine.on("GET /status", 404, "{\"error\":\"not_found\"}");
    model.shown();
    ticker.advance(Duration.ZERO);
    ui.until("the live data arrived", () -> model.loaded().get());

    assertTrue(model.engineUnsupported().get());
    assertEquals("", model.engineProblem().get());
    assertNull(model.engine().get());
    assertEquals(1, model.importErrors().size());
    assertEquals(List.of("import-errors"), model.alerts().stream().map(Alerts.Alert::key).toList());
    assertEquals(1, model.alertCount().get());
  }

  @Test
  void onlyRunsRejectedWithinOneEngineProcessCount() throws Exception {
    backends.engine.on("GET /status", 200, status("2026-11-20T07:00:00Z", 2));
    model.shown();
    ticker.advance(Duration.ZERO);
    ui.until("the first status arrived", () -> model.engine().get() != null);
    assertEquals(0, model.alertCount().get(), "rejections before the app looked do not count");

    backends.engine.on("GET /status", 200, status("2026-11-20T07:00:00Z", 5));
    model.refresh();
    ticker.advance(Duration.ZERO);
    ui.until("the rejections are counted", () -> model.alertCount().get() == 1);
    assertEquals("引擎拒绝了 3 次运行", model.alerts().getFirst().title());

    // A restarted engine starts from zero: a lower count is a new process, not a negative change.
    backends.engine.on("GET /status", 200, status("2026-11-20T09:30:00Z", 1));
    model.refresh();
    ticker.advance(Duration.ZERO);
    ui.until(
        "the restarted engine is shown",
        () -> model.engine().get().startedAt().toString().startsWith("2026-11-20T09:30"));
    assertEquals(1, model.alertCount().get(), "the earlier rejections stay within their window");
  }

  @Test
  void itPollsFasterWhileShownAndNotAtAllWhileMinimised() throws Exception {
    model.start();
    ticker.advance(Duration.ZERO);
    ui.until("the background poll arrived", () -> model.loaded().get());
    assertTrue(model.polling());
    assertEquals(List.of(MonitorModel.BACKGROUND_INTERVAL), pollDelays());

    model.shown();
    ticker.advance(Duration.ZERO);
    ui.until("the shown poll is scheduled", () -> pollDelays().contains(MonitorModel.INTERVAL));

    model.windowShown(false);
    assertFalse(model.polling());
    model.windowShown(true);
    assertTrue(model.polling());
  }

  @Test
  void switchingTheConnectionClearsEverything() throws Exception {
    model.shown();
    ticker.advance(Duration.ZERO);
    ui.until("the live data arrived", () -> model.loaded().get());
    context.session().clear();
    ui.until("the model is cleared", () -> !model.connected().get());
    assertNull(model.engine().get());
    assertTrue(model.tasks().isEmpty());
    assertTrue(model.pools().isEmpty());
    assertEquals("", model.engineVersion().get());
    assertFalse(model.loaded().get());
  }

  /** The poller's own delays among the ticker's tasks (the connection monitor does not run). */
  private List<Duration> pollDelays() {
    return ticker.pending().stream()
        .filter(
            delay ->
                delay.equals(MonitorModel.INTERVAL)
                    || delay.equals(MonitorModel.BACKGROUND_INTERVAL))
        .toList();
  }

  @Test
  void rejectionsFromWhileNobodyLookedAreNotReportedAsRecent() throws Exception {
    model =
        new MonitorModel(
            context.live(),
            new StatusModel(context.monitor(), ui),
            context.session(),
            context.preferences(),
            ticker,
            new Clock() {
              @Override
              public java.time.ZoneId getZone() {
                return java.time.ZoneOffset.UTC;
              }

              @Override
              public Clock withZone(java.time.ZoneId zone) {
                return this;
              }

              @Override
              public java.time.Instant instant() {
                return time.get();
              }
            },
            ui);
    backends.engine.on("GET /status", 200, status("2026-11-20T07:00:00Z", 2));
    model.apply(context.live().live().join());
    // The window was minimised for three hours: nothing says when these were turned away.
    time.updateAndGet(at -> at.plus(Duration.ofHours(3)));
    backends.engine.on("GET /status", 200, status("2026-11-20T07:00:00Z", 7));
    model.apply(context.live().live().join());
    assertEquals(0, model.alertCount().get());
    time.updateAndGet(at -> at.plus(Duration.ofSeconds(10)));
    backends.engine.on("GET /status", 200, status("2026-11-20T07:00:00Z", 8));
    model.apply(context.live().live().join());
    assertEquals("引擎拒绝了 1 次运行", model.alerts().getFirst().title());
  }

  @Test
  void aPartAnOlderBackendLacksIsNamedWithASpace() {
    backends.airflow.on("GET /api/v2/pools", 404, "{}");
    assertEquals("Airflow 不提供这项数据", context.live().live().join().pools().problem());
  }
}
