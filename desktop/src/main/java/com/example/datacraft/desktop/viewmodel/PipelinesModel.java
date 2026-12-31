package com.example.datacraft.desktop.viewmodel;

import com.example.datacraft.desktop.api.AirflowModels.Dag;
import com.example.datacraft.desktop.api.AirflowModels.DagRun;
import com.example.datacraft.desktop.api.AirflowModels.LogChunk;
import com.example.datacraft.desktop.api.AirflowModels.MonitorPage;
import com.example.datacraft.desktop.api.AirflowModels.Task;
import com.example.datacraft.desktop.api.AirflowModels.TaskInstance;
import com.example.datacraft.desktop.api.ApiException;
import com.example.datacraft.desktop.app.Preferences;
import com.example.datacraft.desktop.service.Declined;
import com.example.datacraft.desktop.service.JobCatalog;
import com.example.datacraft.desktop.service.PipelineService;
import com.example.datacraft.desktop.service.Poller;
import com.example.datacraft.desktop.service.Session;
import com.example.datacraft.desktop.service.Ticker;
import com.example.datacraft.desktop.service.TriggerService;
import com.example.datacraft.desktop.util.Lists;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

/**
 * The pipelines view: the DAG table with ribbons and pause switches, the runs of the selected DAG
 * and the tasks of the selected run, polled faster while something is still happening, plus
 * triggering and task logs read in parts.
 */
public final class PipelinesModel implements Visibility {

  public static final int RIBBON = 20;

  /** How many runs of the selected DAG are read and drawn as bars. */
  public static final int RUNS = 25;

  static final Duration DAGS = Duration.ofSeconds(10);
  static final Duration ACTIVE = Duration.ofSeconds(3);
  static final Duration IDLE = Duration.ofSeconds(15);

  /** About 2 MB of text: older lines are dropped from the top beyond it. */
  public static final int LOG_LIMIT_CHARS = 1024 * 1024;

  /** The runs fetched for one DAG: an answer for a DAG no longer selected is not shown. */
  record DagRuns(String dagId, List<DagRun> runs) {}

  /** The tasks fetched for one run: an answer for a run no longer selected is not shown. */
  record RunTasks(String dagId, String runId, MonitorPage<TaskInstance> page) {}

  /** A task log being read: which try, and the lines so far. */
  public record LogTarget(String dagId, String runId, String taskId, int mapIndex, int tryNumber) {}

  private final PipelineService service;
  private final JobCatalog catalog;
  private final ObjectMapper json;
  private final Executor ui;
  private final Poller<MonitorPage<DagRow>> dagPoller;
  private final Poller<DagRuns> runPoller;
  private final Poller<RunTasks> taskPoller;
  private boolean visible;
  private int pausesInFlight;
  private Session.Connection active;
  private DagRun confirmed;
  private long connectionGeneration;
  // Read by the pollers off the UI thread, written on it.
  private volatile String polledDag;
  private volatile String polledRun;
  private volatile boolean runsActive;

  private final ObservableList<DagRow> dags = FXCollections.observableArrayList();
  private final ObservableList<DagRun> runs = FXCollections.observableArrayList();
  private final ReadOnlyObjectWrapper<MonitorPage<TaskInstance>> taskPage =
      new ReadOnlyObjectWrapper<>();
  private final StringProperty taskProblem = new SimpleStringProperty("");
  // The selected DAG's tasks and their order, for the graph; read once per DAG and connection.
  private final ObservableList<Task> structure = FXCollections.observableArrayList();
  private final Map<String, List<Task>> structures = new java.util.HashMap<>();
  // Each request has its own token, so an answer from before a connection change is recognised.
  private final Map<String, Object> structuresLoading = new java.util.HashMap<>();
  private final StringProperty selectedDag = new SimpleStringProperty();
  private final StringProperty selectedRun = new SimpleStringProperty();
  private final StringProperty dagProblem = new SimpleStringProperty("");
  private final StringProperty dagCoverage = new SimpleStringProperty("");
  private final StringProperty detailProblem = new SimpleStringProperty("");
  private final BooleanProperty loaded = new SimpleBooleanProperty(false);
  private final BooleanProperty runsLoaded = new SimpleBooleanProperty(false);
  private final BooleanProperty connected = new SimpleBooleanProperty(false);

  private final ObservableList<String> logLines = FXCollections.observableArrayList();
  private final StringProperty logNext = new SimpleStringProperty("");
  private final StringProperty logProblem = new SimpleStringProperty("");
  private final BooleanProperty logLoading = new SimpleBooleanProperty(false);
  private LogTarget logTarget;
  private LogTarget logLoadingFor;
  private int logChars;

  public PipelinesModel(
      PipelineService service,
      JobCatalog catalog,
      ObjectMapper json,
      Session session,
      Preferences preferences,
      Ticker ticker,
      Executor ui) {
    this.service = service;
    this.catalog = catalog;
    this.json = json;
    this.ui = ui;
    this.dagPoller =
        new Poller<>(
            ticker,
            () -> DagRow.fetch(service, RIBBON),
            this::applyDags,
            failure -> dagProblem.set(PipelineService.describe(failure)),
            () -> preferences.refresh().scale(DAGS),
            ui);
    this.runPoller =
        new Poller<>(
            ticker,
            () -> {
              String dagId = polledDag;
              return dagId == null
                  ? CompletableFuture.completedFuture(new DagRuns(null, List.of()))
                  : service.runs(dagId, RUNS).thenApply(list -> new DagRuns(dagId, list));
            },
            this::applyRuns,
            failure -> detailProblem.set(PipelineService.describe(failure)),
            () -> preferences.refresh().scale(runsActive ? ACTIVE : IDLE),
            ui);
    this.taskPoller =
        new Poller<>(
            ticker,
            () -> {
              String dagId = polledDag;
              String runId = polledRun;
              return dagId == null || runId == null
                  ? CompletableFuture.completedFuture(new RunTasks(null, null, null))
                  : service
                      .taskInstances(dagId, runId)
                      .thenApply(page -> new RunTasks(dagId, runId, page));
            },
            this::applyTasks,
            this::taskFailed,
            () -> preferences.refresh().scale(ACTIVE),
            ui);
    active = session.current().orElse(null);
    connected.set(active != null);
    session.subscribe(
        connection ->
            ui.execute(
                () -> {
                  active = connection.orElse(null);
                  connectionGeneration++;
                  pausesInFlight = 0;
                  connected.set(connection.isPresent());
                  dagProblem.set("");
                  dagCoverage.set("");
                  dags.clear();
                  structures.clear();
                  structuresLoading.clear();
                  selectDag(null);
                  loaded.set(false);
                  if (visible) {
                    dagPoller.restart();
                  }
                }));
  }

  void applyDags(MonitorPage<DagRow> fresh) {
    dagProblem.set("");
    dagCoverage.set(Alerts.coverageDetail(fresh));
    Lists.reconcile(dags, fresh.rows(), DagRow::dagId);
    loaded.set(true);
    if (selectedDag.get() == null && !dags.isEmpty()) {
      selectDag(dags.getFirst().dagId());
    }
  }

  void applyRuns(DagRuns answer) {
    // The answer may have waited for the UI while the user selected another DAG.
    if (!java.util.Objects.equals(answer.dagId(), selectedDag.get())) {
      return;
    }
    List<DagRun> fresh = answer.runs();
    detailProblem.set("");
    // Keep the exact receipt visible until it reaches the recent-runs page.
    if (confirmed != null
        && fresh.stream().noneMatch(run -> run.runId().equals(confirmed.runId()))) {
      fresh =
          java.util.stream.Stream.concat(java.util.stream.Stream.of(confirmed), fresh.stream())
              .limit(RUNS)
              .toList();
    } else {
      confirmed = null;
    }
    Lists.reconcile(runs, fresh, DagRun::runId);
    runsLoaded.set(true);
    runsActive = runs.stream().anyMatch(run -> run.tone().active());
    if (selectedRun.get() == null && !runs.isEmpty()) {
      selectRun(runs.getFirst().runId());
    }
    // A finished run that starts again (cleared tasks) needs its tasks polled again.
    selected()
        .ifPresent(
            run -> {
              if (visible && run.tone().active() && !taskPoller.running()) {
                taskPoller.start();
              }
            });
  }

  void applyTasks(RunTasks answer) {
    // Scheduled runs of two DAGs can share a run id. Deliver coverage and rows together.
    if (answer.page() == null
        || !answer.dagId().equals(selectedDag.get())
        || !answer.runId().equals(selectedRun.get())) {
      return;
    }
    if (logTarget != null
        && answer.page().rows().stream()
            .noneMatch(
                task ->
                    task.taskId().equals(logTarget.taskId())
                        && task.mapIndex() == logTarget.mapIndex()
                        && task.tryNumber() == logTarget.tryNumber())) {
      closeLog();
    }
    taskPage.set(answer.page());
    taskProblem.set("");
    boolean finished = selected().map(run -> !run.tone().active()).orElse(false);
    if (finished && tasks().stream().noneMatch(task -> task.tone().active())) {
      taskPoller.stop();
    }
  }

  private void taskFailed(Throwable failure) {
    // A run-list refresh is not evidence that the task instances recovered. A transient outage
    // may preserve the last read in this scope, but a loss of access must not.
    closeLog();
    if (accessLost(failure)) {
      taskPage.set(null);
    }
    taskProblem.set(PipelineService.describe(failure));
  }

  private static boolean accessLost(Throwable failure) {
    return ApiException.of(failure)
        .map(
            error ->
                switch (error.error()) {
                  case UNAUTHORIZED, FORBIDDEN, NOT_FOUND -> true;
                  default -> false;
                })
        .orElse(false);
  }

  private void resetTasks() {
    closeLog();
    taskPage.set(null);
    taskProblem.set("");
  }

  public Optional<DagRun> selected() {
    String runId = selectedRun.get();
    return runs.stream().filter(run -> run.runId().equals(runId)).findFirst();
  }

  public void selectDag(String dagId) {
    if (dagId != null && dagId.equals(selectedDag.get())) {
      return;
    }
    selectedDag.set(dagId);
    polledDag = dagId;
    confirmed = null;
    selectedRun.set(null);
    polledRun = null;
    runs.clear();
    runsLoaded.set(false);
    runsActive = false;
    resetTasks();
    detailProblem.set("");
    structure.setAll(dagId == null ? List.of() : structures.getOrDefault(dagId, List.of()));
    if (dagId != null && !structures.containsKey(dagId) && !structuresLoading.containsKey(dagId)) {
      loadStructure(dagId);
    }
    if (visible && dagId != null) {
      runPoller.restart();
    } else {
      runPoller.stop();
    }
    taskPoller.stop();
  }

  /**
   * Reads a DAG's tasks for the graph. An answer for a DAG no longer selected is kept for later but
   * not shown; a failure leaves the graph to lay the task instances out by themselves.
   */
  private void loadStructure(String dagId) {
    Object request = new Object();
    structuresLoading.put(dagId, request);
    service
        .tasks(dagId)
        .whenComplete(
            (list, failure) ->
                ui.execute(
                    () -> {
                      if (!structuresLoading.remove(dagId, request) || failure != null) {
                        return; // a connection change superseded it, or Airflow refused
                      }
                      structures.put(dagId, list);
                      if (dagId.equals(selectedDag.get())) {
                        structure.setAll(list);
                      }
                    }));
  }

  public void selectRun(String runId) {
    if (runId != null && runId.equals(selectedRun.get())) {
      return;
    }
    if (confirmed != null && !confirmed.runId().equals(runId)) {
      confirmed = null;
    }
    selectedRun.set(runId);
    polledRun = runId;
    resetTasks();
    if (visible && runId != null) {
      taskPoller.restart();
    } else {
      taskPoller.stop();
    }
  }

  /**
   * Pauses or resumes a DAG; the switch moves at once and moves back if Airflow refuses. The DAG
   * list is not polled while the change is on its way: a poll that started before it would answer
   * with the old state and move the switch back. Polling resumes, with a fresh read, once every
   * change has been answered.
   */
  public CompletableFuture<Void> setPaused(String dagId, boolean paused) {
    long generation = connectionGeneration;
    replaceDag(dagId, paused);
    pausesInFlight++;
    dagPoller.stop();
    return service
        .setPaused(dagId, paused)
        .whenComplete(
            (ignored, failure) ->
                ui.execute(
                    () -> {
                      if (generation != connectionGeneration) {
                        return;
                      }
                      if (failure != null) {
                        replaceDag(dagId, !paused);
                      }
                      pausesInFlight--;
                      if (pausesInFlight == 0 && visible) {
                        dagPoller.start();
                      }
                    }));
  }

  private void replaceDag(String dagId, boolean paused) {
    for (int index = 0; index < dags.size(); index++) {
      DagRow row = dags.get(index);
      if (row.dagId().equals(dagId) && row.dag().paused() != paused) {
        Dag dag = row.dag();
        dags.set(
            index,
            new DagRow(
                new Dag(
                    dag.dagId(),
                    dag.displayName(),
                    paused,
                    dag.description(),
                    dag.schedule(),
                    dag.tags(),
                    dag.importErrors(),
                    dag.nextRun()),
                row.runs(),
                row.runsKnown()));
      }
    }
  }

  public CompletableFuture<Optional<String>> pendingTrigger(String dagId) {
    return active == null
        ? CompletableFuture.completedFuture(Optional.empty())
        : service.triggers().pending(active, dagId);
  }

  public CompletableFuture<TriggerService.Result> trigger(
      String dagId, Map<String, Object> conf, String note) {
    return active == null
        ? disconnected()
        : follow(dagId, service.triggers().submit(active, dagId, conf, note));
  }

  public CompletableFuture<TriggerService.Result> confirmTrigger(String dagId, String id) {
    return active == null
        ? disconnected()
        : follow(dagId, service.triggers().confirm(active, dagId, id));
  }

  public CompletableFuture<Boolean> abandonTrigger(String dagId, String id) {
    return active == null ? disconnected() : service.triggers().abandon(active, dagId, id);
  }

  private static <T> CompletableFuture<T> disconnected() {
    return CompletableFuture.failedFuture(new Declined("连接已断开。"));
  }

  private CompletableFuture<TriggerService.Result> follow(
      String dagId, CompletableFuture<TriggerService.Result> request) {
    long generation = connectionGeneration;
    return request.thenApply(
        result -> {
          if (result instanceof TriggerService.Confirmed receipt) {
            ui.execute(
                () -> {
                  if (generation != connectionGeneration || !service.current(active)) {
                    return;
                  }
                  if (dagId.equals(selectedDag.get())) {
                    DagRun run = receipt.run();
                    if (runs.stream().noneMatch(item -> item.runId().equals(run.runId()))) {
                      confirmed = run;
                      runs.addFirst(run);
                      if (runs.size() > RUNS) {
                        runs.removeLast();
                      }
                      runsLoaded.set(true);
                    }
                    selectRun(run.runId());
                    if (visible) {
                      runPoller.restart();
                    }
                  }
                  dagPoller.refresh();
                });
          }
          return result;
        });
  }

  /** The known parameters of a DAG, for the trigger form. */
  public Optional<JobCatalog.Entry> catalogEntry(String dagId) {
    return catalog.dag(dagId);
  }

  /** The non-blank form values as a run configuration. */
  public static Map<String, Object> conf(Map<String, String> values) {
    Map<String, Object> conf = new LinkedHashMap<>();
    values.forEach(
        (key, value) -> {
          if (key != null && !key.isBlank() && value != null && !value.isBlank()) {
            conf.put(key.strip(), value);
          }
        });
    return conf;
  }

  /** A JSON object typed by the user, or the reason it is not one. */
  public Result<Map<String, Object>> parseConf(String text) {
    if (text == null || text.isBlank()) {
      return Result.ok(Map.of());
    }
    try {
      // Keep arbitrary configuration numbers exact through both the tree and untyped-map stages.
      // The shared transport mapper keeps its protocol defaults; this reader owns the override.
      ObjectReader reader =
          json.reader()
              .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
              .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
              .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
      JsonNode node = reader.readTree(text);
      if (node == null || !node.isObject()) {
        return Result.error("配置必须是一个 JSON 对象，例如 {\"input\": \"…\"}。");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> conf = reader.treeToValue(node, LinkedHashMap.class);
      return Result.ok(conf);
    } catch (JsonProcessingException malformed) {
      return Result.error(
          "JSON 无法解析：第 "
              + malformed.getLocation().getLineNr()
              + " 行第 "
              + malformed.getLocation().getColumnNr()
              + " 列。");
    }
  }

  /** Converts only configurations the text form can round-trip without changing their meaning. */
  public Result<List<ParamRow>> formRows(String dagId, Map<String, Object> conf) {
    Map<String, String> values = new LinkedHashMap<>();
    for (Map.Entry<String, Object> entry : conf.entrySet()) {
      String key = entry.getKey();
      if (key.isBlank()
          || !key.equals(key.strip())
          || key.codePoints().anyMatch(Character::isISOControl)
          || !(entry.getValue() instanceof String value)
          || value.isBlank()
          || value.codePoints().anyMatch(Character::isISOControl)) {
        return Result.error("此配置包含表单无法原样保留的类型、空值或字符，请继续使用 JSON 编辑。");
      }
      values.put(key, value);
    }
    return Result.ok(ParamForm.rows(catalogEntry(dagId), values));
  }

  /** A value or the sentence explaining why there is none. */
  public record Result<T>(Optional<T> value, String error) {
    static <T> Result<T> ok(T value) {
      return new Result<>(Optional.of(value), "");
    }

    static <T> Result<T> error(String error) {
      return new Result<>(Optional.empty(), error);
    }
  }

  /** Opens only a try from the current page. Distinct runs may have identical task values. */
  public boolean openLog(TaskInstance task) {
    String dagId = selectedDag.get();
    String runId = selectedRun.get();
    if (dagId == null
        || runId == null
        || !service.current(active)
        || !taskProblem.get().isBlank()
        || task == null
        || task.tryNumber() < 1
        || tasks().stream().noneMatch(row -> row == task)) {
      return false;
    }
    logTarget = new LogTarget(dagId, runId, task.taskId(), task.mapIndex(), task.tryNumber());
    logLines.clear();
    logChars = 0;
    logNext.set("");
    logProblem.set("");
    loadLog();
    return true;
  }

  /** Reads the next part of the open log. */
  public void loadMoreLog() {
    if (logTarget != null && !logNext.get().isEmpty()) {
      loadLog();
    }
  }

  public boolean hasLogTarget() {
    return logTarget != null;
  }

  public void closeLog() {
    logTarget = null;
    logLoadingFor = null;
    logLoading.set(false);
    logLines.clear();
    logChars = 0;
    logNext.set("");
    logProblem.set("");
  }

  private void loadLog() {
    LogTarget target = logTarget;
    if (logLoadingFor == target) {
      return; // this log's next part is already on its way
    }
    // A request for a log that was closed meanwhile is superseded, not waited for.
    logLoadingFor = target;
    logLoading.set(true);
    service
        .log(
            active,
            target.dagId(),
            target.runId(),
            target.taskId(),
            target.mapIndex(),
            target.tryNumber(),
            logNext.get())
        .whenComplete(
            (chunk, failure) ->
                ui.execute(
                    () -> {
                      if (logLoadingFor == target) {
                        logLoadingFor = null;
                        logLoading.set(false);
                      }
                      if (target != logTarget) {
                        return;
                      }
                      if (failure != null) {
                        if (accessLost(failure)) {
                          logLines.clear();
                          logChars = 0;
                          logNext.set("");
                        }
                        logProblem.set(PipelineService.describe(failure));
                        return;
                      }
                      appendLog(chunk);
                    }));
  }

  private void appendLog(LogChunk chunk) {
    logLines.addAll(chunk.lines());
    for (String line : chunk.lines()) {
      logChars += line.length();
    }
    int drop = 0;
    while (logChars > LOG_LIMIT_CHARS && drop < logLines.size()) {
      logChars -= logLines.get(drop).length();
      drop++;
    }
    if (drop > 0) {
      logLines.remove(0, drop);
    }
    logNext.set(chunk.next().orElse(""));
  }

  @Override
  public void shown() {
    visible = true;
    dagPoller.start();
    if (selectedDag.get() != null) {
      runPoller.start();
    }
    if (selectedRun.get() != null) {
      taskPoller.start();
    }
  }

  @Override
  public void hidden() {
    visible = false;
    dagPoller.stop();
    runPoller.stop();
    taskPoller.stop();
  }

  public void refresh() {
    dagPoller.refresh();
    runPoller.refresh();
    if (selectedRun.get() != null && !taskPoller.running() && visible) {
      taskPoller.start();
    } else {
      taskPoller.refresh();
    }
  }

  public ObservableList<DagRow> dags() {
    return dags;
  }

  public ObservableList<DagRun> runs() {
    return runs;
  }

  /** Null until a successful read in the selected DAG and run. */
  public ReadOnlyObjectProperty<MonitorPage<TaskInstance>> taskPage() {
    return taskPage.getReadOnlyProperty();
  }

  public List<TaskInstance> tasks() {
    return taskPage.get() == null ? List.of() : taskPage.get().rows();
  }

  public ReadOnlyStringProperty taskProblem() {
    return taskProblem;
  }

  /** The selected DAG's tasks with their downstream tasks; empty until Airflow answered. */
  public ObservableList<Task> structure() {
    return structure;
  }

  public ReadOnlyStringProperty selectedDag() {
    return selectedDag;
  }

  public ReadOnlyStringProperty selectedRun() {
    return selectedRun;
  }

  public ReadOnlyStringProperty dagProblem() {
    return dagProblem;
  }

  /** Which part of the visible DAGs the list holds, or empty when it holds all of them. */
  public ReadOnlyStringProperty dagCoverage() {
    return dagCoverage;
  }

  public ReadOnlyStringProperty detailProblem() {
    return detailProblem;
  }

  public ReadOnlyBooleanProperty loaded() {
    return loaded;
  }

  /** Whether the selected DAG's runs have been read at least once since it was selected. */
  public ReadOnlyBooleanProperty runsLoaded() {
    return runsLoaded;
  }

  public ReadOnlyBooleanProperty connected() {
    return connected;
  }

  public ObservableList<String> logLines() {
    return logLines;
  }

  /** The continuation token of the open log; empty when it is read to its current end. */
  public ReadOnlyStringProperty logNext() {
    return logNext;
  }

  public ReadOnlyStringProperty logProblem() {
    return logProblem;
  }

  public ReadOnlyBooleanProperty logLoading() {
    return logLoading;
  }
}
