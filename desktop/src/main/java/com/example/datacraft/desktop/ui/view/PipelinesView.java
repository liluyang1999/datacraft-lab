package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.api.AirflowModels.DagRun;
import com.example.datacraft.desktop.api.AirflowModels.TaskInstance;
import com.example.datacraft.desktop.service.JobCatalog;
import com.example.datacraft.desktop.service.PipelineService;
import com.example.datacraft.desktop.service.TriggerService;
import com.example.datacraft.desktop.ui.component.Beside;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.EmptyState;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.Icons.Glyph;
import com.example.datacraft.desktop.ui.component.LogPager;
import com.example.datacraft.desktop.ui.component.Page;
import com.example.datacraft.desktop.ui.component.ParamEditor;
import com.example.datacraft.desktop.ui.component.Rows;
import com.example.datacraft.desktop.ui.component.RunBars;
import com.example.datacraft.desktop.ui.component.StatusRing;
import com.example.datacraft.desktop.ui.component.TaskGraph;
import com.example.datacraft.desktop.ui.component.TaskGraph.Coverage;
import com.example.datacraft.desktop.ui.component.Tones;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.ui.shell.Drawer;
import com.example.datacraft.desktop.ui.shell.Toasts;
import com.example.datacraft.desktop.util.Formats;
import com.example.datacraft.desktop.viewmodel.DagRow;
import com.example.datacraft.desktop.viewmodel.Labels;
import com.example.datacraft.desktop.viewmodel.ParamForm;
import com.example.datacraft.desktop.viewmodel.ParamRow;
import com.example.datacraft.desktop.viewmodel.PipelinesModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.value.ObservableStringValue;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * 流水线: one lane per DAG (its runs as bars, a switch for its schedule, a play button); for the
 * selected DAG its runs as bars to pick from, and the picked run drawn as the DAG it is, task by
 * task. Triggering and logs open in the side panel.
 */
public final class PipelinesView implements View {

  /** What must be on screen for the user to see which pipeline is selected and how it ran. */
  private static final double DETAIL_HEAD = 160;

  /** Four rows of tasks and the edge of a fifth, which says that a deeper graph scrolls. */
  private static final double GRAPH_HEIGHT = 384;

  /** The strip the graph's own scroll bar lies in. */
  private static final double GRAPH_BAR = 12;

  private final PipelinesModel model;
  private final Clock clock;
  private final Drawer drawer;
  private final Toasts toasts;
  private final ObjectMapper json;
  private final Dialogs dialogs;
  private final StackPane root = new StackPane();
  private final TaskGraph graph;
  private Node logBody;

  /** The pipeline to bring into view once the list is read. */
  private String awaited;

  private final VBox lanes = new VBox();
  private final VBox detail = new VBox(Page.GAP);
  private final ScrollPane scroll;

  public PipelinesView(
      PipelinesModel model,
      Clock clock,
      Drawer drawer,
      Toasts toasts,
      ObjectMapper json,
      Runnable openSettings,
      Dialogs dialogs) {
    this.model = model;
    this.clock = clock;
    this.drawer = drawer;
    this.toasts = toasts;
    this.json = json;
    this.dialogs = dialogs;

    Rows.bind(lanes, model.dags(), this::lane, this::updateLane);
    model
        .selectedDag()
        .addListener(
            (property, before, now) -> {
              markSelectedLane();
              if (now == null) {
                drawer.close();
              }
            });
    model
        .loaded()
        .addListener(
            (property, before, now) -> {
              if (now) {
                revealAwaited();
              }
            });
    Label title = Controls.compactLabel("", "subject", "latin");
    title
        .textProperty()
        .bind(
            Bindings.createStringBinding(
                () -> displayName(model.selectedDag().get()), model.selectedDag(), model.dags()));
    Button trigger = Controls.button("触发运行", this::openTrigger, "primary");
    trigger.setGraphic(Icons.of(Glyph.PLAY));
    trigger.disableProperty().bind(model.selectedDag().isNull());
    trigger.setMinWidth(Region.USE_PREF_SIZE);
    RunBars runBars =
        new RunBars(PipelinesModel.RUNS, 12, 4, 48)
            .onPick(segment -> model.selectRun(segment.key()));
    Runnable showRuns =
        () -> {
          runBars.set(Segments.ofDagRuns(model.runs(), clock.instant()));
          runBars.select(model.selectedRun().get());
        };
    model.runs().addListener((ListChangeListener<DagRun>) change -> showRuns.run());
    model.selectedRun().addListener((property, before, now) -> showRuns.run());
    javafx.scene.layout.FlowPane runFacts = new javafx.scene.layout.FlowPane(8, 8);
    Button time =
        Controls.button(
            "",
            () ->
                model
                    .selected()
                    .ifPresent(
                        run ->
                            dialogs.details(
                                "运行时间详情", RunTimes.details(run, ZoneId.systemDefault()))),
            "chip");
    time.setGraphic(Icons.of(Glyph.CLOCK, 16));
    time.setAccessibleText("运行时间详情");
    time.setTooltip(new Tooltip("核对本地时间与 UTC"));
    runFacts.setAlignment(Pos.CENTER_LEFT);
    Runnable showFacts =
        () -> {
          Optional<DagRun> selected = model.selected();
          if (selected.equals(runFacts.getUserData())) {
            return;
          }
          runFacts.setUserData(selected);
          runFacts.getChildren().setAll(facts(selected, time));
        };
    model.runs().addListener((ListChangeListener<DagRun>) change -> showFacts.run());
    model.selectedRun().addListener((property, before, now) -> showFacts.run());
    model.lastSeen().addListener((property, before, now) -> showFacts.run());
    Beside picked = Page.collapsing(new Beside(runBars, runFacts));
    picked.visibleProperty().bind(Bindings.isNotEmpty(model.runs()));
    HBox header =
        Page.heading(title, notice("运行读取失败", model.detailProblem()), Controls.grow(), trigger);
    header.getStyleClass().add("main-action");
    VBox runs =
        Page.section(
            header,
            Page.roomySheet(
                0,
                picked,
                Page.missing(
                    "还没有运行",
                    Bindings.isEmpty(model.runs()),
                    model.runsLoaded(),
                    model.detailProblem())));

    graph = new TaskGraph(this::openLog);
    Label scope = Controls.compactLabel("", "task-scope");
    scope.setMaxWidth(Region.USE_PREF_SIZE);
    Runnable showGraph = () -> showGraph(scope);
    // Equal-valued new pages still carry fresh instance identities for log actions.
    model.taskPage().addListener(ignored -> showGraph.run());
    model.taskProblem().addListener((property, before, now) -> showGraph.run());
    model.selectedRun().addListener((property, before, now) -> showGraph.run());
    showGraph.run();
    model
        .structure()
        .addListener(
            (ListChangeListener<com.example.datacraft.desktop.api.AirflowModels.Task>)
                change -> showGraph.run());
    ScrollPane graphScroll = new ScrollPane(graph);
    graphScroll.getStyleClass().add("graph-scroll");
    graphScroll.setFitToHeight(false);
    // Set as a whole: a preferred viewport height always keeps room for the scroll bar as well.
    graphScroll.setMinHeight(Region.USE_PREF_SIZE);
    graphScroll
        .prefHeightProperty()
        .bind(
            Bindings.min(
                GRAPH_HEIGHT,
                graph
                    .prefHeightProperty()
                    .add(
                        Bindings.when(
                                graph.prefWidthProperty().greaterThan(graphScroll.widthProperty()))
                            .then(GRAPH_BAR)
                            .otherwise(0))));
    VBox graphSheet = Page.sheet(graphScroll);
    graphSheet.getStyleClass().add("graph-sheet");
    VBox tasks =
        Page.section(
            Page.heading(
                "任务",
                Controls.info("只统计当前账号可见的实例，优先显示失败或进行中的。点按卡片查看日志。"),
                notice("任务读取失败", model.taskProblem()),
                Controls.grow(),
                scope),
            graphSheet);

    detail.getChildren().addAll(runs, tasks);
    detail.visibleProperty().bind(model.selectedDag().isNotNull());

    Button dagProblem = notice("流水线读取失败", model.dagProblem());
    Button coverage =
        Controls.details("仅部分流水线", "流水线范围", model.dagCoverage(), dialogs::details, "notice");
    HBox notices = Page.collapsing(Controls.row(8, dagProblem, coverage));
    notices.visibleProperty().bind(dagProblem.visibleProperty().or(coverage.visibleProperty()));
    VBox all =
        new VBox(
            8,
            notices,
            Page.sheet(
                lanes,
                Page.missing(
                    "还没有流水线", Bindings.isEmpty(model.dags()), model.loaded(), model.dagProblem())));
    scroll = Page.scrolling(all, detail);

    EmptyState empty = new EmptyState().set(Glyph.LINK, "先连接你的 Airflow", "添加连接", openSettings);
    empty.visibleProperty().bind(model.connected().not());
    scroll.visibleProperty().bind(model.connected());
    root.getChildren().addAll(scroll, empty);
  }

  /** The outcome of a trigger whose panel is gone: nothing else on the page would say it. */
  private void report(String dagId, TriggerService.Result result, Throwable failure) {
    String name = displayName(dagId);
    if (failure != null) {
      toasts.failure(name + "：操作未完成。重新打开触发面板核对。");
      return;
    }
    switch (result) {
      case TriggerService.Confirmed ignored -> toasts.success("已确认触发 " + name);
      case TriggerService.Pending pending -> toasts.warning(name + "：触发待确认。" + pending.reason());
      case TriggerService.Rejected rejection -> toasts.failure(name + "：未触发。" + rejection.reason());
    }
  }

  /** The name a DAG goes by in the lanes; its id when it is not listed. */
  private String displayName(String dagId) {
    return model.dags().stream()
        .filter(row -> row.dagId().equals(dagId))
        .map(row -> row.dag().displayName())
        .findFirst()
        .orElse(dagId == null ? "" : dagId);
  }

  /** A lane far down a long list changes the detail below the fold: bring its top into view. */
  private void reveal() {
    Platform.runLater(
        () -> {
          Controls.settleLayout(scroll);
          double extent =
              scroll.getContent().getLayoutBounds().getHeight()
                  - scroll.getViewportBounds().getHeight();
          double top =
              scroll
                  .getContent()
                  .sceneToLocal(detail.localToScene(detail.getLayoutBounds()))
                  .getMinY();
          double shown = scroll.getVvalue() * extent;
          boolean visible =
              top >= shown && top + DETAIL_HEAD <= shown + scroll.getViewportBounds().getHeight();
          if (extent > 0 && !visible) {
            scroll.setVvalue(Math.clamp((top - 12) / extent, 0, 1));
          }
        });
  }

  private void showGraph(Label scope) {
    var page = model.taskPage().get();
    boolean failed = !model.taskProblem().get().isBlank();
    Coverage coverage;
    String summary;
    // A changed attempt or failed poll retires the log, never a newer trigger form.
    if (!model.hasLogTarget() && drawer.isShowing(logBody)) {
      drawer.close();
    }
    if (page == null) {
      if (model.selectedRun().get() == null) {
        coverage = Coverage.NO_RUN;
        summary = "仅显示结构";
      } else {
        coverage = failed ? Coverage.UNAVAILABLE : Coverage.LOADING;
        summary = failed ? "暂无数据" : "正在读取实例";
      }
    } else {
      coverage = failed ? Coverage.STALE : page.complete() ? Coverage.CURRENT : Coverage.PARTIAL;
      String count = Integer.toString(page.rows().size());
      if (!page.complete()) {
        count +=
            page.totalEntries().isPresent() ? " / " + page.totalEntries().getAsLong() : " · 总数未知";
      }
      summary = (failed ? "上次读取" : page.complete() ? "可见实例" : "仅部分实例") + "  " + count;
    }
    // Complete and one card each: the cards say it all.
    scope.setVisible(
        coverage != Coverage.CURRENT || page.rows().size() != model.structure().size());
    scope.setText(summary);
    scope.setAccessibleText(summary);
    scope.pseudoClassStateChanged(
        javafx.css.PseudoClass.getPseudoClass("incomplete"),
        failed || coverage == Coverage.PARTIAL);
    graph.set(model.structure(), model.tasks(), coverage);
  }

  private Button notice(String title, ObservableStringValue detail) {
    return Controls.details(title, title, detail, dialogs::details, "notice", "failed");
  }

  /** The picked run in a few chips: how it started, when, how long, how it stands. */
  private Node[] facts(Optional<DagRun> picked, Button start) {
    if (picked.isEmpty()) {
      return new Node[0];
    }
    DagRun run = picked.get();
    StatusRing ring = StatusRing.dot();
    ring.set(Tones.of(run.tone()), Labels.state(run.state()));
    Label state = Controls.label(Labels.state(run.state()), "chip");
    state.setGraphic(ring);
    Label type =
        Controls.chip(
            "manual".equals(run.runType()) ? Glyph.MANUAL : Glyph.CLOCK,
            Labels.runType(run.runType()));
    start.setText(RunTimes.compact(run, clock.instant()));
    start.setAccessibleHelp(start.getText() + "，核对本地时间与 UTC");
    Label took =
        Controls.chip(
            Glyph.TIMER,
            run.duration()
                .map(Formats::duration)
                .orElse(run.tone().active() ? Labels.state(run.state()) : "耗时未知"));
    Tooltip.install(state, Controls.tip(run.runId()));
    return run.duration().isEmpty() && run.tone().active()
        ? new Node[] {state, type, start}
        : new Node[] {state, type, start, took};
  }

  // ---------- lanes ----------

  private HBox lane() {
    StackPane schedule = new StackPane();
    Tooltip scheduleTip = new Tooltip();
    Tooltip.install(schedule, scheduleTip);
    schedule.setUserData(scheduleTip);
    Label name = Controls.compactLabel("", "name", "latin");
    name.setPrefWidth(220);
    name.setMaxWidth(220);
    RunBars bars = RunBars.compact(PipelinesModel.RIBBON);
    StatusRing last = StatusRing.dot();
    Label ago = Controls.label("", "secondary");
    ago.setMinWidth(88);
    Tooltip switchTip = new Tooltip();
    ToggleButton toggle = Controls.toggleSwitch("调度开关", on -> {});
    toggle.setTooltip(switchTip);
    Button play = Controls.iconButton(Icons.of(Glyph.PLAY), "触发运行", () -> {});
    HBox row = Controls.row(14, schedule, name, bars, last, ago, Controls.grow(), toggle, play);
    row.getStyleClass().add("lane");
    toggle.addEventHandler(MouseEvent.MOUSE_CLICKED, MouseEvent::consume);
    play.addEventHandler(MouseEvent.MOUSE_CLICKED, MouseEvent::consume);
    toggle.setOnAction(
        event -> {
          if (row.getUserData() instanceof DagRow dag) {
            boolean on = toggle.isSelected();
            model
                .setPaused(dag.dagId(), !on)
                .whenComplete(
                    (ignored, failure) ->
                        javafx.application.Platform.runLater(
                            () -> {
                              if (failure == null) {
                                toasts.success(
                                    (on ? "已恢复调度 " : "已暂停调度 ") + dag.dag().displayName());
                              } else {
                                toasts.failure(PipelineService.describe(failure));
                              }
                            }));
          }
        });
    play.setOnAction(
        event -> {
          if (row.getUserData() instanceof DagRow dag) {
            trigger(dag.dagId());
          }
        });
    Controls.activatable(
        row,
        () -> {
          if (row.getUserData() instanceof DagRow dag) {
            select(dag.dagId());
          }
        });
    return row;
  }

  private void updateLane(HBox row, DagRow dag) {
    var children = row.getChildren();
    StackPane schedule = (StackPane) children.get(0);
    boolean manual = dag.dag().schedule() == null || dag.dag().schedule().isBlank();
    schedule.getChildren().setAll(Icons.of(manual ? Glyph.MANUAL : Glyph.CLOCK, 18));
    ((Tooltip) schedule.getUserData()).setText(Labels.schedule(dag.dag().schedule()));
    ((Label) children.get(1)).setText(dag.dag().displayName());
    ((RunBars) children.get(2)).set(Segments.ofDagRuns(dag.runs(), clock.instant()));
    StatusRing last = (StatusRing) children.get(3);
    Label ago = (Label) children.get(4);
    LastRun.show(dag, last, ago, clock.instant());
    row.setAccessibleText(LastRun.describe(dag, last, ago));
    ToggleButton toggle = (ToggleButton) children.get(6);
    toggle.setSelected(!dag.dag().paused());
    toggle.getTooltip().setText(dag.dag().paused() ? "调度已暂停：点按恢复" : "调度中：点按暂停");
    row.getStyleClass().remove("paused");
    if (dag.dag().paused()) {
      row.getStyleClass().add("paused");
    }
    markSelectedLane();
  }

  private void markSelectedLane() {
    String selected = model.selectedDag().get();
    for (Node lane : lanes.getChildren()) {
      boolean on = lane.getUserData() instanceof DagRow dag && dag.dagId().equals(selected);
      lane.getStyleClass().remove("selected");
      if (on) {
        lane.getStyleClass().add("selected");
      }
    }
  }

  // ---------- trigger ----------

  /** Selects a DAG and opens its trigger panel, e.g. from the play button of the overview. */
  public void trigger(String dagId) {
    select(dagId);
    openTrigger();
  }

  private void openTrigger() {
    drawer.release();
    String dagId = model.selectedDag().get();
    if (dagId == null) {
      return;
    }
    Optional<JobCatalog.Entry> known = model.catalogEntry(dagId);
    ObservableList<ParamRow> rows = FXCollections.observableArrayList();
    known.ifPresent(entry -> entry.params().forEach(param -> rows.add(ParamRow.known(param))));
    ParamEditor form = new ParamEditor(rows, () -> rows.add(ParamRow.custom()), rows::remove);
    TextArea jsonText = new TextArea("{\n}");
    jsonText.getStyleClass().add("mono");
    jsonText.setPrefRowCount(12);
    ToggleButton asJson = new ToggleButton("JSON");
    asJson.setGraphic(Icons.of(Glyph.LOG, 16));
    asJson.setTooltip(new Tooltip("用 JSON 编辑运行配置"));
    TextField note = new TextField();
    note.setPromptText("可不填");
    VBox jsonField = new VBox(6, Controls.labelFor("运行配置（JSON）", jsonText, "secondary"), jsonText);
    VBox noteField = new VBox(6, Controls.labelFor("备注", note, "secondary"), note);
    StringProperty errorText = new SimpleStringProperty("");
    Button error = Controls.reason("运行未提交", errorText, dialogs::details, "notice", "failed");
    Button submit = Controls.button("触发运行", () -> {}, "primary");
    submit.setGraphic(Icons.of(Glyph.PLAY));
    StringProperty receiptText = new SimpleStringProperty("");
    Button receipt = Controls.details("触发待确认", "触发待确认", receiptText, dialogs::details, "notice");
    Label reasonLabel = Controls.label("", "secondary");
    reasonLabel.setWrapText(true);
    reasonLabel.visibleProperty().bind(receipt.visibleProperty());
    reasonLabel.managedProperty().bind(reasonLabel.visibleProperty());
    Button separate = Controls.button("另建运行", () -> {}, "quiet");
    separate.visibleProperty().bind(receipt.visibleProperty());
    separate.managedProperty().bind(separate.visibleProperty());
    VBox editor = new VBox(16);
    editor.visibleProperty().bind(receipt.visibleProperty().not());
    editor.managedProperty().bind(editor.visibleProperty());
    asJson.visibleProperty().bind(editor.visibleProperty());
    asJson.managedProperty().bind(asJson.visibleProperty());
    VBox body =
        new VBox(
            16,
            editor,
            receipt,
            reasonLabel,
            error,
            Controls.row(12, submit, Controls.grow(), separate, asJson));
    Label intro =
        Controls.label(
            known
                .map(JobCatalog.Entry::summary)
                .filter(text -> !text.isEmpty())
                .orElse("用 JSON 填写运行配置"),
            "secondary");
    intro.setWrapText(true);
    Runnable layout =
        () -> {
          editor.getChildren().setAll(intro, asJson.isSelected() ? jsonField : form, noteField);
        };
    asJson.setOnAction(
        event -> {
          if (asJson.isSelected()) {
            ParamForm.Values values = ParamForm.collect(rows);
            if (!values.valid()) {
              asJson.setSelected(false);
              errorText.set(values.error());
              return;
            }
            try {
              jsonText.setText(
                  json.writerWithDefaultPrettyPrinter()
                      .writeValueAsString(PipelinesModel.conf(values.values())));
            } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
              asJson.setSelected(false);
              errorText.set("配置无法转换为 JSON。检查参数后重试。");
              return;
            }
          } else {
            var parsed = model.parseConf(jsonText.getText());
            if (parsed.value().isEmpty()) {
              asJson.setSelected(true);
              errorText.set(parsed.error());
              return;
            }
            var converted = model.formRows(dagId, parsed.value().get());
            if (converted.value().isEmpty()) {
              asJson.setSelected(true);
              errorText.set(converted.error());
              return;
            }
            rows.setAll(converted.value().get());
          }
          errorText.set("");
          layout.run();
        });
    if (known.isEmpty()) {
      asJson.setSelected(true);
      asJson.setDisable(true);
    }
    layout.run();
    ScrollPane scroll = new ScrollPane(body);
    scroll.setFitToWidth(true);
    class Submission {
      String pending;

      void busy(boolean working) {
        editor.setDisable(working);
        asJson.setDisable(working || known.isEmpty());
        submit.setDisable(working);
        separate.setDisable(working);
        if (pending == null) {
          submit.setText(working ? "提交中…" : "触发运行");
          submit.setGraphic(Icons.of(Glyph.PLAY));
        } else {
          submit.setText(working ? "核对中…" : "核对运行");
          submit.setGraphic(Icons.of(Glyph.REFRESH));
        }
      }

      void show(String id, String reason) {
        pending = id;
        reasonLabel.setText(id == null ? "" : reason);
        receiptText.set(id == null ? "" : reason + "\n运行 ID " + id);
        busy(false);
      }

      void read() {
        busy(true);
        submit.setText("读取中…");
        model
            .pendingTrigger(dagId)
            .whenComplete(
                (id, failure) ->
                    Platform.runLater(
                        () -> {
                          if (!drawer.isShowing(scroll)) {
                            return;
                          }
                          if (failure == null) {
                            if (id.isPresent()) {
                              errorText.set("");
                            }
                            show(id.orElse(null), "先核对上次触发的结果。");
                          } else {
                            submit.setText("无法读取");
                            errorText.set("无法读取本机提交记录。重新打开后再试。");
                          }
                        }));
      }

      void observe(CompletableFuture<TriggerService.Result> request) {
        busy(true);
        errorText.set("");
        request.whenComplete(
            (result, failure) ->
                Platform.runLater(
                    () -> {
                      busy(false);
                      if (!drawer.isShowing(scroll)) {
                        report(dagId, result, failure);
                        return;
                      }
                      if (failure != null) {
                        errorText.set("操作未完成。核对本机提交记录。");
                        read();
                      } else {
                        switch (result) {
                          case TriggerService.Confirmed ignored -> {
                            drawer.close();
                            toasts.success("已确认触发 " + displayName(dagId));
                          }
                          case TriggerService.Pending check -> show(check.runId(), check.reason());
                          case TriggerService.Rejected rejection ->
                              errorText.set(rejection.reason());
                        }
                      }
                    }));
      }

      void startOver() {
        if (pending == null
            || !drawer.isShowing(scroll)
            || !dialogs.confirmWithCancelDefault("另建运行", "上次运行可能已经启动。停止核对后再提交，可能会重复执行。", "停止核对")
            || !drawer.isShowing(scroll)) {
          return;
        }
        busy(true);
        model
            .abandonTrigger(dagId, pending)
            .whenComplete(
                (removed, failure) ->
                    Platform.runLater(
                        () -> {
                          if (!drawer.isShowing(scroll)) {
                            return;
                          }
                          if (failure == null && removed) {
                            errorText.set("");
                            show(null, "");
                          } else {
                            read();
                          }
                        }));
      }
    }
    Submission submission = new Submission();
    separate.setOnAction(event -> submission.startOver());
    submit.setOnAction(
        event -> {
          if (!drawer.isShowing(scroll)) {
            return;
          }
          if (submission.pending != null) {
            submission.observe(model.confirmTrigger(dagId, submission.pending));
            return;
          }
          Map<String, Object> conf;
          if (asJson.isSelected()) {
            var parsed = model.parseConf(jsonText.getText());
            if (parsed.value().isEmpty()) {
              errorText.set(parsed.error());
              return;
            }
            conf = parsed.value().get();
          } else {
            ParamForm.Values values = ParamForm.collect(rows);
            if (!values.valid()) {
              errorText.set(values.error());
              return;
            }
            conf = PipelinesModel.conf(values.values());
          }
          submission.observe(model.trigger(dagId, conf, note.getText()));
        });
    drawer.open("触发 " + displayName(dagId), scroll, () -> {});
    if (model.connected().get()) {
      submission.read();
    }
  }

  // ---------- logs ----------

  private void openLog(TaskInstance task) {
    drawer.release();
    if (!model.openLog(task)) {
      return;
    }
    LogPager lines = new LogPager(model.logLines(), model.logDropped(), Controls::copy);
    Label status = Controls.label("正在读取", "caption");
    status.visibleProperty().bind(model.logLoading());
    Button more = Controls.button("继续读取", model::loadMoreLog, "");
    more.visibleProperty().bind(model.logNext().isNotEmpty());
    more.managedProperty().bind(more.visibleProperty());
    more.disableProperty().bind(model.logLoading());
    Button problem = notice("日志读取失败", model.logProblem());
    HBox reading = Controls.row(12, status, Controls.grow(), more);
    reading.visibleProperty().bind(model.logLoading().or(model.logNext().isNotEmpty()));
    reading.managedProperty().bind(reading.visibleProperty());
    VBox body = new VBox(12, problem, lines, reading);
    VBox.setVgrow(lines, Priority.ALWAYS);
    body.setAlignment(Pos.TOP_LEFT);
    String attempt = Labels.attempt(task.mapIndex(), task.tryNumber());
    logBody = body;
    drawer.open(
        task.taskId() + " 的日志" + (attempt.isEmpty() ? "" : " · " + attempt),
        body,
        () -> {
          logBody = null;
          lines.close();
          model.closeLog();
        });
  }

  @Override
  public Node node() {
    return root;
  }

  @Override
  public void shown() {
    model.shown();
    graph.resume();
  }

  @Override
  public void hidden() {
    graph.pause();
    model.hidden();
  }

  @Override
  public void refresh() {
    model.refresh();
  }

  /** Selects a DAG, e.g. when the overview opens this view for one. */
  public void select(String dagId) {
    model.selectDag(dagId);
    if (model.loaded().get()) {
      reveal();
    } else {
      awaited = dagId; // the lanes that push its detail down are still to come
    }
  }

  private void revealAwaited() {
    if (awaited != null && awaited.equals(model.selectedDag().get())) {
      reveal();
    }
    awaited = null;
  }
}
