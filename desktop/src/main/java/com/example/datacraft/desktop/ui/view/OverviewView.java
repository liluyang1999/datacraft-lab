package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.service.BackendStatus;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Donut;
import com.example.datacraft.desktop.ui.component.EmptyState;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.Icons.Glyph;
import com.example.datacraft.desktop.ui.component.Page;
import com.example.datacraft.desktop.ui.component.Rows;
import com.example.datacraft.desktop.ui.component.RunBars;
import com.example.datacraft.desktop.ui.component.StatusRing;
import com.example.datacraft.desktop.ui.component.TimeStrip;
import com.example.datacraft.desktop.ui.component.Tones;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.util.Formats;
import com.example.datacraft.desktop.viewmodel.DagRow;
import com.example.datacraft.desktop.viewmodel.Labels;
import com.example.datacraft.desktop.viewmodel.OverviewModel;
import com.example.datacraft.desktop.viewmodel.OverviewModel.Mix;
import com.example.datacraft.desktop.viewmodel.OverviewModel.RecentItem;
import com.example.datacraft.desktop.viewmodel.StatusModel;
import java.time.Clock;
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
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * 总览, read at a glance: a ring per backend and a donut of how the recent runs went; one lane per
 * pipeline with its duration bars and a play button; and the newest runs as dots on a time line.
 * Words are kept to names and figures; the rest is in tooltips.
 */
public final class OverviewView implements View {

  /** How many of the recent runs are also listed by name under the time strip. */
  static final int NAMED = 3;

  private final OverviewModel model;
  private final Clock clock;
  private final Dialogs dialogs;
  private final StackPane root = new StackPane();

  public OverviewView(
      OverviewModel model,
      StatusModel status,
      Clock clock,
      Consumer<String> openPipeline,
      Consumer<String> triggerPipeline,
      Consumer<String> openJob,
      Runnable openSettings,
      Dialogs dialogs) {
    this.model = model;
    this.clock = clock;
    this.dialogs = dialogs;

    // Three equal columns that share the width, so the facts line up with the lanes below.
    GridPane tiles = new GridPane(Page.GUTTER, Page.GUTTER);
    for (int column = 0; column < 3; column++) {
      ColumnConstraints share = new ColumnConstraints();
      share.setPercentWidth(100.0 / 3);
      share.setHgrow(Priority.ALWAYS);
      tiles.getColumnConstraints().add(share);
    }
    tiles.addRow(
        0,
        backendTile("引擎 API", Glyph.ENGINE, status.engine()),
        backendTile("Airflow", Glyph.AIRFLOW, status.airflow()),
        mixTile());

    var problemText =
        Bindings.createStringBinding(
            () -> {
              String text = model.problem().get();
              boolean stale = model.staleSince().get() != null && !model.dags().isEmpty();
              return text.isEmpty()
                  ? ""
                  : stale
                      ? "数据停在 "
                          + Formats.clock(model.staleSince().get(), ZoneId.systemDefault())
                          + "。"
                          + text
                      : text;
            },
            model.problem(),
            model.staleSince(),
            model.dags());
    Button problem = Controls.details("流水线未更新", "流水线状态", problemText, dialogs::details, "notice");

    VBox lanes = new VBox();
    var laneRows =
        Rows.bind(lanes, model.dags(), () -> lane(openPipeline, triggerPipeline), this::updateLane);
    Button coverage =
        Controls.details("仅部分流水线", "流水线范围", model.coverage(), dialogs::details, "notice");
    VBox pipelines =
        Page.section(
            Page.heading("流水线", problem, coverage),
            Page.sheet(
                lanes,
                Page.missing(
                    "还没有流水线", Bindings.isEmpty(model.dags()), model.loaded(), model.problem())));

    TimeStrip strip =
        new TimeStrip(Icons.of(Glyph.PIPELINES, 18), Icons.of(Glyph.JOBS, 18))
            .onPick(
                mark -> {
                  if (mark.lane() == 0) {
                    openPipeline.accept(mark.key());
                  } else {
                    openJob.accept(mark.key());
                  }
                });
    // The strip shows every recent run; by name, only the newest few.
    VBox recentRows = new VBox();
    javafx.collections.ObservableList<RecentItem> newest =
        javafx.collections.FXCollections.observableArrayList();
    var rows =
        Rows.bind(
            recentRows, newest, () -> recentRow(openPipeline, openJob), this::updateRecentRow);
    Runnable showStrip =
        () -> {
          strip.set(marks(), clock.instant(), oldest());
          newest.setAll(model.recent().subList(0, Math.min(NAMED, model.recent().size())));
        };
    model
        .recent()
        .addListener((javafx.collections.ListChangeListener<RecentItem>) c -> showStrip.run());
    model
        .applied()
        .addListener(
            (property, before, now) -> {
              laneRows.refresh();
              rows.refresh();
              showStrip.run();
            });
    StackPane stripBox = Page.collapsing(new StackPane(strip));
    stripBox.getStyleClass().add("strip-box");
    stripBox.visibleProperty().bind(Bindings.isNotEmpty(model.recent()));
    Button recentProblem =
        Controls.details("运行记录未更新", "本机运行记录", model.recentProblem(), dialogs::details, "notice");
    VBox recent =
        Page.section(
            Page.heading("最近运行", recentProblem),
            Page.sheet(
                stripBox,
                recentRows,
                Page.missing(
                    "还没有运行",
                    Bindings.isEmpty(model.recent()),
                    model.loaded(),
                    model.recentProblem())));

    ScrollPane scroll = Page.scrolling(tiles, pipelines, recent);

    EmptyState empty = new EmptyState().set(Glyph.LINK, "先连接你的引擎与 Airflow", "添加连接", openSettings);
    root.getChildren().addAll(scroll, empty);
    ObservableValue<Boolean> connected = model.connected();
    empty.visibleProperty().bind(model.connected().not());
    scroll.visibleProperty().bind(connected);
  }

  private Node backendTile(String name, Glyph glyph, ObservableValue<BackendStatus> value) {
    StatusRing ring = new StatusRing(56, 4, Icons.of(glyph, 24));
    Label title = Controls.label(name, "tile-title");
    Label latency = Controls.label("", "figure");
    Label state = Controls.compactLabel("", "caption");
    var detail = Bindings.createStringBinding(() -> value.getValue().summary(), value);
    // A quiet glyph at the end: the tile stays a figure, the words are one click away.
    Button details =
        Controls.details("连接详情", name, detail, dialogs::details, "quiet", "icon-button");
    details.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
    details.setAccessibleText("连接详情");
    HBox tile = tile(ring, new VBox(title, latency, state));
    tile.getChildren().add(details);
    Runnable show =
        () -> {
          BackendStatus status = value.getValue();
          boolean up = status.state() == BackendStatus.State.UP;
          ring.set(Tones.of(status), name + " " + Labels.status(status));
          latency.setText(up ? status.latency().map(Formats::latency).orElse("—") : "—");
          state.setText(up ? Formats.preview(status.summary(), 32) : Labels.status(status));
        };
    value.addListener((property, before, now) -> show.run());
    show.run();
    return tile;
  }

  private Node mixTile() {
    String[] tones = {"success", "failed", "running", "waiting"};
    String[] words = {"成功", "失败", "运行中", "等待"};
    Donut donut = new Donut(56, 4, List.of(tones), Icons.of(Glyph.ACTIVITY, 24));
    Label title = Controls.label("近期成功率", "tile-title");
    Label share = Controls.label("—", "figure");
    FlowPane legend = new FlowPane(12, 0);
    Label[] counts = new Label[4];
    for (int index = 0; index < 4; index++) {
      StatusRing dot = StatusRing.dot();
      dot.set(tones[index], words[index]);
      counts[index] = Controls.label("0", "caption");
      HBox entry = Page.collapsing(Controls.row(4, dot, counts[index]));
      Tooltip.install(entry, new Tooltip(words[index]));
      legend.getChildren().add(entry);
    }
    Label none = Page.collapsing(Controls.label("还没有运行", "caption"));
    legend.getChildren().add(none);
    Runnable show =
        () -> {
          Mix mix = model.mix().get();
          List<Integer> values = List.of(mix.success(), mix.failed(), mix.running(), mix.waiting());
          donut.set(values);
          for (int index = 0; index < 4; index++) {
            counts[index].setText(String.valueOf(values.get(index)));
            // A tone with no run says nothing: leave it out of the legend.
            counts[index].getParent().setVisible(values.get(index) > 0);
          }
          none.setVisible(values.stream().allMatch(count -> count == 0));
          double rate = mix.successShare();
          share.setText(rate < 0 ? "—" : Math.round(rate * 100) + "%");
        };
    model.mix().addListener((property, before, now) -> show.run());
    show.run();
    return tile(donut, new VBox(title, share, legend));
  }

  /** A sheet that answers one question: the drawing on the left, its words beside it. */
  private static HBox tile(Node drawing, VBox text) {
    text.setMinWidth(0);
    text.setAlignment(Pos.CENTER_LEFT);
    HBox.setHgrow(text, Priority.ALWAYS);
    HBox tile = Controls.row(16, drawing, text);
    tile.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
    tile.getStyleClass().addAll("sheet", "roomy", "tile");
    return tile;
  }

  private HBox lane(Consumer<String> openPipeline, Consumer<String> triggerPipeline) {
    StackPane schedule = new StackPane();
    Tooltip scheduleTip = new Tooltip();
    Tooltip.install(schedule, scheduleTip);
    schedule.setUserData(scheduleTip);
    Label name = Controls.compactLabel("", "name", "latin");
    name.setMinWidth(80);
    name.setPrefWidth(220);
    name.setMaxWidth(220);
    RunBars bars = RunBars.compact(OverviewModel.RIBBON);
    StatusRing last = StatusRing.dot();
    Label ago = Controls.label("", "secondary");
    ago.setMinWidth(88);
    Label paused = Controls.chip(Glyph.PAUSE, "已暂停");
    Button play = Controls.iconButton(Icons.of(Glyph.PLAY), "触发运行", () -> {});
    play.addEventHandler(MouseEvent.MOUSE_CLICKED, MouseEvent::consume);
    HBox row = Controls.row(14, schedule, name, bars, last, ago, Controls.grow(), paused, play);
    row.getStyleClass().add("lane");
    play.setOnAction(
        event -> {
          if (row.getUserData() instanceof DagRow dag) {
            triggerPipeline.accept(dag.dagId());
          }
        });
    Controls.activatable(
        row,
        () -> {
          if (row.getUserData() instanceof DagRow dag) {
            openPipeline.accept(dag.dagId());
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
    Node paused = children.get(6);
    paused.setVisible(dag.dag().paused());
    paused.setManaged(dag.dag().paused());
    row.getStyleClass().remove("paused");
    if (dag.dag().paused()) {
      row.getStyleClass().add("paused");
    }
  }

  private List<TimeStrip.Mark> marks() {
    return model.recent().stream()
        .filter(item -> item.startedAt().isPresent())
        .map(
            item ->
                new TimeStrip.Mark(
                    item.name(),
                    Tones.of(item.tone()),
                    item.startedAt().orElseThrow(),
                    item.name()
                        + "\n"
                        + item.state()
                        + "  "
                        + Formats.when(
                            item.startedAt().orElseThrow(), clock.instant(), ZoneId.systemDefault())
                        + item.duration().map(d -> "  " + Formats.duration(d)).orElse(""),
                    item.pipeline() ? 0 : 1))
        .toList();
  }

  private String oldest() {
    return model.recent().stream()
        .flatMap(item -> item.startedAt().stream())
        .min(java.time.Instant::compareTo)
        .map(at -> Formats.when(at, clock.instant(), ZoneId.systemDefault()))
        .orElse("");
  }

  private HBox recentRow(Consumer<String> openPipeline, Consumer<String> openJob) {
    StackPane kind = new StackPane();
    StatusRing state = StatusRing.dot();
    Label name = Controls.compactLabel("", "name", "latin");
    HBox.setHgrow(name, Priority.ALWAYS);
    Label duration = Controls.compactLabel("", "secondary", "latin");
    duration.setMinWidth(96);
    duration.setAlignment(Pos.CENTER_RIGHT);
    Label time = Controls.label("", "secondary");
    time.setMinWidth(96);
    time.setAlignment(Pos.CENTER_RIGHT);
    HBox row = Controls.row(14, kind, name, duration, time, state);
    row.getStyleClass().addAll("recent-row", "clickable");
    Controls.activatable(
        row,
        () -> {
          if (row.getUserData() instanceof RecentItem item) {
            (item.pipeline() ? openPipeline : openJob).accept(item.name());
          }
        });
    return row;
  }

  private void updateRecentRow(HBox row, RecentItem item) {
    var children = row.getChildren();
    ((StackPane) children.get(0))
        .getChildren()
        .setAll(Icons.of(item.pipeline() ? Glyph.PIPELINES : Glyph.JOBS, 18));
    ((Label) children.get(1)).setText(item.name());
    ((Label) children.get(2)).setText(item.duration().map(Formats::duration).orElse(""));
    Label time = (Label) children.get(3);
    time.setText(
        item.startedAt()
            .map(at -> Formats.when(at, clock.instant(), ZoneId.systemDefault()))
            .orElse(
                item.tone() == com.example.datacraft.desktop.api.RunTone.WAITING ? "未开始" : "开始未知"));
    ((StatusRing) children.get(4)).set(Tones.of(item.tone()), item.state());
    row.setAccessibleText(item.name() + " " + item.state() + " " + time.getText());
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
