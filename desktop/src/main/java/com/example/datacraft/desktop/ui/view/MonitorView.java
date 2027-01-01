package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.api.AirflowModels;
import com.example.datacraft.desktop.api.AirflowModels.ActiveTask;
import com.example.datacraft.desktop.api.AirflowModels.ImportError;
import com.example.datacraft.desktop.api.AirflowModels.Pool;
import com.example.datacraft.desktop.api.EngineModels.Status;
import com.example.datacraft.desktop.service.BackendStatus.State;
import com.example.datacraft.desktop.service.ConnectionMonitor;
import com.example.datacraft.desktop.service.ConnectionMonitor.Sample;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.EmptyState;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.Icons.Glyph;
import com.example.datacraft.desktop.ui.component.Meter;
import com.example.datacraft.desktop.ui.component.Page;
import com.example.datacraft.desktop.ui.component.Rows;
import com.example.datacraft.desktop.ui.component.Sparkline;
import com.example.datacraft.desktop.ui.component.StatusRing;
import com.example.datacraft.desktop.ui.component.Tones;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.util.Formats;
import com.example.datacraft.desktop.viewmodel.Alerts.Alert;
import com.example.datacraft.desktop.viewmodel.Alerts.Level;
import com.example.datacraft.desktop.viewmodel.Labels;
import com.example.datacraft.desktop.viewmodel.LatencyStats;
import com.example.datacraft.desktop.viewmodel.MonitorModel;
import com.example.datacraft.desktop.viewmodel.StatusModel;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Consumer;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * 监控, the live picture: what needs attention first, then the engine's load and counters and
 * Airflow's components, both backends' latency over the last checks, the tasks running or waiting
 * now, the pools' slots and the DAG files that fail to parse. Every figure updates in place; rows
 * that do not change are not rebuilt.
 */
public final class MonitorView implements View {

  /** The sections' titles, also their accessible names. */
  static final String ATTENTION = "需要关注";

  static final String TASKS = "运行与等待";
  static final String POOLS = "资源池";
  static final String IMPORT_ERRORS = "DAG 导入错误";

  private final MonitorModel model;
  private final Clock clock;
  private final Dialogs dialogs;
  private final Consumer<String> openPipeline;
  private final Runnable openSettings;
  private final StackPane root = new StackPane();

  public MonitorView(
      MonitorModel model,
      StatusModel status,
      Clock clock,
      Consumer<String> openPipeline,
      Runnable openSettings,
      Dialogs dialogs) {
    this.model = model;
    this.clock = clock;
    this.dialogs = dialogs;
    this.openPipeline = openPipeline;
    this.openSettings = openSettings;

    GridPane tiles = new GridPane(Page.GUTTER, Page.GUTTER);
    for (int column = 0; column < 2; column++) {
      ColumnConstraints share = new ColumnConstraints();
      share.setPercentWidth(50);
      share.setHgrow(Priority.ALWAYS);
      tiles.getColumnConstraints().add(share);
    }
    tiles.add(engineTile(), 0, 0);
    tiles.add(airflowTile(status), 1, 0);

    ScrollPane scroll =
        Page.scrolling(attention(status), tiles, latency(), tasks(), pools(), importErrors());

    EmptyState empty = new EmptyState().set(Glyph.LINK, "先连接你的引擎与 Airflow", "添加连接", openSettings);
    root.getChildren().addAll(scroll, empty);
    empty.visibleProperty().bind(model.connected().not());
    scroll.visibleProperty().bind(model.connected());
  }

  // ---------- 需要关注 ----------

  private Node attention(StatusModel status) {
    VBox rows = new VBox();
    Rows.bind(rows, model.alerts(), this::alertRow, this::updateAlert);
    Label checked = Controls.label("", "caption");
    checked.setGraphic(Icons.of(Glyph.CLOCK, 14));
    checked.setTooltip(Controls.tip("检查时间。这里只统计当前账号可见的运行、资源池与 DAG 文件。"));
    checked.visibleProperty().bind(model.updatedAt().isNotNull());
    HBox allClear = clean("一切正常");
    var healthy =
        Bindings.createBooleanBinding(
            () ->
                status.snapshot().get().engine().state() == State.UP
                    && status.snapshot().get().airflow().state() == State.UP,
            status.snapshot());
    allClear
        .visibleProperty()
        .bind(Bindings.isEmpty(model.alerts()).and(model.loaded()).and(healthy));
    Label pending = Page.collapsing(Page.note("正在检查"));
    pending
        .visibleProperty()
        .bind(Bindings.isEmpty(model.alerts()).and(allClear.visibleProperty().not()));
    checked
        .textProperty()
        .bind(
            Bindings.createStringBinding(
                () ->
                    model.updatedAt().get() == null
                        ? ""
                        : Formats.clock(model.updatedAt().get(), ZoneId.systemDefault()),
                model.updatedAt()));
    Label count = Controls.label("", "count-badge");
    count.textProperty().bind(model.alertCount().asString());
    count.visibleProperty().bind(model.alertCount().greaterThan(0));
    count.managedProperty().bind(count.visibleProperty());
    return Page.section(
        Page.heading(ATTENTION, count, Controls.grow(), checked),
        Page.sheet(pending, allClear, rows));
  }

  private HBox alertRow() {
    StackPane icon = new StackPane();
    icon.getStyleClass().add("alert-mark");
    Label title = Controls.compactLabel("");
    Label detail = Controls.compactLabel("", "caption");
    VBox text = new VBox(title, detail);
    text.setMinWidth(0);
    HBox.setHgrow(text, Priority.ALWAYS);
    Button details = Controls.button("详情", () -> {}, "quiet");
    Button action = Controls.button("", () -> {}, "quiet");
    HBox row = Controls.row(12, icon, text, details, action);
    row.getStyleClass().addAll("monitor-row", "alert-row");
    return row;
  }

  private void updateAlert(HBox row, Alert alert) {
    StackPane icon = (StackPane) row.getChildren().get(0);
    VBox text = (VBox) row.getChildren().get(1);
    Button details = (Button) row.getChildren().get(2);
    Button action = (Button) row.getChildren().get(3);
    boolean failed = alert.level() == Level.FAILED;
    row.getStyleClass().removeAll("failed", "warning");
    row.getStyleClass().add(failed ? "failed" : "warning");
    icon.getChildren().setAll(Icons.of(failed ? Glyph.CROSS : Glyph.WARNING, 16));
    ((Label) text.getChildren().get(0)).setText(alert.title());
    String firstLine = alert.detail().lines().findFirst().orElse("");
    ((Label) text.getChildren().get(1)).setText(Formats.preview(firstLine, 96));
    row.setAccessibleText(alert.title());
    details.setOnAction(event -> dialogs.details(alert.title(), alert.detail()));
    details.setVisible(!alert.detail().isBlank());
    details.setManaged(details.isVisible());
    switch (alert.target()) {
      case SETTINGS -> {
        action.setText("检查连接");
        action.setOnAction(event -> openSettings.run());
        action.setVisible(true);
      }
      case PIPELINE -> {
        action.setText("打开流水线");
        action.setOnAction(event -> alert.dagId().ifPresent(openPipeline));
        action.setVisible(alert.dagId().isPresent());
      }
      case MONITOR -> action.setVisible(false);
    }
    action.setManaged(action.isVisible());
  }

  // ---------- engine and Airflow tiles ----------

  private Node engineTile() {
    Label version = Controls.compactLabel("", "chip", "latin");
    version.setMaxWidth(120);
    version.managedProperty().bind(version.visibleProperty());
    Button details =
        Controls.iconButton(
            Icons.of(Glyph.INFO, 16),
            "引擎运行详情",
            () -> dialogs.details("引擎运行详情", engineDetails(model.engine().get())));
    details.visibleProperty().bind(model.engine().isNotNull());
    details.managedProperty().bind(details.visibleProperty());
    Label load = Controls.label("—", "figure");
    Label limit = Controls.label("", "caption");
    Meter meter = new Meter(10);
    HBox.setHgrow(meter, Priority.ALWAYS);
    HBox loadRow = Controls.row(10, load, limit);
    loadRow.setAlignment(Pos.BASELINE_LEFT);
    Label started = metric();
    Label succeeded = metric();
    Label failed = metric();
    Label rejected = metric();
    HBox counters =
        Controls.row(
            0,
            metricBox(started, "开始"),
            metricBox(succeeded, "成功"),
            metricBox(failed, "失败"),
            metricBox(rejected, "拒绝"));
    Label uptime = Controls.label("", "caption");
    Button problem = problem(model.engineProblem(), "引擎状态未更新");
    Label unsupported = Controls.label("此引擎版本不提供运行状态", "secondary");
    unsupported.visibleProperty().bind(model.engineUnsupported());
    unsupported.managedProperty().bind(unsupported.visibleProperty());
    Label waiting = Page.collapsing(Controls.label("", "secondary"));
    waiting
        .textProperty()
        .bind(Bindings.when(model.engineProblem().isEmpty()).then("正在读取").otherwise("暂无数据"));
    waiting.visibleProperty().bind(model.engine().isNull().and(model.engineUnsupported().not()));
    // One quarter each; the spare height of the taller neighbour goes between the three rows.
    for (javafx.scene.Node counter : counters.getChildren()) {
      HBox.setHgrow(counter, Priority.ALWAYS);
      ((javafx.scene.layout.Region) counter).setPrefWidth(0);
    }
    VBox body = new VBox(loadRow, spare(), meter, spare(), counters);
    VBox.setVgrow(body, Priority.ALWAYS);
    body.visibleProperty().bind(model.engine().isNotNull());
    body.managedProperty().bind(body.visibleProperty());
    VBox tile =
        tile(
            Page.heading(
                ConnectionMonitor.ENGINE, version, problem, Controls.grow(), uptime, details),
            body,
            unsupported,
            waiting);
    Runnable show =
        () -> {
          Status status = model.engine().get();
          if (status == null) {
            version.setVisible(false);
            return;
          }
          version.setVisible(!status.version().isBlank());
          version.setText("v" + status.version());
          load.setText(
              Formats.compactCount(status.active().size())
                  + " / "
                  + Formats.compactCount(status.maxConcurrentRuns()));
          limit.setText("同时运行");
          meter.set(
              status.maxConcurrentRuns(),
              List.of(new Meter.Part(status.active().size(), "running")));
          started.setText(Formats.compactCount(status.started()));
          succeeded.setText(Formats.compactCount(status.succeeded()));
          failed.setText(Formats.compactCount(status.failed()));
          rejected.setText(Formats.compactCount(status.rejected()));
          uptime.setText("已运行 " + Formats.duration(status.uptime()));
        };
    model.engine().addListener((property, before, now) -> show.run());
    show.run();
    return tile;
  }

  private static String engineDetails(Status status) {
    return """
        版本  %s
        作业  %d
        同时运行  %d / %d
        开始  %d
        成功  %d
        失败  %d
        拒绝  %d

        %s"""
        .formatted(
            status.version(),
            status.jobs(),
            status.active().size(),
            status.maxConcurrentRuns(),
            status.started(),
            status.succeeded(),
            status.failed(),
            status.rejected(),
            activeRuns(status));
  }

  private static String activeRuns(Status status) {
    if (status.active().isEmpty()) {
      return "没有正在运行的作业";
    }
    StringBuilder text = new StringBuilder();
    status
        .active()
        .forEach(
            run ->
                text.append(run.job())
                    .append("  ")
                    .append(Formats.duration(run.elapsed()))
                    .append('\n'));
    return text.toString().strip();
  }

  private Node airflowTile(StatusModel status) {
    Label version = Controls.compactLabel("", "chip", "latin");
    version.setMaxWidth(120);
    version.textProperty().bind(model.airflowVersion().map(value -> "v" + value));
    version.visibleProperty().bind(model.airflowVersion().isNotEmpty());
    version.managedProperty().bind(version.visibleProperty());
    ComponentRow database = new ComponentRow("元数据库");
    ComponentRow scheduler = new ComponentRow("调度器");
    ComponentRow triggerer = new ComponentRow("触发器");
    ComponentRow processor = new ComponentRow("DAG 处理器");
    VBox components = new VBox(12, database, scheduler, triggerer, processor);
    components.managedProperty().bind(components.visibleProperty());
    Label missing = Controls.label("", "secondary");
    missing.visibleProperty().bind(components.visibleProperty().not());
    missing.managedProperty().bind(missing.visibleProperty());
    VBox tile = tile(Page.heading(ConnectionMonitor.AIRFLOW, version), components, missing);
    Runnable show =
        () -> {
          var snapshot = status.snapshot().get();
          components.setVisible(snapshot.airflowHealth().isPresent());
          missing.setText(snapshot.airflow().state() == State.CONNECTING ? "正在读取" : "暂无数据");
          snapshot
              .airflowHealth()
              .ifPresent(
                  value -> {
                    Instant checkedAt = snapshot.airflow().checkedAt();
                    database.showState(value.metadatabase(), "");
                    scheduler.update(value.scheduler(), checkedAt);
                    triggerer.setVisible(value.triggerer().present());
                    triggerer.update(value.triggerer(), checkedAt);
                    processor.setVisible(value.dagProcessor().isPresent());
                    value
                        .dagProcessor()
                        .ifPresent(component -> processor.update(component, checkedAt));
                  });
        };
    status.snapshot().addListener((property, before, now) -> show.run());
    show.run();
    return tile;
  }

  /** Keep the same nodes across polls, including their accessibility identities and tooltips. */
  private final class ComponentRow extends HBox {
    private final StatusRing ring = StatusRing.dot();
    private final Label beat = Controls.label("", "caption");
    private final String name;

    ComponentRow(String name) {
      super(10);
      this.name = name;
      setAlignment(Pos.CENTER_LEFT);
      managedProperty().bind(visibleProperty());
      getStyleClass().add("component-row");
      getChildren().addAll(ring, Controls.label(name, ""), Controls.grow(), beat);
    }

    void update(AirflowModels.Component component, Instant checkedAt) {
      showState(component, ConnectionMonitor.heartbeatWarning(component.heartbeat(), checkedAt));
    }

    void showState(AirflowModels.Component component, String warning) {
      boolean healthy = component.healthy();
      String state = !healthy ? "异常" : warning.isEmpty() ? "正常" : warning;
      String tone = !healthy ? "failed" : warning.isEmpty() ? "success" : "warning";
      ring.set(tone, name + " " + state);
      String text =
          healthy && warning.isEmpty()
              ? component
                  .heartbeat()
                  .map(at -> "心跳 " + Formats.ago(at, clock.instant()))
                  .orElse(state)
              : state;
      beat.setText(text);
      setAccessibleText(name + " " + text);
    }
  }

  /** One of the two sections that share a row; their sheets end at the same height. */
  private static VBox tile(HBox heading, Node... content) {
    VBox sheet = Page.roomySheet(12, content);
    VBox.setVgrow(sheet, Priority.ALWAYS);
    return Page.section(heading, sheet);
  }

  /** At least the usual gap, and its share of whatever height is left over. */
  private static javafx.scene.layout.Region spare() {
    javafx.scene.layout.Region gap = Controls.grow();
    gap.setMinHeight(12);
    return gap;
  }

  private static Label metric() {
    return Controls.label("—", "figure-small");
  }

  private static VBox metricBox(Label figure, String caption) {
    VBox box = new VBox(0, figure, Controls.label(caption, "caption"));
    box.getStyleClass().add("metric-box");
    return box;
  }

  // ---------- latency and availability ----------

  private Node latency() {
    return Page.section(
        Page.heading("延迟"),
        Page.roomySheet(
            12,
            latencyRow(
                ConnectionMonitor.ENGINE,
                Glyph.ENGINE,
                model.engineSamples(),
                model.engineLatency()),
            latencyRow(
                ConnectionMonitor.AIRFLOW,
                Glyph.AIRFLOW,
                model.airflowSamples(),
                model.airflowLatency())));
  }

  private Node latencyRow(
      String name,
      Glyph glyph,
      ObservableValue<List<Sample>> samples,
      ObservableValue<LatencyStats> stats) {
    Label title = Controls.label(name, "");
    title.setMinWidth(88);
    Sparkline line = new Sparkline(ConnectionMonitor.HISTORY, 40);
    HBox.setHgrow(line, Priority.ALWAYS);
    Label latest = Controls.label("—", "figure-small");
    Tooltip spread = Controls.tip("");
    VBox figures = new VBox(0, latest, Controls.label("最近", "caption"));
    Tooltip.install(figures, spread);
    figures.setMinWidth(72);
    figures.setAlignment(Pos.CENTER_RIGHT);
    Label availability = Controls.label("—", "figure-small");
    VBox share = new VBox(0, availability, Controls.label("可用", "caption"));
    share.setMinWidth(64);
    share.setAlignment(Pos.CENTER_RIGHT);
    HBox row = Controls.row(16, Icons.of(glyph, 18), title, line, figures, share);
    row.getStyleClass().add("latency-row");
    line.set(samples.getValue());
    samples.addListener((property, before, now) -> line.set(now));
    Runnable show =
        () -> {
          LatencyStats value = stats.getValue();
          latest.setText(value.latest().map(Formats::latency).orElse("—"));
          spread.setText(
              value.median().isPresent()
                  ? "中位  "
                      + Formats.latency(value.median().get())
                      + "\n最慢  "
                      + Formats.latency(value.worst().orElseThrow())
                  : "还没有回答");
          double ratio = value.availability();
          availability.setText(ratio < 0 ? "—" : Math.round(ratio * 1000) / 10.0 + "%");
          availability.getStyleClass().removeAll("text-success", "text-warning", "text-failed");
          if (ratio >= 0) {
            availability
                .getStyleClass()
                .add(
                    ratio >= 0.99 ? "text-success" : ratio >= 0.9 ? "text-warning" : "text-failed");
          }
          row.setAccessibleText(
              name
                  + " 延迟 "
                  + latest.getText()
                  + "，可用 "
                  + availability.getText()
                  + "，"
                  + spread.getText().replace("\n", "，").replace("  ", " "));
        };
    stats.addListener((property, before, now) -> show.run());
    show.run();
    return row;
  }

  // ---------- running tasks ----------

  private Node tasks() {
    VBox rows = new VBox();
    Rows<ActiveTask, HBox> bound = Rows.bind(rows, model.tasks(), this::taskRow, this::updateTask);
    model.applied().addListener((property, before, now) -> bound.refresh());
    Label count = Controls.label("", "count-badge", "quiet-badge");
    count.textProperty().bind(model.taskCount());
    count.visibleProperty().bind(model.taskCount().isNotEmpty());
    count.managedProperty().bind(count.visibleProperty());
    return Page.section(
        Page.heading(
            TASKS,
            count,
            problem(model.tasksProblem(), "任务未更新"),
            problem(model.taskCoverage(), "仅部分任务")),
        Page.sheet(
            rows,
            Page.missing(
                "没有运行或等待的任务",
                Bindings.isEmpty(model.tasks()),
                model.loaded(),
                either(model.tasksProblem(), model.taskCoverage()))));
  }

  private HBox taskRow() {
    StatusRing ring = StatusRing.dot();
    Label dag = Controls.compactLabel("", "latin");
    Label task = Controls.compactLabel("", "latin", "secondary");
    HBox names = Controls.row(6, dag, Controls.label("›", "secondary"), task);
    names.setMinWidth(0);
    HBox.setHgrow(names, Priority.ALWAYS);
    Label state = Controls.label("", "chip");
    Label time = Controls.label("", "caption", "latin");
    time.setMinWidth(72);
    time.setAlignment(Pos.CENTER_RIGHT);
    HBox row = Controls.row(12, ring, names, state, time);
    row.getStyleClass().addAll("monitor-row", "clickable");
    // Once per row: the row's current task is its user data.
    Controls.activatable(
        row,
        () -> {
          if (row.getUserData() instanceof ActiveTask current) {
            openPipeline.accept(current.dagId());
          }
        });
    return row;
  }

  private void updateTask(HBox row, ActiveTask task) {
    StatusRing ring = (StatusRing) row.getChildren().get(0);
    HBox names = (HBox) row.getChildren().get(1);
    Label state = (Label) row.getChildren().get(2);
    Label time = (Label) row.getChildren().get(3);
    String label = Labels.state(task.state());
    ring.set(Tones.of(task.tone()), label);
    ((Label) names.getChildren().get(0)).setText(task.dagId());
    String attempt = Labels.attempt(task.mapIndex(), task.tryNumber());
    String taskName = task.taskId() + (attempt.isEmpty() ? "" : " · " + attempt);
    ((Label) names.getChildren().get(2)).setText(taskName);
    state.setText(label);
    Instant now = clock.instant();
    time.setText(
        task.startDate()
            .map(at -> Formats.duration(elapsed(at, now)))
            .orElseGet(() -> task.queuedAt().map(at -> Formats.ago(at, now)).orElse("")));
    row.setAccessibleText(task.dagId() + " " + taskName + " " + label);
  }

  private static Duration elapsed(Instant from, Instant to) {
    Duration elapsed = Duration.between(from, to);
    return elapsed.isNegative() ? Duration.ZERO : elapsed;
  }

  // ---------- pools ----------

  private Node pools() {
    VBox rows = new VBox();
    Rows.bind(rows, model.pools(), this::poolRow, this::updatePool);
    return Page.section(
        Page.heading(
            POOLS,
            problem(model.poolsProblem(), "资源池未更新"),
            problem(model.poolCoverage(), "仅部分资源池")),
        Page.sheet(
            rows,
            Page.missing(
                "没有资源池",
                Bindings.isEmpty(model.pools()),
                model.loaded(),
                either(model.poolsProblem(), model.poolCoverage()))));
  }

  private HBox poolRow() {
    Label name = Controls.compactLabel("", "latin");
    name.setMinWidth(120);
    name.setPrefWidth(160);
    name.setMaxWidth(200);
    Meter meter = new Meter(10);
    HBox.setHgrow(meter, Priority.ALWAYS);
    Label figures = Controls.label("", "caption");
    figures.setMinWidth(96);
    figures.setAlignment(Pos.CENTER_RIGHT);
    Button details = Controls.iconButton(Icons.of(Glyph.INFO, 16), "资源池详情", () -> {});
    HBox row = Controls.row(16, name, meter, figures, details);
    row.getStyleClass().add("monitor-row");
    return row;
  }

  private void updatePool(HBox row, Pool pool) {
    Label name = (Label) row.getChildren().get(0);
    Meter meter = (Meter) row.getChildren().get(1);
    Label figures = (Label) row.getChildren().get(2);
    name.setText(pool.name());
    meter.set(
        pool.slots(),
        List.of(
            new Meter.Part(pool.running(), "running"),
            new Meter.Part(pool.queued(), "waiting"),
            new Meter.Part(pool.deferredInSlots(), "deferred")));
    // The meter shows what holds a slot, so its empty part is what the figure calls free. Tasks
    // still without one, and all counts, are in the details.
    figures.setText(
        pool.unlimited()
            ? "不限"
            : "空闲 "
                + Formats.compactCount(pool.open())
                + " / "
                + Formats.compactCount(pool.slots()));
    Button details = (Button) row.getChildren().get(3);
    details.setAccessibleText("资源池详情 " + pool.name());
    details.setOnAction(
        event ->
            dialogs.details(
                "资源池详情",
                "%s%n容量  %s%n运行  %d%n排队  %d%n待调度  %d%n已延后  %d%n空闲  %s"
                    .formatted(
                        pool.name(),
                        pool.unlimited() ? "不限" : pool.slots(),
                        pool.running(),
                        pool.queued(),
                        pool.scheduled(),
                        pool.deferred(),
                        pool.unlimited() ? "不限" : pool.open())));
    row.getStyleClass().remove("exhausted");
    if (pool.exhausted()) {
      row.getStyleClass().add("exhausted");
    }
    row.setAccessibleText(
        pool.name() + " 运行 " + pool.running() + "，排队 " + pool.waiting() + "，" + figures.getText());
  }

  // ---------- import errors ----------

  private Node importErrors() {
    VBox rows = new VBox();
    Rows<ImportError, HBox> bound =
        Rows.bind(rows, model.importErrors(), this::errorRow, this::updateError);
    model.applied().addListener((property, before, now) -> bound.refresh());
    Label count = Controls.label("", "count-badge");
    count.textProperty().bind(Bindings.size(model.importErrors()).asString());
    count.visibleProperty().bind(Bindings.isNotEmpty(model.importErrors()));
    count.managedProperty().bind(count.visibleProperty());
    HBox clean = clean("全部可解析");
    var fine =
        Bindings.isEmpty(model.importErrors())
            .and(model.loaded())
            .and(model.importCoverage().isEmpty())
            .and(model.importProblem().isEmpty());
    clean.visibleProperty().bind(fine);
    return Page.section(
        Page.heading(
            IMPORT_ERRORS,
            count,
            problem(model.importProblem(), "导入错误未更新"),
            problem(model.importCoverage(), "仅部分文件")),
        Page.sheet(
            rows,
            clean,
            Page.missing(
                "",
                Bindings.isEmpty(model.importErrors()).and(fine.not()),
                model.loaded(),
                either(model.importProblem(), model.importCoverage()))));
  }

  private HBox errorRow() {
    Label file = Controls.label("", "latin");
    file.setMinWidth(0);
    file.setMaxWidth(Double.MAX_VALUE);
    file.setTooltip(Controls.tip(""));
    HBox.setHgrow(file, Priority.ALWAYS);
    Label time = Controls.label("", "caption");
    Button details = Controls.button("查看错误", () -> {}, "quiet");
    HBox row = Controls.row(12, mark(Glyph.CROSS, "failed"), file, time, details);
    row.getStyleClass().add("monitor-row");
    return row;
  }

  private void updateError(HBox row, ImportError error) {
    Label file = (Label) row.getChildren().get(1);
    Label time = (Label) row.getChildren().get(2);
    Button details = (Button) row.getChildren().get(3);
    file.setText(error.shortName());
    file.getTooltip().setText(error.filename());
    time.setText(error.timestamp().map(at -> Formats.ago(at, clock.instant())).orElse(""));
    details.setOnAction(event -> dialogs.details(error.filename(), error.stackTrace()));
    row.setAccessibleText("导入错误 " + error.filename());
  }

  // ---------- shared ----------

  private Button problem(javafx.beans.value.ObservableStringValue problem, String text) {
    return Controls.details(text, "监控", problem, dialogs::details, "notice");
  }

  /** The first of two reasons that is there. */
  private static javafx.beans.binding.StringBinding either(
      javafx.beans.value.ObservableStringValue first,
      javafx.beans.value.ObservableStringValue second) {
    return Bindings.createStringBinding(
        () -> first.get().isEmpty() ? second.get() : first.get(), first, second);
  }

  /** The row that stands where nothing is wrong. */
  private static HBox clean(String text) {
    HBox row = Page.collapsing(Controls.row(12, mark(Glyph.CHECK, "success"), new Label(text)));
    row.getStyleClass().add("monitor-row");
    return row;
  }

  private static StackPane mark(Glyph glyph, String tone) {
    StackPane mark = new StackPane(Icons.of(glyph, 14));
    mark.getStyleClass().addAll("status-mark", tone);
    return mark;
  }

  @Override
  public Node node() {
    return root;
  }

  @Override
  public void shown() {
    model.shown();
  }

  @Override
  public void hidden() {
    model.hidden();
  }

  @Override
  public void refresh() {
    model.refresh();
  }
}
