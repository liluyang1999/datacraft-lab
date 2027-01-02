package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.api.RunTone;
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
                          + Formats.when(
                              model.staleSince().get(), clock.instant(), ZoneId.systemDefault())
                          + "。"
                          + text
                      : text;
            },
            model.problem(),
            model.staleSince(),
            model.applied(), // with every read: a time of today needs its date tomorrow
            model.dags());
    Button problem = Controls.details("流水线未更新", "流水线状态", problemText, dialogs::details, "notice");

    VBox lanes = new VBox();
    var laneRows =
        Rows.bind(
            lanes,
            model.dags(),
            () -> new SummaryLane(openPipeline, triggerPipeline),
            (lane, dag) -> lane.show(dag, clock.instant()));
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
        Rows.bind(recentRows, newest, () -> new RecentRow(openPipeline, openJob), RecentRow::show);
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
    Button details = Controls.detailsIcon("连接详情", name, detail, dialogs::details);
    HBox tile = tile(ring, new VBox(title, latency, state));
    tile.getChildren().add(Controls.flush(details));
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

  /** A lane that only says when its schedule is off: the switch for it is on the pipelines page. */
  private static final class SummaryLane extends Lane {
    private final Label paused = Page.collapsing(Controls.chip(Glyph.PAUSE, "已暂停"));

    SummaryLane(Consumer<String> openPipeline, Consumer<String> triggerPipeline) {
      super(
          OverviewModel.RIBBON,
          dag -> openPipeline.accept(dag.dagId()),
          dag -> triggerPipeline.accept(dag.dagId()));
      addBeforeTrigger(paused);
    }

    @Override
    void show(DagRow dag, Instant now) {
      super.show(dag, now);
      paused.setVisible(dag.dag().paused());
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
        .min(Instant::compareTo)
        .map(at -> Formats.when(at, clock.instant(), ZoneId.systemDefault()))
        .orElse("");
  }

  /**
   * A run by name. Its figures stand in the columns of the lanes above: how long it took under the
   * bars, which draw the same, then how it ended and when it began.
   */
  private final class RecentRow extends HBox {
    private final StackPane kind = Page.lead();
    private final Label name = Controls.compactLabel("", "name", "latin");
    private final Label duration = Controls.label("", "secondary", "latin");
    private final StatusRing state = StatusRing.dot();
    private final Label time = Controls.label("", "secondary", "latin");
    private RecentItem item;

    RecentRow(Consumer<String> openPipeline, Consumer<String> openJob) {
      super(Page.ROW_GAP);
      setAlignment(Pos.CENTER_LEFT);
      getStyleClass().addAll("recent-row", "clickable");
      name.setMinWidth(80);
      name.setPrefWidth(Page.NAME_WIDTH);
      name.setMaxWidth(Page.NAME_WIDTH);
      double bars = RunBars.compactWidth(OverviewModel.RIBBON);
      duration.setMinWidth(bars);
      duration.setPrefWidth(bars);
      getChildren().addAll(kind, name, duration, state, time);
      Controls.activatable(
          this,
          () -> {
            if (item != null) {
              (item.pipeline() ? openPipeline : openJob).accept(item.name());
            }
          });
    }

    void show(RecentItem shown) {
      item = shown;
      kind.getChildren().setAll(Icons.of(shown.pipeline() ? Glyph.PIPELINES : Glyph.JOBS, 18));
      name.setText(shown.name());
      duration.setText(shown.duration().map(Formats::duration).orElse(""));
      time.setText(
          shown
              .startedAt()
              .map(at -> Formats.when(at, clock.instant(), ZoneId.systemDefault()))
              .orElse(shown.tone() == RunTone.WAITING ? "未开始" : "开始未知"));
      state.set(Tones.of(shown.tone()), shown.state());
      setAccessibleText(shown.name() + " " + shown.state() + " " + time.getText());
    }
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
