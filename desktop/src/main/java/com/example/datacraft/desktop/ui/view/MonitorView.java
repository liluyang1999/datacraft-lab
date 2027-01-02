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

  /** The glyph inside a round mark. */
  private static final double MARK_GLYPH = 12;

  /** The name before a chart, the same for latencies and pools so that their charts line up. */
  private static final double CHART_NAME = 160;

  /** Room for a pipeline and its task, or a file name; what is known about it follows closely. */
  private static final double LONG_NAME = 420;

  /** The widest state word as a chip. */
  private static final double STATE_WIDTH = 88;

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
    Rows.bind(rows, model.alerts(), AlertRow::new, AlertRow::show);
    Label checked = Controls.label("", "caption", "latin");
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

  /** What is wrong, its first line, and where to go about it. */
  private final class AlertRow extends HBox {
    private final StackPane mark = new StackPane();
    private final Label title = Controls.compactLabel("");
    private final Label summary = Controls.compactLabel("", "caption");
    private final Button details = Controls.flush(Controls.button("详情", () -> {}, "quiet"));
    private final Button action = Controls.flush(Controls.button("", () -> {}, "quiet"));

    AlertRow() {
      super(Page.ROW_GAP);
      getStyleClass().addAll("monitor-row", "alert-row");
      mark.getStyleClass().add("alert-mark");
      VBox text = new VBox(title, summary);
      text.setMinWidth(0);
      HBox.setHgrow(text, Priority.ALWAYS);
      getChildren()
          .addAll(Page.lead(mark), text, Page.collapsing(details), Page.collapsing(action));
    }

    void show(Alert alert) {
      boolean failed = alert.level() == Level.FAILED;
      Controls.styled(this, "failed", failed);
      Controls.styled(this, "warning", !failed);
      mark.getChildren().setAll(Icons.of(failed ? Glyph.CROSS : Glyph.WARNING, MARK_GLYPH));
      title.setText(alert.title());
      String firstLine = alert.detail().lines().findFirst().orElse("");
      summary.setText(Formats.preview(firstLine, 96));
      setAccessibleText(alert.title());
      details.setOnAction(event -> dialogs.details(alert.title(), alert.detail()));
      details.setVisible(!alert.detail().isBlank());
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
    }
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
    uptime.visibleProperty().bind(model.engine().isNotNull());
    uptime.managedProperty().bind(uptime.visibleProperty());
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
                ConnectionMonitor.ENGINE,
                version,
                problem,
                Controls.grow(),
                uptime,
                Controls.flush(details)),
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
      super(Page.ROW_GAP);
      this.name = name;
      setAlignment(Pos.CENTER_LEFT);
      managedProperty().bind(visibleProperty());
      getStyleClass().add("component-row");
      getChildren().addAll(Page.lead(ring), Controls.label(name, ""), Controls.grow(), beat);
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
    title.setMinWidth(CHART_NAME);
    title.setPrefWidth(CHART_NAME);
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
    HBox row = Page.row(Page.lead(Icons.of(glyph, 18)), title, line, figures, share);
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
    Rows<ActiveTask, TaskRow> bound = Rows.bind(rows, model.tasks(), TaskRow::new, TaskRow::show);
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

  /** A task that runs or waits now: its state, whose it is, how long already. */
  private final class TaskRow extends HBox {
    private final StatusRing ring = StatusRing.dot();
    private final Label dag = Controls.compactLabel("", "latin");
    private final Label task = Controls.compactLabel("", "latin", "secondary");
    private final Label state = Controls.label("", "chip");
    private final Label time = Controls.label("", "secondary", "latin");
    private ActiveTask shown;

    TaskRow() {
      super(Page.ROW_GAP);
      getStyleClass().addAll("monitor-row", "clickable");
      HBox names = Controls.row(6, dag, Controls.label("›", "secondary"), task);
      names.setMinWidth(0);
      names.setPrefWidth(LONG_NAME);
      names.setMaxWidth(LONG_NAME);
      StackPane stateBox = new StackPane(state);
      stateBox.setAlignment(Pos.CENTER_LEFT);
      stateBox.setMinWidth(STATE_WIDTH);
      time.setMinWidth(72);
      getChildren().addAll(Page.lead(ring), names, stateBox, time);
      Controls.activatable(
          this,
          () -> {
            if (shown != null) {
              openPipeline.accept(shown.dagId());
            }
          });
    }

    void show(ActiveTask current) {
      shown = current;
      String label = Labels.state(current.state());
      ring.set(Tones.of(current.tone()), label);
      dag.setText(current.dagId());
      String attempt = Labels.attempt(current.mapIndex(), current.tryNumber());
      String taskName = current.taskId() + (attempt.isEmpty() ? "" : " · " + attempt);
      task.setText(taskName);
      state.setText(label);
      Instant now = clock.instant();
      time.setText(
          current
              .startDate()
              .map(at -> Formats.duration(elapsed(at, now)))
              .orElseGet(() -> current.queuedAt().map(at -> Formats.ago(at, now)).orElse("")));
      setAccessibleText(current.dagId() + " " + taskName + " " + label);
    }
  }

  private static Duration elapsed(Instant from, Instant to) {
    Duration elapsed = Duration.between(from, to);
    return elapsed.isNegative() ? Duration.ZERO : elapsed;
  }

  // ---------- pools ----------

  private Node pools() {
    VBox rows = new VBox();
    Rows.bind(rows, model.pools(), PoolRow::new, PoolRow::show);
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

  /** A pool: whether it still has room, its slots as a meter, and how many are free. */
  private final class PoolRow extends HBox {
    private final StatusRing ring = StatusRing.dot();
    private final Label name = Controls.compactLabel("", "latin");
    private final Meter meter = new Meter(10);
    private final Label figures = Controls.label("", "caption");
    private final Button details =
        Controls.flush(Controls.iconButton(Icons.of(Glyph.INFO, 16), "资源池详情", () -> {}));

    PoolRow() {
      super(Page.ROW_GAP);
      getStyleClass().add("monitor-row");
      name.setMinWidth(80);
      name.setPrefWidth(CHART_NAME);
      name.setMaxWidth(CHART_NAME);
      HBox.setHgrow(meter, Priority.ALWAYS);
      // As wide as the two figures of a latency line, so that the charts of both end together.
      figures.setMinWidth(110);
      figures.setAlignment(Pos.CENTER_RIGHT);
      getChildren().addAll(Page.lead(ring), name, meter, figures, details);
    }

    void show(Pool pool) {
      boolean full = pool.exhausted();
      boolean taken = !pool.unlimited() && pool.open() <= 0;
      ring.set(full ? "warning" : "success", full ? "已满，有任务在等" : taken ? "已满" : "有空闲");
      Controls.styled(this, "exhausted", full);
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
      details.setAccessibleText("资源池详情 " + pool.name());
      details.setOnAction(event -> dialogs.details("资源池详情", poolDetails(pool)));
      setAccessibleText(
          pool.name()
              + " 运行 "
              + pool.running()
              + "，排队 "
              + pool.waiting()
              + "，"
              + figures.getText());
    }
  }

  private static String poolDetails(Pool pool) {
    return """
        %s
        容量  %s
        运行  %d
        排队  %d
        待调度  %d
        已延后  %d
        空闲  %s"""
        .formatted(
            pool.name(),
            pool.unlimited() ? "不限" : pool.slots(),
            pool.running(),
            pool.queued(),
            pool.scheduled(),
            pool.deferred(),
            pool.unlimited() ? "不限" : pool.open());
  }

  // ---------- import errors ----------

  private Node importErrors() {
    VBox rows = new VBox();
    Rows<ImportError, ErrorRow> bound =
        Rows.bind(rows, model.importErrors(), ErrorRow::new, ErrorRow::show);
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

  /** A DAG file that Airflow cannot read: its name, since when, and the error behind a button. */
  private final class ErrorRow extends HBox {
    private final Label file = Controls.label("", "latin");
    private final Label time = Controls.label("", "secondary");
    private final Button details = Controls.flush(Controls.button("查看错误", () -> {}, "quiet"));

    ErrorRow() {
      super(Page.ROW_GAP);
      getStyleClass().add("monitor-row");
      file.setMinWidth(0);
      file.setPrefWidth(LONG_NAME);
      file.setMaxWidth(LONG_NAME);
      file.setTooltip(Controls.tip(""));
      getChildren()
          .addAll(Page.lead(mark(Glyph.CROSS, "failed")), file, time, Controls.grow(), details);
    }

    void show(ImportError error) {
      file.setText(error.shortName());
      file.getTooltip().setText(error.filename());
      time.setText(error.timestamp().map(at -> Formats.ago(at, clock.instant())).orElse(""));
      details.setOnAction(event -> dialogs.details(error.filename(), error.stackTrace()));
      setAccessibleText("导入错误 " + error.filename());
    }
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
    HBox row = Page.collapsing(Page.row(Page.lead(mark(Glyph.CHECK, "success")), new Label(text)));
    row.getStyleClass().add("monitor-row");
    return row;
  }

  private static StackPane mark(Glyph glyph, String tone) {
    StackPane mark = new StackPane(Icons.of(glyph, MARK_GLYPH));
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
