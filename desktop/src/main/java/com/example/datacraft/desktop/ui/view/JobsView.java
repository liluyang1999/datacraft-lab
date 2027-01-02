package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.api.EngineModels.JobInfo;
import com.example.datacraft.desktop.api.EngineModels.JobResult;
import com.example.datacraft.desktop.api.EngineModels.JobStatus;
import com.example.datacraft.desktop.service.JobCatalog;
import com.example.datacraft.desktop.store.PresetRepository.Preset;
import com.example.datacraft.desktop.store.RecentRunRepository.RecentRun;
import com.example.datacraft.desktop.ui.component.BusyRing;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.EmptyState;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.Icons.Glyph;
import com.example.datacraft.desktop.ui.component.Page;
import com.example.datacraft.desktop.ui.component.ParamEditor;
import com.example.datacraft.desktop.ui.component.RunBars;
import com.example.datacraft.desktop.ui.component.RunMark;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.util.Formats;
import com.example.datacraft.desktop.util.Lists;
import com.example.datacraft.desktop.viewmodel.JobsModel;
import com.example.datacraft.desktop.viewmodel.Labels;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuButton;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * 作业: the engine's jobs, each with the glyph of where it runs; beside them the selected job's form
 * with the run button (a turning ring while a run is on), the outcome as a mark that draws itself
 * with the metrics as figures, and the recent runs as bars.
 */
public final class JobsView implements View {

  private static final double LIST_WIDTH = 248;
  private static final double METRIC_WIDTH = 128;

  private final JobsModel model;
  private final Clock clock;
  private final Dialogs dialogs;
  private final StackPane root = new StackPane();
  private final Timeline elapsedTicker;
  private final BusyRing busy = new BusyRing(16);
  private final ListView<JobInfo> list;
  private final ObservableList<JobInfo> visibleJobs = FXCollections.observableArrayList();
  private final TextField search = new TextField();
  private final ComboBox<KindFilter> kindFilter = new ComboBox<>();
  private final Label filteredSelection = Controls.label("所选作业已被筛掉", "caption");
  private boolean updatingList;

  /** The job to select once the list is read. */
  private String awaited;

  private boolean visible;

  private enum KindFilter {
    ALL("全部", null),
    JVM("JVM", JobCatalog.Kind.JVM),
    SPARK("Spark", JobCatalog.Kind.SPARK),
    BUILT_IN("内置", JobCatalog.Kind.BUILT_IN),
    OTHER("其他", JobCatalog.Kind.OTHER);

    private final String label;
    private final JobCatalog.Kind kind;

    KindFilter(String label, JobCatalog.Kind kind) {
      this.label = label;
      this.kind = kind;
    }

    @Override
    public String toString() {
      return label;
    }
  }

  public JobsView(JobsModel model, Clock clock, Dialogs dialogs, Runnable openSettings) {
    this.model = model;
    this.clock = clock;
    this.dialogs = dialogs;

    list = new ListView<>(visibleJobs);
    list.setId("job-list");
    list.getStyleClass().add("job-list");
    list.setCellFactory(view -> new JobCell(model));
    Label placeholder = Controls.label("正在读取作业", "secondary");
    placeholder.setWrapText(true);
    placeholder
        .textProperty()
        .bind(
            Bindings.createStringBinding(
                () ->
                    !model.jobs().isEmpty()
                        ? "没有匹配的作业"
                        : !model.listProblem().get().isEmpty()
                            ? "作业目录读取失败"
                            : model.loaded().get() ? "引擎上没有作业" : "正在读取作业",
                model.listProblem(),
                model.jobs(),
                model.loaded()));
    list.setPlaceholder(placeholder);
    list.getSelectionModel()
        .selectedItemProperty()
        .addListener(
            (property, before, job) -> {
              if (!updatingList && job != null && !job.equals(model.selected().get())) {
                model.select(job);
              }
            });
    model
        .selected()
        .addListener(
            (property, before, job) -> {
              syncSelection();
            });

    StackPane disc = new StackPane();
    disc.getStyleClass().add("job-glyph");
    Label name = Controls.compactLabel("", "subject", "latin");
    Label summary = Controls.compactLabel("", "secondary");
    var jobDescription =
        Bindings.createStringBinding(
            () -> {
              JobInfo job = model.selected().get();
              return job == null ? "" : job.name() + "\n\n" + model.summary(job);
            },
            model.selected());
    Button descriptionDetails =
        Controls.details("作业说明", "作业说明", jobDescription, dialogs::details, "quiet");
    descriptionDetails.setMinWidth(Region.USE_PREF_SIZE); // the summary gives way, not the words
    model
        .selected()
        .addListener(
            (property, before, job) -> {
              name.setText(job == null ? "" : job.name());
              summary.setText(job == null ? "" : model.summary(job));
              if (job != null) {
                JobCatalog.Kind kind = model.kind(job);
                disc.getChildren().setAll(Icons.of(glyph(kind), 24));
                disc.getStyleClass().removeAll("jvm", "spark", "built-in", "other");
                disc.getStyleClass().add(kindClass(kind));
              }
            });
    VBox description = new VBox(name, summary);
    description.setMinWidth(0);
    HBox.setHgrow(description, Priority.ALWAYS);
    HBox header = Controls.row(12, disc, description, Controls.flush(descriptionDetails));

    ParamEditor editor = new ParamEditor(model.params(), model::addParam, model::removeParam);

    Button run = new Button("运行作业");
    run.getStyleClass().add("primary");
    run.setGraphic(Icons.of(Glyph.PLAY));
    run.textProperty().bind(Bindings.when(model.running()).then("停止等待").otherwise("运行作业"));
    run.disableProperty().bind(model.running().not().and(model.canRun().not()));
    run.setOnAction(
        event -> {
          if (model.running().get()) {
            model.stopWaiting();
          } else {
            model.run();
          }
        });

    // The run button turns into "停止等待" at once; the second half of a double click must not press
    // that, or the run goes on without anyone waiting for its result.
    run.addEventFilter(
        javafx.scene.input.MouseEvent.MOUSE_PRESSED,
        event -> {
          if (event.getClickCount() > 1) {
            event.consume();
          }
        });

    MenuButton presets = new MenuButton("预设");
    presets.getStyleClass().add("quiet");
    presets.setOnShowing(event -> fillPresets(presets));
    presets.disableProperty().bind(model.selected().isNull());

    Button missing = Controls.reason("参数检查", model.missing(), dialogs::details, "notice");
    // An empty form is not a mistake yet: only what was typed wrongly is red.
    model
        .mistaken()
        .subscribe(
            mistaken -> {
              Controls.styled(missing, "failed", mistaken);
              Controls.styled(missing, "hint", !mistaken);
            });
    Label elapsed = Page.collapsing(Controls.label("", "figure-small"));
    elapsed.visibleProperty().bind(elapsed.textProperty().isNotEmpty());
    HBox actions = Controls.row(12, run, elapsed, missing);

    elapsedTicker =
        new Timeline(
            new KeyFrame(javafx.util.Duration.seconds(1), event -> elapsed.setText(elapsedText())));
    elapsedTicker.setCycleCount(Animation.INDEFINITE);
    model
        .running()
        .addListener(
            (property, before, running) -> {
              if (running) {
                run.setGraphic(busy);
                follow(visible);
                elapsed.setText(elapsedText());
              } else {
                follow(false);
                run.setGraphic(Icons.of(Glyph.PLAY));
                elapsed.setText("");
              }
            });

    Button presetError = notice("预设操作失败", "预设详情", model.presetProblem());
    Button error = notice("运行未完成", "运行详情", model.runError());

    actions.getChildren().addAll(presetError, error);

    VBox result = resultSection();

    RunBars bars = new RunBars(JobsModel.RIBBON, 9, 3, 40);
    Label marked = Controls.compactLabel("", "caption");
    Runnable describe =
        () ->
            marked.setText(
                bars.selected().map(bar -> bar.description().replace("\n", "  ")).orElse(""));
    bars.onPick(
        bar -> {
          bars.select(bar.key());
          describe.run();
        });
    model
        .recent()
        .addListener(
            (javafx.collections.ListChangeListener<RecentRun>)
                change -> {
                  bars.set(Segments.ofJobRuns(model.recent(), clock.instant()));
                  describe.run();
                });
    bars.managedProperty().bind(bars.visibleProperty());
    bars.visibleProperty().bind(Bindings.isNotEmpty(model.recent()));
    Button recentError = notice("运行记录读取失败", "运行记录", model.recentProblem());
    VBox recent =
        Page.section(
            Page.heading("最近运行", recentError, marked),
            Page.roomySheet(
                0,
                bars,
                Page.missing(
                    "还没有运行",
                    Bindings.isEmpty(model.recent()),
                    model.recentLoading().not(),
                    model.recentProblem())));

    VBox detail =
        new VBox(
            Page.GAP,
            header,
            Page.section(
                Page.heading("参数", Controls.grow(), Controls.flush(presets)),
                Page.roomySheet(16, editor, actions)),
            result,
            recent);
    ScrollPane scroll = Page.scrollingPart("job-detail", detail);
    HBox.setHgrow(scroll, Priority.ALWAYS);
    // Out to the window's edge, where every page has its scroll bar.
    HBox.setMargin(scroll, new Insets(0, -Page.GAP, 0, 0));
    detail.visibleProperty().bind(model.selected().isNotNull());
    model
        .loaded()
        .addListener(
            (property, before, loaded) -> {
              if (loaded && awaited != null) {
                select(awaited);
              }
            });

    // A refresh that fails while an earlier list is shown: say so above the (stale) list.
    Button listError = notice("作业目录读取失败", "作业目录", model.listProblem());
    VBox.setMargin(listError, new Insets(0, 4, 8, 4));
    VBox listColumn = Page.sheet(filters(), listError, list);
    VBox.setVgrow(list, Priority.ALWAYS);
    listColumn.setMinWidth(LIST_WIDTH);
    listColumn.setPrefWidth(LIST_WIDTH);
    listColumn.setMaxWidth(LIST_WIDTH);
    HBox.setMargin(listColumn, new Insets(0, 0, Page.GAP, 0));

    HBox both = new HBox(Page.GAP, listColumn, scroll);
    VBox.setVgrow(both, Priority.ALWAYS);
    StackPane page = Page.column(new VBox(both));
    page.getStyleClass().add("master-detail");

    EmptyState empty = new EmptyState().set(Glyph.LINK, "先连接你的引擎", "添加连接", openSettings);
    empty.visibleProperty().bind(model.connected().not());
    page.visibleProperty().bind(model.connected());
    root.getChildren().addAll(page, empty);
    model.jobs().addListener((ListChangeListener<JobInfo>) change -> refreshJobs());
    refreshJobs();
  }

  private VBox filters() {
    search.setPromptText("名称或说明");
    search.setId("job-search");
    search.setAccessibleText("查找作业");
    search.getStyleClass().add("search-field");
    search.textProperty().addListener((property, before, now) -> refreshJobs());
    StackPane magnifier = new StackPane(Icons.of(Glyph.SEARCH, 16));
    magnifier.getStyleClass().add("search-glyph");
    magnifier.setMouseTransparent(true);
    magnifier.setMaxWidth(Region.USE_PREF_SIZE);
    StackPane searchBox = new StackPane(search, magnifier);
    StackPane.setAlignment(magnifier, Pos.CENTER_LEFT);
    kindFilter.setId("job-kind");
    kindFilter.setAccessibleText("类型");
    kindFilter.getItems().setAll(KindFilter.values());
    kindFilter.setValue(KindFilter.ALL);
    kindFilter.setMinWidth(0);
    kindFilter.setMaxWidth(Double.MAX_VALUE);
    kindFilter.valueProperty().addListener((property, before, now) -> refreshJobs());
    HBox.setHgrow(kindFilter, Priority.ALWAYS);
    Button clear = Page.collapsing(Controls.iconButton(Icons.close(), "清除筛选", this::clearFilters));
    clear.setId("job-filter-clear");
    clear
        .visibleProperty()
        .bind(
            search
                .textProperty()
                .isNotEmpty()
                .or(kindFilter.valueProperty().isNotEqualTo(KindFilter.ALL)));
    filteredSelection.setWrapText(true);
    filteredSelection.managedProperty().bind(filteredSelection.visibleProperty());
    VBox filters = new VBox(8, searchBox, Controls.row(4, kindFilter, clear), filteredSelection);
    filters.getStyleClass().add("job-filters");
    return filters;
  }

  private void clearFilters() {
    search.clear();
    kindFilter.setValue(KindFilter.ALL);
  }

  private void refreshJobs() {
    String query = search.getText().strip().toLowerCase(Locale.ROOT);
    KindFilter filter = kindFilter.getValue();
    updatingList = true;
    try {
      Lists.reconcile(
          visibleJobs,
          model.jobs().stream()
              .filter(
                  job -> filter == null || filter.kind == null || model.kind(job) == filter.kind)
              .filter(
                  job ->
                      query.isEmpty()
                          || job.name().toLowerCase(Locale.ROOT).contains(query)
                          || model.summary(job).toLowerCase(Locale.ROOT).contains(query))
              .toList(),
          JobInfo::name);
      syncSelection();
    } finally {
      updatingList = false;
    }
  }

  /** Filtering changes discovery only; it never changes the draft or the running job. */
  private void syncSelection() {
    boolean previous = updatingList;
    updatingList = true;
    try {
      JobInfo selected = model.selected().get();
      JobInfo shown =
          selected == null
              ? null
              : visibleJobs.stream()
                  .filter(job -> job.name().equals(selected.name()))
                  .findFirst()
                  .orElse(null);
      if (shown != null) {
        list.getSelectionModel().select(shown);
      } else {
        list.getSelectionModel().clearSelection();
      }
      filteredSelection.setVisible(selected != null && shown == null);
    } finally {
      updatingList = previous;
    }
  }

  private Button notice(
      String shortText, String title, javafx.beans.value.ObservableStringValue text) {
    return Controls.details(shortText, title, text, dialogs::details, "notice", "failed");
  }

  static Glyph glyph(JobCatalog.Kind kind) {
    return switch (kind) {
      case JVM -> Glyph.JVM;
      case SPARK -> Glyph.SPARK;
      case BUILT_IN -> Glyph.BUILT_IN;
      case OTHER -> Glyph.JOBS;
    };
  }

  static String kindClass(JobCatalog.Kind kind) {
    return switch (kind) {
      case JVM -> "jvm";
      case SPARK -> "spark";
      case BUILT_IN -> "built-in";
      case OTHER -> "other";
    };
  }

  private static String kindWord(JobCatalog.Kind kind) {
    return switch (kind) {
      case JVM -> "在 JVM 中运行";
      case SPARK -> "由 Spark 运行";
      case BUILT_IN -> "引擎内置";
      case OTHER -> "引擎作业";
    };
  }

  private String elapsedText() {
    var since = model.runningSince().get();
    return since == null ? "" : Formats.duration(Duration.between(since, clock.instant()));
  }

  private VBox resultSection() {
    RunMark mark = new RunMark();
    Label word = Controls.label("", "section-title");
    Label duration = Controls.label("", "secondary");
    Label message = Controls.compactLabel("", "secondary");
    var resultText =
        Bindings.createStringBinding(() -> resultDetails(model.result().get()), model.result());
    Button details = Controls.details("结果详情", "运行结果", resultText, dialogs::details, "quiet");
    FlowPane tiles = Page.collapsing(new FlowPane(24, 12));
    VBox longValues = Page.collapsing(new VBox(4));
    VBox section =
        Page.section(
            Page.heading("结果"),
            Page.roomySheet(
                16,
                Controls.row(
                    12, mark, new VBox(word, duration), Controls.grow(), Controls.flush(details)),
                message,
                tiles,
                longValues));
    Runnable show =
        () -> {
          JobResult result = model.result().get();
          section.setVisible(result != null);
          section.setManaged(result != null);
          if (result == null) {
            return;
          }
          boolean ok = result.status() == JobStatus.SUCCEEDED;
          mark.show(ok, true);
          word.setText(ok ? "成功" : Labels.state(result.status().name()));
          word.getStyleClass().removeAll("text-success", "text-failed");
          word.getStyleClass().add(ok ? "text-success" : "text-failed");
          duration.setText(result.duration().isZero() ? "" : Formats.duration(result.duration()));
          message.setText(Formats.preview(result.message(), 100));
          tiles.getChildren().clear();
          longValues.getChildren().clear();
          for (Map.Entry<String, String> metric : result.metrics().entrySet()) {
            if (metric.getKey().equals("durationMillis")) {
              continue;
            }
            String value = Formats.compactMetric(metric.getKey(), metric.getValue());
            if (value.length() <= 16) {
              Label figure = Controls.compactLabel(value, "figure-small");
              Label key = Controls.compactLabel(Labels.metric(metric.getKey()), "caption");
              VBox tile = new VBox(figure, key);
              tile.setPrefWidth(METRIC_WIDTH);
              tile.setMaxWidth(METRIC_WIDTH);
              tile.getStyleClass().add("metric-box");
              tiles.getChildren().add(tile);
            } else {
              longValues.getChildren().add(longValue(metric.getKey(), metric.getValue()));
            }
          }
          // After a success the figures say it, and the engine's sentence is one click away. The
          // duration, which every result has, stands beside the mark and is no such figure.
          tiles.setVisible(!tiles.getChildren().isEmpty());
          longValues.setVisible(!longValues.getChildren().isEmpty());
          boolean figures = tiles.isVisible() || longValues.isVisible();
          message.setVisible(!result.message().isBlank() && !(ok && figures));
          message.setManaged(message.isVisible());
        };
    model.result().addListener((property, before, now) -> show.run());
    show.run();
    return section;
  }

  /** What the engine said and every metric under its own name, in full. */
  private static String resultDetails(JobResult result) {
    if (result == null) {
      return "";
    }
    String metrics =
        result.metrics().entrySet().stream()
            .map(metric -> metric.getKey() + " = " + metric.getValue())
            .collect(Collectors.joining("\n"));
    return (result.message() + "\n\n" + metrics).strip();
  }

  /** A value too long for a tile (a checksum, a path): one line, its key, and a copy button. */
  private static HBox longValue(String key, String value) {
    String label = Labels.metric(key);
    Label name = Controls.compactLabel(label, "caption");
    name.setPrefWidth(96);
    name.setMaxWidth(96);
    Label text = Controls.compactLabel(Formats.identifierPreview(value), "mono");
    text.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
    Button copy =
        Controls.iconButton(
            Icons.of(Glyph.COPY, 16),
            "复制 " + Formats.preview(label, 16) + " 原值",
            () -> Controls.copy(value));
    return Controls.row(10, name, text, copy);
  }

  private void fillPresets(MenuButton menu) {
    menu.getItems().clear();
    for (Preset preset : model.presets()) {
      menu.getItems().add(Controls.menuItem(shortName(preset), () -> model.applyPreset(preset)));
    }
    if (!model.presets().isEmpty()) {
      menu.getItems().add(new SeparatorMenuItem());
    }
    menu.getItems()
        .add(
            Controls.menuItem(
                "保存为预设", () -> dialogs.text("保存预设", "预设名称", "").ifPresent(this::savePreset)));
    if (!model.presets().isEmpty()) {
      Menu delete = new Menu("删除预设");
      for (Preset preset : model.presets()) {
        delete
            .getItems()
            .add(
                Controls.menuItem(
                    shortName(preset),
                    () -> {
                      if (dialogs.confirm("删除预设", "删除预设“" + shortName(preset) + "”？", "删除")) {
                        model.deletePreset(preset);
                      }
                    }));
      }
      menu.getItems().add(delete);
    }
  }

  private void savePreset(String name) {
    Optional<Preset> before =
        model.presets().stream().filter(preset -> preset.name().equals(name)).findFirst();
    if (before.isEmpty()
        || dialogs.confirm("覆盖预设", "用当前参数覆盖预设“" + shortName(before.get()) + "”？原来的参数不能找回。", "覆盖")) {
      model.savePreset(name);
    }
  }

  private static String shortName(Preset preset) {
    return Formats.preview(preset.name(), 32);
  }

  /** A job: the glyph of where it runs and its name; the summary is the tooltip. */
  private static final class JobCell extends ListCell<JobInfo> {
    private final JobsModel model;
    private final StackPane glyph = Page.lead();
    private final Label name = Controls.compactLabel("", "name", "latin");
    private final HBox box = Page.row(glyph, name);
    private final Tooltip tip = Controls.tip("");

    JobCell(JobsModel model) {
      this.model = model;
      glyph.getStyleClass().add("job-glyph");
      setPrefWidth(0);
    }

    @Override
    protected void updateItem(JobInfo job, boolean empty) {
      super.updateItem(job, empty);
      if (empty || job == null) {
        setGraphic(null);
        setTooltip(null);
        return;
      }
      JobCatalog.Kind kind = model.kind(job);
      glyph.getChildren().setAll(Icons.of(glyph(kind), 18));
      glyph.getStyleClass().removeAll("jvm", "spark", "built-in", "other");
      glyph.getStyleClass().add(kindClass(kind));
      name.setText(job.name());
      tip.setText(model.summary(job) + "\n" + kindWord(kind));
      setTooltip(tip);
      setGraphic(box);
    }
  }

  /**
   * Selects a job by name, e.g. when the overview opens this view for one: now, or once the list of
   * jobs has been read.
   */
  public void select(String jobName) {
    awaited = model.loaded().get() ? null : jobName;
    model.jobs().stream()
        .filter(job -> job.name().equals(jobName))
        .findFirst()
        .ifPresent(
            job -> {
              awaited = null;
              clearFilters();
              model.select(job);
              list.scrollTo(job);
            });
  }

  @Override
  public Node node() {
    return root;
  }

  @Override
  public void shown() {
    visible = true;
    model.shown();
    follow(model.running().get());
  }

  /** Turns the ring and counts the seconds only while somebody can see it. */
  private void follow(boolean on) {
    busy.spin(on);
    if (on) {
      elapsedTicker.play();
    } else {
      elapsedTicker.stop();
    }
  }

  @Override
  public void hidden() {
    visible = false;
    follow(false);
    model.hidden();
  }

  @Override
  public void refresh() {
    model.refresh();
  }
}
