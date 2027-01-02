package com.example.datacraft.desktop.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.AirflowModels.DagRun;
import com.example.datacraft.desktop.api.AirflowModels.LogChunk;
import com.example.datacraft.desktop.api.AirflowModels.TaskInstance;
import com.example.datacraft.desktop.api.RunTone;
import com.example.datacraft.desktop.api.StubServer;
import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.service.FakeBackends;
import com.example.datacraft.desktop.service.ManualTicker;
import com.example.datacraft.desktop.store.Profile;
import com.fasterxml.jackson.databind.DeserializationFeature;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PipelinesModelTest {

  private static final String ETL = "datacraft_spark_etl";

  @TempDir Path home;
  private final FakeBackends backends = new FakeBackends().withPipelines();
  private final ManualTicker ticker = new ManualTicker();
  private final UiQueue ui = new UiQueue();
  private AppContext context;
  private PipelinesModel model;

  @BeforeEach
  void open() throws Exception {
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
        new PipelinesModel(
            context.pipelines(),
            context.catalog(),
            context.json(),
            context.session(),
            context.preferences(),
            ticker,
            ui);
    model.shown();
    ticker.advance(Duration.ZERO);
    ui.until("the DAGs are listed", () -> model.dags().size() == 3);
  }

  @AfterEach
  void close() {
    model.hidden();
    context.close();
    backends.close();
  }

  /** Selects the spark ETL DAG and waits for its runs; returns them newest first. */
  private List<DagRun> etlRuns() throws Exception {
    model.selectDag(ETL);
    ticker.advance(Duration.ZERO);
    ui.until("the ETL runs are listed", () -> model.runs().size() == 6);
    return List.copyOf(model.runs());
  }

  private static String runPath(DagRun run) {
    return "/api/v2/dags/"
        + ETL
        + "/dagRuns/"
        + com.example.datacraft.desktop.api.HttpTransport.encode(run.runId());
  }

  @Test
  void aDagWhoseRunsCannotBeReadKeepsItsRowAndSaysSo() throws Exception {
    String route = "GET /api/v2/dags/" + ETL + "/dagRuns";
    backends.airflow.on(route, 403, "{\"detail\":\"Forbidden\"}");
    model.refresh();
    ticker.advance(Duration.ZERO);
    ui.until(
        "the ETL runs are unknown", () -> model.dags().stream().anyMatch(row -> !row.runsKnown()));
    assertEquals("", model.dagProblem().get(), "the other DAGs were read");
    assertEquals(3, model.dags().size());
    for (DagRow row : model.dags()) {
      assertEquals(!ETL.equals(row.dagId()), row.runsKnown(), row.dagId());
    }
    backends.airflow.on("PATCH /api/v2/dags/" + ETL, 200, "{}");
    model.setPaused(ETL, true);
    assertFalse(
        model.dags().stream()
            .filter(row -> ETL.equals(row.dagId()))
            .findFirst()
            .orElseThrow()
            .runsKnown(),
        "pausing does not turn unknown runs into none");
  }

  @Test
  void whenNoRunsCanBeReadTheLastListStaysWithTheReason() throws Exception {
    for (DagRow row : model.dags()) {
      backends.airflow.on("GET /api/v2/dags/" + row.dagId() + "/dagRuns", 500, "{}");
    }
    model.refresh();
    ticker.advance(Duration.ZERO);
    ui.until("the failure is shown", () -> !model.dagProblem().get().isEmpty());
    assertEquals(3, model.dags().size());
    assertTrue(model.dags().stream().allMatch(DagRow::runsKnown));
  }

  @Test
  void aLongDagListIsReadAFewAtATimeAndItsCoverageIsShown() throws Exception {
    int listed = 30;
    String rows =
        IntStream.range(0, listed)
            .mapToObj(index -> "{\"dag_id\":\"dag_%02d\"}".formatted(index))
            .collect(Collectors.joining(","));
    AtomicInteger open = new AtomicInteger();
    AtomicInteger most = new AtomicInteger();
    for (int index = 0; index < listed; index++) {
      backends.airflow.on(
          "GET /api/v2/dags/dag_%02d/dagRuns".formatted(index),
          request -> {
            most.accumulateAndGet(open.incrementAndGet(), Math::max);
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
            open.decrementAndGet();
            return StubServer.Answer.json(200, "{\"dag_runs\":[],\"total_entries\":0}");
          });
    }
    backends.airflow.on("GET /api/v2/dags", 200, "{\"total_entries\":140,\"dags\":[" + rows + "]}");
    model.refresh();
    ticker.advance(Duration.ZERO);
    ui.until("the long list arrived", () -> model.dags().size() == listed);
    assertTrue(most.get() <= DagRow.CONCURRENT_READS, "at once: " + most.get());
    assertTrue(model.dagCoverage().get().startsWith("显示 30 / 140 条"), model.dagCoverage().get());
  }

  @Test
  void aFailureOnTheSecondPageIsPresentAndItsExactTryCanBeOpened() throws Exception {
    var run = etlRuns().getFirst();
    String route = runPath(run) + "/taskInstances";
    backends.airflow.on(
        "GET " + route,
        request -> {
          boolean second = request.query().contains("offset=100");
          return StubServer.Answer.json(
              200,
              FakeBackends.mappedPage(ETL, run.runId(), second ? 100 : 0, second ? 1 : 100, "101"));
        });
    ticker.advance(Duration.ZERO);
    ui.until("the run tasks arrived", () -> !model.tasks().isEmpty());
    assertEquals(101, model.tasks().size());
    TaskInstance failed = model.tasks().getLast();
    assertEquals(RunTone.FAILED, failed.tone());
    assertEquals(100, failed.mapIndex());
    String log = route + "/load/logs/2";
    backends.airflow.on(
        "GET " + log, 200, "{\"content\":[\"mapped log\"],\"continuation_token\":\"more\"}");
    model.openLog(failed);
    ui.until("the mapped log arrived", () -> !model.logLoading().get());
    assertTrue(
        backends.airflow.requests().stream()
            .anyMatch(r -> r.path().equals(log) && r.query().contains("map_index=100")));
    assertFalse(model.logLines().isEmpty());
    backends.airflow.on("GET " + log, 403, "{}");
    model.loadMoreLog();
    ui.until("losing access discards the old part", () -> !model.logProblem().get().isBlank());
    assertTrue(model.logLines().isEmpty());
    assertTrue(model.logNext().get().isEmpty());
    model.applyTasks(
        new PipelinesModel.RunTasks(
            ETL,
            run.runId(),
            new com.example.datacraft.desktop.api.AirflowModels.MonitorPage<>(
                List.of(model.tasks().getFirst()), java.util.OptionalLong.of(1))));
    assertFalse(model.hasLogTarget());
    assertTrue(model.logLines().isEmpty());
    assertFalse(model.openLog(failed));
  }

  @Test
  void taskAccessIsBoundToTheRunThatSuppliedTheCard() throws Exception {
    var runs = etlRuns();
    ticker.advance(Duration.ZERO);
    ui.until("the first run is loaded", () -> model.tasks().size() == 2);
    var first = model.tasks().getFirst();
    model.openLog(first);
    ui.until("the first log is visible", () -> !model.logLines().isEmpty());
    model.selectRun(runs.get(1).runId());
    assertTrue(model.logLines().isEmpty(), "changing scope clears the previous log");
    assertTrue(model.tasks().isEmpty());
    assertFalse(model.openLog(first));
    assertFalse(model.logLoading().get(), "the old card must not request the new run's log");
    ticker.advance(Duration.ZERO);
    ui.until("the new run is loaded", () -> model.tasks().size() == 2);
    assertFalse(model.openLog(first), "a delayed action must not be rebound to a different run");
    assertTrue(model.openLog(model.tasks().getFirst()));
  }

  @Test
  void aFailedPageDoesNotMasqueradeAsACurrentResultOrSurviveAccessLoss() throws Exception {
    var run = etlRuns().getFirst();
    String path = "GET " + runPath(run) + "/taskInstances";
    ticker.advance(Duration.ZERO);
    ui.until("a successful first read", () -> model.tasks().size() == 2);
    var last = model.taskPage().get();
    model.applyTasks(
        new PipelinesModel.RunTasks(
            "anotherDag",
            run.runId(),
            new com.example.datacraft.desktop.api.AirflowModels.MonitorPage<>(
                List.of(), java.util.OptionalLong.of(0))));
    assertEquals(last, model.taskPage().get(), "DAGs can share a run id");
    backends.airflow.on(
        path,
        request ->
            request.query().contains("offset=")
                ? StubServer.Answer.json(503, "{}")
                : StubServer.Answer.json(
                    200, FakeBackends.mappedPage(ETL, run.runId(), 0, 100, "101")));
    model.refresh();
    ticker.advance(Duration.ZERO);
    ui.until("second page failure", () -> !model.taskProblem().get().isBlank());
    assertEquals(
        last, model.taskPage().get(), "do not replace a good read with half a failed fetch");
    assertFalse(model.openLog(model.tasks().getFirst()));
    model.applyRuns(new PipelinesModel.DagRuns(ETL, List.copyOf(model.runs())));
    assertFalse(model.taskProblem().get().isBlank(), "run status is independent");
    backends.airflow.on(path, 403, "{}");
    model.refresh();
    ticker.advance(Duration.ZERO);
    ui.until("loss of access clears stale rows", () -> model.taskPage().get() == null);
    assertFalse(model.taskProblem().get().isBlank());
    backends.airflow.on(path, 200, FakeBackends.mappedPage(ETL, run.runId(), 0, 1, "1"));
    model.refresh();
    ticker.advance(Duration.ZERO);
    ui.until("recovered", () -> model.taskProblem().get().isBlank() && model.tasks().size() == 1);
    assertTrue(model.taskPage().get().complete());
  }

  @Test
  void jsonConfigurationKeepsTypesAndNullsAndRequiresOneUnambiguousObject() {
    var parsed =
        model.parseConf(
            "{\"number\":42,\"flag\":true,\"empty\":null,\"list\":[1,2],\"object\":{\"x\":\"y\"}}");
    var conf = parsed.value().orElseThrow();
    assertEquals(42, conf.get("number"));
    assertEquals(true, conf.get("flag"));
    assertTrue(conf.containsKey("empty"));
    assertEquals(null, conf.get("empty"));
    assertEquals(List.of(1, 2), conf.get("list"));
    assertEquals(java.util.Map.of("x", "y"), conf.get("object"));
    assertTrue(model.formRows(ETL, conf).value().isEmpty());
    for (String invalid :
        List.of("[]", "{} {}", "{\"x\":1,\"x\":2}", "{\"nested\":{\"x\":1,\"x\":2}}")) {
      assertTrue(model.parseConf(invalid).value().isEmpty(), invalid);
    }
  }

  @Test
  void jsonConfigurationPreservesDecimalPrecisionAndMagnitude() throws Exception {
    var conf =
        model
            .parseConf(
                "{\"decimal\":0.12345678901234567890123456789,\"large\":1e400,"
                    + "\"small\":1e-400,\"integer\":9223372036854775808,"
                    + "\"nested\":[{\"value\":-9.8765432109876543210987654321}]}")
            .value()
            .orElseThrow();
    assertEquals(new BigDecimal("0.12345678901234567890123456789"), conf.get("decimal"));
    assertEquals(new BigDecimal("1e400"), conf.get("large"));
    assertEquals(new BigDecimal("1e-400"), conf.get("small"));
    assertEquals(new BigInteger("9223372036854775808"), conf.get("integer"));
    assertEquals(
        List.of(java.util.Map.of("value", new BigDecimal("-9.8765432109876543210987654321"))),
        conf.get("nested"));
    assertEquals(
        conf, model.parseConf(context.json().writeValueAsString(conf)).value().orElseThrow());
    assertFalse(context.json().isEnabled(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS));
  }

  @Test
  void aLostTriggerReceiptIsConfirmedByExactReadWithoutResubmission() throws Exception {
    String path = "/api/v2/dags/" + ETL + "/dagRuns";
    AtomicReference<String> issued = new AtomicReference<>();
    backends.airflow.on(
        "POST " + path,
        request -> {
          String id = request.runId();
          issued.set(id);
          backends.airflow.on(
              "GET " + path + "/" + id,
              200,
              "{\"dag_run_id\":\""
                  + id
                  + "\",\"dag_id\":\""
                  + ETL
                  + "\",\"state\":\"queued\",\"run_type\":\"manual\",\"run_after\":\"2026-10-27T10:00:00Z\"}");
          return StubServer.Answer.disconnect();
        });
    model.selectDag(ETL);
    model.trigger(ETL, java.util.Map.of("private", "synthetic-value"), "synthetic-note").join();
    assertFalse(issued.get().isBlank());
    ui.until("the confirmed run is selected", () -> issued.get().equals(model.selectedRun().get()));
    assertEquals(
        1L,
        backends.airflow.requests().stream()
            .filter(request -> request.method().equals("POST") && request.path().equals(path))
            .count());
    assertEquals(
        1L,
        backends.airflow.requests().stream()
            .filter(request -> request.path().equals(path + "/" + issued.get()))
            .count());
    var entry =
        context.activity().recent(10).join().stream()
            .filter(
                item ->
                    item.source()
                        == com.example.datacraft.desktop.store.ActivityRepository.Source.AIRFLOW)
            .findFirst()
            .orElseThrow();
    assertEquals(
        com.example.datacraft.desktop.store.ActivityRepository.Level.SUCCESS, entry.level());
    assertFalse(entry.toString().contains("synthetic-"));
  }

  @Test
  void triggeringSendsPreciseConfigurationAsJsonNumbers() throws Exception {
    backends.airflow.on(
        "POST /api/v2/dags/" + ETL + "/dagRuns",
        request ->
            StubServer.Answer.json(
                200,
                "{\"dag_run_id\":\""
                    + request.runId()
                    + "\",\"dag_id\":\""
                    + ETL
                    + "\",\"state\":\"queued\",\"run_type\":\"manual\",\"run_after\":\"2026-10-27T10:00:00Z\",\"conf\":{}}"));
    String configuration =
        "{\"decimal\":0.12345678901234567890123456789,\"large\":1e400,\"small\":1e-400}";
    model.trigger(ETL, model.parseConf(configuration).value().orElseThrow(), "").join();
    String sent =
        backends.airflow.requests().stream()
            .filter(
                request -> request.method().equals("POST") && request.path().endsWith("/dagRuns"))
            .findFirst()
            .orElseThrow()
            .body();
    var preciseReader =
        context.json().reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    var sentConf = preciseReader.readTree(sent).path("conf");
    assertEquals(preciseReader.readTree(configuration), sentConf);
    assertTrue(sentConf.path("large").isNumber());
    assertFalse(context.json().isEnabled(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS));
  }

  @Test
  void jsonToFormRejectsKeysAndValuesThatTextFieldsWouldNormalize() {
    for (String invalid :
        List.of(
            "{\" spaced \":\"value\"}",
            "{\"\":\"value\"}",
            "{\"key\":\" \"}",
            "{\"key\":\"a\\tb\"}")) {
      assertTrue(
          model.formRows(ETL, model.parseConf(invalid).value().orElseThrow()).value().isEmpty(),
          invalid);
    }
    var conf = model.parseConf("{\"input\":\" 输入.csv \",\"unknown\":\"值\"}").value().orElseThrow();
    var rows = model.formRows(ETL, conf).value().orElseThrow();
    assertEquals(conf, ParamForm.collect(rows).values());
    assertTrue(rows.stream().anyMatch(row -> row.known() && "input".equals(row.key().get())));
    assertTrue(rows.stream().anyMatch(row -> !row.known() && "unknown".equals(row.key().get())));
  }

  @Test
  void changingConnectionClosesTheOldLogAndClearsItsContinuation() throws Exception {
    etlRuns();
    ticker.advance(Duration.ZERO);
    ui.until("the tasks are listed", () -> model.tasks().size() == 2);
    model.openLog(model.tasks().getFirst());
    ui.until("the log is read", () -> !model.logLines().isEmpty());
    context.session().clear();
    ui.drain();
    assertTrue(model.logLines().isEmpty(), "the previous connection's log must disappear");
    assertTrue(model.logNext().get().isEmpty());
    assertTrue(!model.logLoading().get());
  }

  @Test
  void aDagListAlreadyQueuedForTheUiCannotUndoAPause() throws Exception {
    backends.airflow.on("PATCH /api/v2/dags/" + ETL, 200, "{}");
    // Let a poll finish, but hold its answer in the UI queue while the user changes the switch.
    ui.until("the initial graph is loaded", () -> !model.structure().isEmpty());
    model.selectDag(null); // only the DAG poller remains, so the queued work is unambiguous
    ticker.advance(Duration.ofSeconds(10));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (ui.pending() == 0 && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertTrue(ui.pending() > 0, "a poll is waiting for the UI");
    model.setPaused(ETL, true).join();
    ui.drain();
    assertTrue(etlPaused(), "the completed but unapplied poll must not undo the pause");
  }

  @Test
  void aLogOpenedWhileAnotherIsLoadingIsStillRead() throws Exception {
    List<DagRun> runs = etlRuns();
    ticker.advance(Duration.ZERO);
    ui.until("the newest run's tasks are listed", () -> model.tasks().size() == 2);
    CountDownLatch release = new CountDownLatch(1);
    backends.airflow.on(
        "GET " + runPath(runs.getFirst()) + "/taskInstances/csv_to_parquet/logs/1",
        request -> {
          try {
            release.await(60, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return StubServer.Answer.json(
              200, "{\"content\":[\"slow\"],\"continuation_token\":null}");
        });
    TaskInstance first = model.tasks().getFirst();
    TaskInstance second = model.tasks().get(1);
    model.openLog(first); // its answer is slow
    model.closeLog();
    model.openLog(second);
    release.countDown();
    ui.until("the second task's log is read", () -> model.logLines().size() == 3);
    assertTrue(
        model.logLines().getFirst().contains("Task started: row_count"),
        model.logLines().toString());
  }

  @Test
  void tasksFetchedForTheRunSelectedBeforeAreNotShownForTheNextOne() throws Exception {
    // Graph requests also enqueue UI callbacks. Finish both graphs before isolating a task reply.
    ui.until("the initial graph is loaded", () -> !model.structure().isEmpty());
    List<DagRun> runs = etlRuns();
    ui.until(
        "the ETL graph is loaded",
        () ->
            model.structure().stream()
                .map(task -> task.taskId())
                .toList()
                .equals(List.of("csv_to_parquet", "row_count")));
    DagRun running = runs.getFirst();
    DagRun failed = runs.get(1);
    assertEquals(RunTone.RUNNING, running.tone());
    assertEquals(RunTone.FAILED, failed.tone());
    // The running run's tasks arrive and wait for the UI...
    ticker.advance(Duration.ZERO);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (ui.pending() == 0 && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertEquals(1, ui.pending(), "the running run's tasks wait for the UI");
    // ...while the user, on the UI thread, selects the failed run.
    model.selectRun(failed.runId());
    ui.drain();
    assertTrue(
        model.tasks().stream().noneMatch(task -> task.tone() == RunTone.RUNNING),
        "the running run's tasks are not shown under the failed run: " + model.tasks());
    ticker.advance(Duration.ZERO);
    ui.until("the failed run's tasks are listed", () -> model.tasks().size() == 2);
    assertEquals(RunTone.FAILED, model.tasks().get(1).tone());
  }

  @Test
  void aDagsRunsCountAsReadOnlyOnceItsOwnAnswerArrived() throws Exception {
    // "No runs yet" must not show while the first answer is still on its way.
    model.selectDag(ETL);
    assertTrue(!model.runsLoaded().get(), "nothing is known about the ETL runs yet");
    ticker.advance(Duration.ZERO);
    ui.until("the ETL runs are read", () -> model.runsLoaded().get());
    assertEquals(6, model.runs().size());
    model.selectDag("datacraft_sftp_ingest");
    assertTrue(!model.runsLoaded().get(), "another DAG starts unknown again");
    ticker.advance(Duration.ZERO);
    ui.until("the SFTP runs are read", () -> model.runsLoaded().get());
    assertTrue(model.runs().isEmpty(), "and it has none");
  }

  @Test
  void theSelectedDagsShapeIsReadOnceAndAnAnswerForAnotherDagIsDropped() throws Exception {
    // The first DAG is selected when the list arrives; its shape follows.
    ui.until(
        "the engine-jobs graph is known",
        () ->
            model.structure().stream()
                .map(task -> task.taskId())
                .toList()
                .equals(List.of("echo", "noop", "spark_version")));
    CountDownLatch release = new CountDownLatch(1);
    backends.airflow.on(
        "GET /api/v2/dags/" + ETL + "/tasks",
        request -> {
          try {
            release.await(60, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return StubServer.Answer.json(
              200,
              "{\"tasks\":[{\"task_id\":\"late\",\"task_display_name\":\"late\","
                  + "\"downstream_task_ids\":[],\"operator_name\":\"x\"}],\"total_entries\":1}");
        });
    model.selectDag(ETL); // its shape is slow
    assertTrue(model.structure().isEmpty(), "the previous DAG's shape is not kept");
    model.selectDag("datacraft_sftp_ingest");
    ui.until("the SFTP graph is known", () -> model.structure().size() == 3);
    release.countDown();
    Thread.sleep(300); // the ETL answer arrives late
    ui.drain();
    assertEquals(
        List.of("csv_to_parquet", "download", "row_count"),
        model.structure().stream().map(task -> task.taskId()).toList());
    // Back to engine jobs: its shape is known already and is not asked for again.
    model.selectDag("datacraft_engine_jobs");
    ui.drain();
    assertEquals(3, model.structure().size());
    assertEquals(
        1,
        backends.airflow.requests().stream()
            .filter(r -> r.path().equals("/api/v2/dags/datacraft_engine_jobs/tasks"))
            .count());
  }

  @Test
  void aPollThatStartedBeforeAPauseDoesNotFlipTheSwitchBack() throws Exception {
    AtomicBoolean paused = new AtomicBoolean(false);
    AtomicReference<CountDownLatch> hold = new AtomicReference<>();
    backends.airflow.on(
        "GET /api/v2/dags",
        request -> {
          // The answer is what Airflow knew when the request arrived.
          String body = dagList(paused.get());
          CountDownLatch latch = hold.get();
          if (latch != null) {
            try {
              latch.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
          }
          return StubServer.Answer.json(200, body);
        });
    backends.airflow.on(
        "PATCH /api/v2/dags/" + ETL,
        request -> {
          paused.set(request.body().contains("true"));
          return StubServer.Answer.json(200, "{}");
        });
    // The first poll (in open()) scheduled the next one 10 s on; that one starts now and is held,
    // with the answer "not paused" that Airflow gave when it arrived.
    CountDownLatch release = new CountDownLatch(1);
    hold.set(release);
    ticker.advance(Duration.ofSeconds(10));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (dagPolls() < 2 && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertEquals(2, dagPolls(), "the second poll is out and held");
    model.setPaused(ETL, true).join();
    hold.set(null);
    release.countDown();
    Thread.sleep(300); // the held poll's stale answer arrives
    ui.drain();
    assertTrue(etlPaused(), "the switch stays where the user put it");
    ticker.advance(Duration.ZERO);
    ui.until("a fresh poll confirms it", () -> etlPaused());
  }

  @Test
  void twoQuickChangesReachAirflowInTheOrderOfTheClicks() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    java.util.List<Boolean> received = new java.util.concurrent.CopyOnWriteArrayList<>();
    backends.airflow.on(
        "PATCH /api/v2/dags/" + ETL,
        request -> {
          boolean pause = request.body().contains("true");
          if (pause) { // the first one is slow on its way
            try {
              release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
          }
          received.add(pause);
          return StubServer.Answer.json(200, "{}");
        });
    var first = model.setPaused(ETL, true);
    var second = model.setPaused(ETL, false);
    assertFalse(etlPaused(), "the switch shows the last click at once");
    Thread.sleep(200);
    ui.drain();
    assertEquals(List.of(), received, "the second change waits for the first");
    release.countDown();
    first.join();
    ui.until("the second change is answered", second::isDone);
    second.join();
    assertEquals(List.of(true, false), received);
    assertFalse(etlPaused());
  }

  @Test
  void aRefusedChangeDoesNotUndoTheOneThatFollowedIt() throws Exception {
    java.util.concurrent.atomic.AtomicInteger calls =
        new java.util.concurrent.atomic.AtomicInteger();
    backends.airflow.on(
        "PATCH /api/v2/dags/" + ETL,
        request -> StubServer.Answer.json(calls.getAndIncrement() == 0 ? 403 : 200, "{}"));
    model.setPaused(ETL, true);
    model.setPaused(ETL, false);
    var last = model.setPaused(ETL, true);
    ui.until("the last change is answered", last::isDone);
    last.join();
    ui.drain();
    assertEquals(3, calls.get());
    assertTrue(etlPaused());
  }

  private long dagPolls() {
    return backends.airflow.requests().stream()
        .filter(r -> r.path().equals("/api/v2/dags"))
        .count();
  }

  private boolean etlPaused() {
    return model.dags().stream()
        .filter(row -> row.dagId().equals(ETL))
        .findFirst()
        .orElseThrow()
        .dag()
        .paused();
  }

  private static String dagList(boolean etlPaused) {
    return "{\"total_entries\":1,\"dags\":[{\"dag_id\":\""
        + ETL
        + "\",\"dag_display_name\":\""
        + ETL
        + "\",\"is_paused\":"
        + etlPaused
        + ",\"description\":null,\"timetable_summary\":null,\"tags\":[],"
        + "\"has_import_errors\":false,\"next_dagrun_run_after\":null}]}";
  }

  @Test
  void runsOfTheOldConnectionAreNotReadFromTheNewOne() throws Exception {
    int listed = 40;
    var held = new java.util.concurrent.CountDownLatch(1);
    StringBuilder dags = new StringBuilder();
    for (int i = 0; i < listed; i++) {
      String id = "old_" + i;
      dags.append(i == 0 ? "" : ",").append("{\"dag_id\":\"").append(id).append("\"}");
      backends.airflow.on(
          "GET /api/v2/dags/" + id + "/dagRuns",
          request -> {
            try {
              held.await(60, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
            return com.example.datacraft.desktop.api.StubServer.Answer.json(
                200, "{\"dag_runs\":[],\"total_entries\":0}");
          });
    }
    backends.airflow.on(
        "GET /api/v2/dags", 200, "{\"dags\":[" + dags + "],\"total_entries\":" + listed + "}");
    try (FakeBackends other = new FakeBackends()) {
      var reading = DagRow.fetch(context.pipelines(), 1);
      ui.until(
          "the first runs are being read",
          () ->
              backends.airflow.requests().stream()
                  .anyMatch(request -> request.path().startsWith("/api/v2/dags/old_")));
      context
          .profiles()
          .saveAndActivate(
              new Profile(Profile.NEW, "B", other.engine.uri(), other.airflow.uri(), "admin", true),
              new Profile.Secrets(
                  Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD)))
          .join();
      held.countDown();
      reading.handle((rows, failure) -> null).join();
      assertTrue(
          other.airflow.requests().stream().noneMatch(request -> request.path().contains("old_")),
          "ids of the old connection mean nothing to the new one");
    } finally {
      held.countDown();
    }
  }

  @Test
  void aConfigurationBeyondTheReadersLimitsIsRefusedWithASentence() {
    for (String text :
        List.of(
            "{\"a\":" + "[".repeat(1500) + "]".repeat(1500) + "}",
            "{\"a\":" + "1".repeat(1200) + "}")) {
      var result = model.parseConf(text);
      assertTrue(result.value().isEmpty());
      assertTrue(result.error().startsWith("JSON 无法解析"), result.error());
    }
  }

  @Test
  void aGraphThatCouldNotBeReadIsReadAgain() throws Exception {
    String route = "GET /api/v2/dags/" + ETL + "/tasks";
    backends.airflow.on(route, 503, "{}");
    etlRuns();
    ui.until(
        "the graph was refused",
        () ->
            backends.airflow.requests().stream().anyMatch(r -> ("GET " + r.path()).equals(route)));
    backends.airflow.on(
        route,
        200,
        "{\"tasks\":[{\"task_id\":\"back\",\"task_display_name\":\"back\","
            + "\"downstream_task_ids\":[],\"operator_name\":\"x\"}],\"total_entries\":1}");
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (model.structure().isEmpty() && System.nanoTime() < deadline) {
      ticker.advance(PipelinesModel.IDLE);
      Thread.sleep(20);
      ui.drain();
    }
    assertEquals(List.of("back"), model.structure().stream().map(task -> task.taskId()).toList());
  }

  @Test
  void aSelectedRunThatLeavesTheRecentPageKeepsItsDetailsAndIsNotPolledForEver() throws Exception {
    List<DagRun> runs = etlRuns();
    DagRun failed = runs.get(1);
    model.selectRun(failed.runId());
    model.applyRuns(new PipelinesModel.DagRuns(ETL, List.of(runs.getFirst())));
    assertEquals(Optional.of(failed), model.selected(), "what is known about it stays");
    ticker.advance(Duration.ZERO);
    ui.until("its tasks are listed", () -> model.tasks().size() == 2);
    long asked = taskPolls(failed);
    for (int poll = 0; poll < 3; poll++) {
      ticker.advance(PipelinesModel.ACTIVE);
      Thread.sleep(100);
      ui.drain();
    }
    assertEquals(asked, taskPolls(failed), "a finished run does not change any more");
  }

  private long taskPolls(DagRun run) {
    return backends.airflow.requests().stream()
        .filter(r -> r.path().equals(runPath(run) + "/taskInstances"))
        .count();
  }

  @Test
  void comingBackToThePageDoesNotPollWhileAPauseIsOnItsWay() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    backends.airflow.on(
        "PATCH /api/v2/dags/" + ETL,
        request -> {
          try {
            release.await(60, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return StubServer.Answer.json(200, "{}");
        });
    var change = model.setPaused(ETL, true);
    try {
      long before = dagPolls();
      model.hidden();
      model.shown();
      ticker.advance(Duration.ZERO);
      Thread.sleep(200);
      ui.drain();
      assertEquals(before, dagPolls(), "the list would still show the old state");
      assertTrue(etlPaused());
    } finally {
      release.countDown();
    }
    change.join();
  }

  @Test
  void aLogLineLongerThanTheLimitIsStillShown() throws Exception {
    List<DagRun> runs = etlRuns();
    ticker.advance(Duration.ZERO);
    ui.until("the tasks are listed", () -> model.tasks().size() == 2);
    backends.airflow.on(
        "GET " + runPath(runs.getFirst()) + "/taskInstances/csv_to_parquet/logs/1",
        200,
        "{\"content\":[\"first\",\""
            + "x".repeat(PipelinesModel.LOG_LIMIT_CHARS + 1)
            + "\"],\"continuation_token\":null}");
    model.openLog(model.tasks().getFirst());
    ui.until("the log is read", () -> !model.logLoading().get());
    assertEquals(1, model.logLines().size(), "the newest line is always kept");
    assertEquals(1, model.logDropped().get(), "and the reader learns what is missing");
    model.closeLog();
    assertEquals(0, model.logDropped().get());
  }

  @Test
  void blankLinesCountTowardsWhatIsKeptOfALog() throws Exception {
    List<DagRun> runs = etlRuns();
    ticker.advance(Duration.ZERO);
    ui.until("the tasks are listed", () -> model.tasks().size() == 2);
    String blank = "\\n".repeat(LogChunk.MAX_LINES - 1);
    AtomicInteger parts = new AtomicInteger();
    backends.airflow.on(
        "GET " + runPath(runs.getFirst()) + "/taskInstances/csv_to_parquet/logs/1",
        request ->
            StubServer.Answer.json(
                200,
                "{\"content\":[\"%send %d\"],\"continuation_token\":\"more\"}"
                    .formatted(blank, parts.incrementAndGet())));
    model.openLog(model.tasks().getFirst());
    ui.until("the log is read", () -> !model.logLoading().get());
    assertEquals(0, model.logDropped().get());
    model.loadMoreLog();
    ui.until("the log goes on", () -> !model.logLoading().get());
    assertEquals(LogChunk.MAX_LINES, model.logLines().size());
    assertEquals("end 2", model.logLines().getLast());
    assertEquals(LogChunk.MAX_LINES, model.logDropped().get());
  }

  @Test
  void aLogThatIsTakenAwayTakesItsCountOfMissingLinesAlong() throws Exception {
    List<DagRun> runs = etlRuns();
    ticker.advance(Duration.ZERO);
    ui.until("the tasks are listed", () -> model.tasks().size() == 2);
    AtomicBoolean allowed = new AtomicBoolean(true);
    backends.airflow.on(
        "GET " + runPath(runs.getFirst()) + "/taskInstances/csv_to_parquet/logs/1",
        request ->
            allowed.getAndSet(false)
                ? StubServer.Answer.json(
                    200,
                    "{\"content\":[\"first\",\""
                        + "x".repeat(PipelinesModel.LOG_LIMIT_CHARS + 1)
                        + "\"],\"continuation_token\":\"more\"}")
                : StubServer.Answer.json(403, "{\"detail\":\"Forbidden\"}"));
    model.openLog(model.tasks().getFirst());
    ui.until("the log is read", () -> !model.logLoading().get());
    assertEquals(1, model.logDropped().get());
    // What a view sees at the moment the lines go.
    AtomicInteger missing = new AtomicInteger(-1);
    model
        .logLines()
        .addListener(
            (javafx.collections.ListChangeListener<String>)
                change -> missing.set(model.logDropped().get()));
    model.loadMoreLog();
    ui.until("the refusal is shown", () -> !model.logProblem().get().isEmpty());
    assertTrue(model.logLines().isEmpty());
    assertEquals(0, missing.get());
  }

  /** The ETL DAG's runs are answered without its newest, active one, which is selected. */
  private DagRun activeRunBeyondTheRecentOnes() throws Exception {
    DagRun active = etlRuns().getFirst();
    assertTrue(active.tone().active());
    assertEquals(active.runId(), model.selectedRun().get());
    backends.airflow.on(
        "GET /api/v2/dags/" + ETL + "/dagRuns",
        200,
        "{\"dag_runs\":[" + run("manual__newer", "success") + "],\"total_entries\":30}");
    return active;
  }

  private static String run(String id, String state) {
    return "{\"dag_run_id\":\""
        + id
        + "\",\"dag_id\":\""
        + ETL
        + "\",\"state\":\""
        + state
        + "\",\"run_type\":\"manual\",\"run_after\":\"2026-12-31T08:00:00Z\",\"conf\":{}}";
  }

  @Test
  void anActiveRunBeyondTheRecentOnesIsFollowedToItsEnd() throws Exception {
    DagRun active = activeRunBeyondTheRecentOnes();
    AtomicReference<String> state = new AtomicReference<>("running");
    backends.airflow.on(
        "GET " + runPath(active),
        request -> StubServer.Answer.json(200, run(active.runId(), state.get())));
    pollRuns();
    assertEquals(active.runId(), model.selected().orElseThrow().runId());
    pollRuns();
    assertTrue(model.selected().orElseThrow().tone().active());
    state.set("success");
    ui.until(
        "the end of the run is seen",
        () -> {
          ticker.advance(PipelinesModel.ACTIVE);
          return "success".equals(model.selected().orElseThrow().state());
        });
    assertEquals(active.runId(), model.selectedRun().get(), "it stays the selected one");
    assertEquals("success", model.lastSeen().get().state(), "views are told");
    long asked = reads(active);
    pollRuns();
    assertEquals(asked, reads(active), "a finished run does not change any more");
  }

  @Test
  void anActiveRunIsPolledAtTheFasterRateFromItsFirstSightOn() throws Exception {
    DagRun newest = etlRuns().getFirst();
    assertTrue(newest.tone().active());
    String path = "/api/v2/dags/" + ETL + "/dagRuns";
    java.util.function.LongSupplier polls =
        () -> backends.airflow.requests().stream().filter(r -> r.path().equals(path)).count();
    long before = polls.getAsLong();
    ticker.advance(PipelinesModel.ACTIVE);
    ui.until("the runs are read again", () -> polls.getAsLong() > before);
  }

  @Test
  void aSelectedRunThatWasDeletedGivesWayToTheNewestOne() throws Exception {
    DagRun active = activeRunBeyondTheRecentOnes();
    backends.airflow.on("GET " + runPath(active), 404, "{\"detail\":\"not found\"}");
    ui.until(
        "the newest run is selected",
        () -> {
          ticker.advance(PipelinesModel.ACTIVE);
          return "manual__newer".equals(model.selectedRun().get());
        });
  }

  @Test
  void aDagWhoseRunsWereAllDeletedHasNoneSelected() throws Exception {
    etlRuns();
    model.applyRuns(new PipelinesModel.DagRuns(ETL, List.of()));
    assertEquals(Optional.empty(), model.selected());
    assertTrue(model.runs().isEmpty());
  }

  private long reads(DagRun run) {
    return backends.airflow.requests().stream().filter(r -> r.path().equals(runPath(run))).count();
  }

  /** One more poll of the runs of the ETL DAG, up to its answer. */
  private void pollRuns() throws Exception {
    String path = "/api/v2/dags/" + ETL + "/dagRuns";
    java.util.function.LongSupplier polls =
        () -> backends.airflow.requests().stream().filter(r -> r.path().equals(path)).count();
    long before = polls.getAsLong();
    ui.until(
        "the runs are read again",
        () -> {
          ticker.advance(PipelinesModel.IDLE);
          return polls.getAsLong() > before;
        });
    Thread.sleep(100);
    ui.drain();
  }
}
