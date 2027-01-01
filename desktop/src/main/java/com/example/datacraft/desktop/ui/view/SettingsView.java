package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.app.BuildInfo;
import com.example.datacraft.desktop.app.Preferences;
import com.example.datacraft.desktop.service.BackendStatus;
import com.example.datacraft.desktop.service.ProfileService.TestResult;
import com.example.datacraft.desktop.store.LocalCache;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.Icons.Glyph;
import com.example.datacraft.desktop.ui.component.Page;
import com.example.datacraft.desktop.ui.component.StatusRing;
import com.example.datacraft.desktop.ui.component.Tones;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.ui.shell.Toasts;
import com.example.datacraft.desktop.util.Formats;
import com.example.datacraft.desktop.viewmodel.Labels;
import com.example.datacraft.desktop.viewmodel.SettingsModel;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.ListChangeListener;
import javafx.geometry.VPos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** 设置: connections, appearance, refresh, the local data in ~/.datacraft, and about. */
public final class SettingsView implements View {

  /**
   * What the about section shows of the connected backends: their versions as they report them,
   * empty while unknown.
   */
  public record About(
      javafx.beans.value.ObservableStringValue engineVersion,
      javafx.beans.value.ObservableStringValue airflowVersion) {

    /** No backend versions: the section shows this build only. */
    public static About none() {
      return new About(
          new javafx.beans.property.SimpleStringProperty(""),
          new javafx.beans.property.SimpleStringProperty(""));
    }
  }

  private static final double LIST_WIDTH = 200;
  private static final double PREVIEW_WIDTH = 104;
  private static final double PREVIEW_HEIGHT = 64;

  private final SettingsModel model;
  private final ScrollPane root;

  public SettingsView(
      SettingsModel model,
      Dialogs dialogs,
      Toasts toasts,
      Consumer<java.nio.file.Path> openFolder,
      About about) {
    this.model = model;
    GridPane groups = new GridPane(Page.GUTTER, Page.GAP);
    for (int column = 0; column < 2; column++) {
      ColumnConstraints share = new ColumnConstraints();
      share.setPercentWidth(50);
      groups.getColumnConstraints().add(share);
    }
    groups.addRow(0, appearance(), refreshSection());
    groups.addRow(1, localData(dialogs, toasts, openFolder), about(about));
    root = Page.scrolling(connections(dialogs, toasts), groups);
  }

  /** A group of settings; two in a row end at the same height. */
  private static VBox group(HBox heading, Node... content) {
    VBox sheet = Page.roomySheet(12, content);
    VBox.setVgrow(sheet, Priority.ALWAYS);
    return Page.section(heading, sheet);
  }

  // ---------- connections ----------

  private Node connections(Dialogs dialogs, Toasts toasts) {
    ListView<Profile> list = new ListView<>(model.profiles());
    list.setPrefWidth(LIST_WIDTH);
    list.setMinWidth(LIST_WIDTH);
    list.setMaxWidth(LIST_WIDTH);
    list.setPrefHeight(0); // as tall as the form beside it
    list.getStyleClass().add("profile-list");
    list.setPlaceholder(Controls.label("还没有连接", "secondary"));
    list.setCellFactory(
        view ->
            new ListCell<>() {
              private final Label name = Controls.compactLabel("");
              private final Label current = Controls.label("当前", "caption");
              private final HBox row = Controls.row(8, name, Controls.grow(), current);

              @Override
              protected void updateItem(Profile profile, boolean empty) {
                super.updateItem(profile, empty);
                if (empty || profile == null) {
                  setGraphic(null);
                  return;
                }
                name.setMaxWidth(120);
                name.setText(profile.name());
                current.setVisible(profile.id() == model.activeId().get());
                setGraphic(row);
              }
            });
    model.activeId().addListener((property, before, now) -> list.refresh());
    list.getSelectionModel()
        .selectedItemProperty()
        .addListener(
            (property, before, profile) -> {
              if (profile != null && !profile.equals(model.editing().get())) {
                // Later: a dialog must not open in the middle of a selection change.
                Platform.runLater(
                    () -> {
                      if (profile.equals(model.editing().get())
                          || !profile.equals(list.getSelectionModel().getSelectedItem())) {
                        return;
                      }
                      if (leavesDraft(dialogs)) {
                        model.edit(profile);
                      } else {
                        showEdited(list);
                      }
                    });
              }
            });
    model.editing().addListener((property, before, profile) -> showEdited(list));
    // A reloaded list drops the selection, although the same profile is still in the form.
    model
        .profiles()
        .addListener(
            (ListChangeListener<Profile>) change -> Platform.runLater(() -> showEdited(list)));
    Button add =
        Controls.button(
            "添加连接",
            () -> {
              if (leavesDraft(dialogs)) {
                model.newProfile();
              }
            },
            "quiet");
    add.setGraphic(Icons.plus());
    TextField name = field(model.name(), "例如 本机部署");
    TextField engineUrl = field(model.engineUrl(), "http://127.0.0.1:8088");
    engineUrl.getStyleClass().add("latin");
    PasswordField token = new PasswordField();
    token.textProperty().bindBidirectional(model.engineToken());
    token.setPromptText("DATACRAFT_API_TOKEN");
    TextField airflowUrl = field(model.airflowUrl(), "http://127.0.0.1:8080");
    airflowUrl.getStyleClass().add("latin");
    TextField user = field(model.airflowUser(), "admin");
    PasswordField password = new PasswordField();
    password.textProperty().bindBidirectional(model.airflowPassword());
    password.setPromptText("Airflow 口令");
    ToggleButton remember = Controls.toggleSwitch("加密保存令牌与口令", on -> {});
    remember.selectedProperty().bindBidirectional(model.remember());
    HBox rememberRow =
        Controls.row(
            10,
            remember,
            Controls.label("加密保存"),
            Controls.info("令牌与口令加密保存在本机（" + model.vaultDescription() + "）。关闭后只在本次运行中使用。"));
    rememberRow.getStyleClass().add("control-row");
    GridPane.setValignment(rememberRow, VPos.BOTTOM);
    GridPane.setFillHeight(rememberRow, false);

    // An address and what signs in to it stand in one row.
    GridPane form = new GridPane(Page.GUTTER, 12);
    for (int column = 0; column < 4; column++) {
      ColumnConstraints share = new ColumnConstraints();
      share.setPercentWidth(25);
      form.getColumnConstraints().add(share);
    }
    form.add(labelled("名称", name), 0, 0, 2, 1);
    form.add(rememberRow, 2, 0, 2, 1);
    form.add(labelled("引擎地址", engineUrl), 0, 1, 2, 1);
    form.add(labelled("引擎令牌", token), 2, 1, 2, 1);
    form.add(labelled("Airflow 地址", airflowUrl), 0, 2, 2, 1);
    form.add(labelled("用户名", user), 2, 2);
    form.add(labelled("口令", password), 3, 2);

    Button error = Controls.reason("连接设置", model.formError(), dialogs::details, "notice", "failed");
    Map<SettingsModel.Field, TextField> checked =
        Map.of(
            SettingsModel.Field.NAME, name,
            SettingsModel.Field.ENGINE_URL, engineUrl,
            SettingsModel.Field.ENGINE_TOKEN, token,
            SettingsModel.Field.AIRFLOW_URL, airflowUrl,
            SettingsModel.Field.AIRFLOW_PASSWORD, password);
    model
        .invalidField()
        .addListener(
            (property, before, field) -> {
              checked.forEach((key, input) -> Controls.styled(input, "invalid", key == field));
              if (field != null) {
                checked.get(field).requestFocus();
              }
            });

    Button save =
        Controls.button(
            "保存",
            () ->
                model
                    .save()
                    .thenAccept(
                        saved -> Platform.runLater(() -> toasts.success("已保存连接 " + saved.name()))),
            "primary");
    Button test = Controls.button("测试连接", model::test);
    test.textProperty().bind(Bindings.when(model.testing()).then("正在测试").otherwise("测试连接"));
    Button connect =
        Controls.button(
            "使用此连接",
            () ->
                model
                    .activate()
                    .thenRun(
                        () -> Platform.runLater(() -> toasts.info("已切换到 " + model.name().get()))));
    connect
        .disableProperty()
        .bind(
            Bindings.createBooleanBinding(
                    () ->
                        model.editing().get() != null
                            && model.editing().get().id() == model.activeId().get(),
                    model.editing(),
                    model.activeId())
                .or(model.busy()));
    Button delete =
        Controls.button(
            "删除",
            () -> {
              Profile profile = model.editing().get();
              if (profile != null
                  && dialogs.confirm(
                      "删除连接", "删除连接“" + profile.name() + "”？它保存的令牌、口令与最近运行一并删除。", "删除")) {
                model.delete();
              }
            },
            "danger");
    delete.disableProperty().bind(model.editing().isNull().or(model.busy()));
    save.disableProperty().bind(model.busy());
    test.disableProperty().bind(model.busy());
    HBox buttons = Controls.row(8, save, test, connect, Controls.grow(), Controls.flush(delete));

    HBox testResult = Page.collapsing(new HBox(24));
    showTest(testResult, model.testResult().get(), dialogs);
    model
        .testResult()
        .addListener((property, before, result) -> showTest(testResult, result, dialogs));

    VBox right = new VBox(16, form, error, buttons, testResult);
    HBox.setHgrow(right, Priority.ALWAYS);
    HBox body = new HBox(Page.GAP, list, right);
    return Page.section(
        Page.heading("连接", Controls.grow(), Controls.flush(add)), Page.roomySheet(0, body));
  }

  /** A field under its name. */
  private static VBox labelled(String text, TextField field) {
    return new VBox(4, Controls.labelFor(text, field, "field-label"), field);
  }

  /** Whether the form may be filled with something else: nothing unsaved, or the user agrees. */
  private boolean leavesDraft(Dialogs dialogs) {
    return !model.dirty()
        || dialogs.confirmWithCancelDefault("放弃修改", "当前连接有未保存的修改，切换后会丢失。", "放弃修改");
  }

  /** The list marks the profile in the form, and nothing while a new one is typed in. */
  private void showEdited(ListView<Profile> list) {
    Profile edited = model.editing().get();
    if (edited == null) {
      list.getSelectionModel().clearSelection();
    } else if (!edited.equals(list.getSelectionModel().getSelectedItem())) {
      list.getSelectionModel().select(edited);
    }
  }

  private static void showTest(HBox box, TestResult result, Dialogs dialogs) {
    box.getChildren().clear();
    box.setVisible(result != null);
    if (result == null) {
      return;
    }
    box.getChildren()
        .addAll(
            testTile("引擎 API", Glyph.ENGINE, result.engine(), dialogs),
            testTile("Airflow", Glyph.AIRFLOW, result.airflow(), dialogs));
  }

  /** One backend's status and latency, with complete diagnostic text available on demand. */
  private static Node testTile(String name, Glyph glyph, BackendStatus status, Dialogs dialogs) {
    StatusRing ring = new StatusRing(36, 3, Icons.of(glyph, 16));
    ring.set(Tones.of(status), name + " " + Labels.status(status));
    boolean up = status.state() == BackendStatus.State.UP;
    Label title = Controls.label(name);
    Label detail =
        Controls.label(
            up ? status.latency().map(Formats::latency).orElse("") : Labels.status(status),
            up ? "latin" : "text-failed");
    Button details =
        Controls.detailsIcon(
            name + " 详情",
            name + " 连接测试",
            new SimpleStringProperty(status.summary()),
            dialogs::details);
    return Controls.row(12, ring, new VBox(title, detail), details);
  }

  private static TextField field(javafx.beans.property.StringProperty value, String prompt) {
    TextField field = new TextField();
    field.textProperty().bindBidirectional(value);
    field.setPromptText(prompt);
    return field;
  }

  private static Label fieldLabel(String text) {
    return Controls.label(text, "field-label");
  }

  // ---------- appearance and refresh ----------

  private Node appearance() {
    HBox theme = themeTiles(model.theme());
    ToggleButton reduced = Controls.toggleSwitch("减少动效", on -> {});
    reduced.selectedProperty().bindBidirectional(model.reducedMotion());
    HBox motion =
        Controls.row(
            10, reduced, Controls.label("减少动效"), Controls.info("切换与图表直接显示。系统已减少动效时，这里不开也生效。"));
    return group(Page.heading("外观"), theme, motion);
  }

  /** Three small windows to pick from: light, dark, and half of each for "follow the system". */
  private static HBox themeTiles(ObjectProperty<Preferences.Theme> value) {
    List<Preferences.Theme> themes =
        List.of(Preferences.Theme.LIGHT, Preferences.Theme.DARK, Preferences.Theme.SYSTEM);
    List<String> names = List.of("浅色", "深色", "跟随系统");
    List<String> previews = List.of("light", "dark", "system");
    ToggleGroup group = new ToggleGroup();
    HBox tiles = new HBox(8);
    for (int index = 0; index < themes.size(); index++) {
      Preferences.Theme theme = themes.get(index);
      Region preview = new Region();
      preview.getStyleClass().addAll("theme-preview", previews.get(index));
      preview.setMinSize(PREVIEW_WIDTH, PREVIEW_HEIGHT);
      preview.setPrefSize(PREVIEW_WIDTH, PREVIEW_HEIGHT);
      ToggleButton tile = new ToggleButton(names.get(index));
      tile.getStyleClass().add("theme-tile");
      tile.setGraphic(preview);
      tile.setContentDisplay(ContentDisplay.TOP);
      tile.setToggleGroup(group);
      tile.setUserData(theme);
      tile.setSelected(theme == value.get());
      tiles.getChildren().add(tile);
    }
    group
        .selectedToggleProperty()
        .addListener(
            (property, before, selected) -> {
              if (selected == null) {
                before.setSelected(true);
              } else {
                value.set((Preferences.Theme) selected.getUserData());
              }
            });
    value.addListener(
        (property, before, now) ->
            group.getToggles().forEach(toggle -> toggle.setSelected(now == toggle.getUserData())));
    return tiles;
  }

  private Node refreshSection() {
    HBox mode =
        Controls.segmented(
            List.of(Preferences.Refresh.STANDARD, Preferences.Refresh.SAVER),
            List.of("标准", "节能"),
            List.of(Glyph.BOLT, Glyph.LEAF),
            model.refresh());
    Spinner<Integer> timeout = new Spinner<>(1, 24 * 60, model.runTimeout().get());
    timeout.setEditable(true);
    keepNumber(timeout);
    timeout.setPrefWidth(110);
    timeout.valueProperty().addListener((property, before, now) -> model.runTimeout().set(now));
    GridPane grid = settingsGrid();
    grid.addRow(
        0,
        fieldLabel("刷新频率"),
        Controls.row(10, mode, Controls.info("标准：连接每 5 秒、流水线每 10 秒刷新。节能：放慢到三分之一。")));
    grid.addRow(
        1,
        Controls.labelFor("等待上限", timeout, "field-label"),
        Controls.row(
            10,
            timeout,
            Controls.label("分钟", "secondary"),
            Controls.info("运行作业最多等这么久。超过后不再等待，作业在引擎上继续运行。")));
    return group(Page.heading("刷新"), grid);
  }

  /** Text that is no number leaves the value as it is, and the field shows that value again. */
  private static void keepNumber(Spinner<Integer> spinner) {
    spinner
        .getValueFactory()
        .setConverter(
            new javafx.util.StringConverter<>() {
              @Override
              public String toString(Integer value) {
                return value == null ? "" : value.toString();
              }

              @Override
              public Integer fromString(String text) {
                try {
                  return Integer.valueOf(text.strip());
                } catch (NumberFormatException noNumber) {
                  return spinner.getValue();
                }
              }
            });
    Runnable showValue = () -> spinner.getEditor().setText(spinner.getValue().toString());
    spinner
        .getEditor()
        .setOnAction(
            event -> {
              spinner.commitValue();
              showValue.run();
            });
    spinner
        .focusedProperty()
        .addListener(
            (property, before, focused) -> {
              if (!focused) {
                showValue.run();
              }
            });
  }

  private Node localData(Dialogs dialogs, Toasts toasts, Consumer<java.nio.file.Path> openFolder) {
    String path = model.dataLocation().toString();
    TextField location = new TextField();
    location.setAccessibleText(path);
    location.setTooltip(Controls.tip(path));
    var name = model.dataLocation().getFileName();
    String folder = Formats.identifierPreview(name == null ? path : name.toString());
    location.setText(folder);
    location
        .focusedProperty()
        .addListener((obs, was, focused) -> location.setText(focused ? path : folder));
    location.setEditable(false);
    location.getStyleClass().add("latin");
    Button open =
        Controls.iconButton(
            Icons.of(Glyph.FOLDER), "打开文件夹", () -> openFolder.accept(model.dataLocation()));
    Label size = Controls.label("", "figure-small");
    size.textProperty().bind(model.dataSize());
    var counts = model.cacheCounts();
    var reading = model.clearing().or(model.refreshing());
    Label runs = cacheCount(Glyph.JOBS, "运行", LocalCache.Counts::runs);
    Label activity = cacheCount(Glyph.ACTIVITY, "活动", LocalCache.Counts::activity);
    HBox totals = Controls.row(8, runs, activity);
    totals.visibleProperty().bind(counts.isNotNull());
    totals.managedProperty().bind(totals.visibleProperty());
    Label status = Controls.label("", "secondary");
    status.textProperty().bind(Bindings.when(reading).then("读取中").otherwise("暂不可用"));
    status.visibleProperty().bind(counts.isNull());
    status.managedProperty().bind(status.visibleProperty());
    Button refresh =
        Controls.iconButton(Icons.of(Glyph.REFRESH, 16), "刷新本机数据", model::refreshLocalData);
    refresh.disableProperty().bind(reading);
    Button clear =
        Controls.button(
            "清除缓存",
            () -> {
              if (dialogs.confirm("清除缓存", "删除本机缓存的最近运行与活动记录？连接配置、预设与设置保留。", "清除")) {
                model
                    .clearCache()
                    .whenComplete(
                        (ignored, failure) ->
                            Platform.runLater(
                                () -> {
                                  if (failure == null) {
                                    toasts.success("已清除缓存");
                                    focusRefreshWhenReady(refresh);
                                  } else {
                                    toasts.failure("清除失败，稍后重试");
                                  }
                                }));
              }
            },
            "danger");
    clear.setGraphic(Icons.of(Glyph.TRASH, 16));
    clear
        .disableProperty()
        .bind(
            reading.or(
                Bindings.createBooleanBinding(
                    () ->
                        counts.get() == null
                            || (counts.get().runs() == 0 && counts.get().activity() == 0),
                    counts)));
    GridPane grid = settingsGrid();
    HBox locationRow = Controls.row(8, location, open, Controls.info("保存设置、连接、预设与缓存，不保存业务数据。"));
    HBox.setHgrow(location, Priority.ALWAYS);
    grid.addRow(0, Controls.labelFor("位置", location, "field-label"), locationRow);
    grid.addRow(1, fieldLabel("占用"), size);
    grid.addRow(2, fieldLabel("缓存"), Controls.row(8, totals, status));
    return group(Page.heading("本机数据", Controls.grow(), clear, Controls.flush(refresh)), grid);
  }

  private static void focusRefreshWhenReady(Button refresh) {
    var scene = refresh.getScene();
    if (scene == null) {
      return;
    }
    var focus = scene.getFocusOwner();
    if (!refresh.isDisabled()) {
      refresh.requestFocus();
      return;
    }
    refresh
        .disabledProperty()
        .addListener(
            new javafx.beans.value.ChangeListener<Boolean>() {
              @Override
              public void changed(
                  javafx.beans.value.ObservableValue<? extends Boolean> property,
                  Boolean before,
                  Boolean disabled) {
                if (!disabled) {
                  property.removeListener(this);
                  if (refresh.getScene() == scene && scene.getFocusOwner() == focus) {
                    refresh.requestFocus();
                  }
                }
              }
            });
  }

  private Label cacheCount(Glyph glyph, String title, ToLongFunction<LocalCache.Counts> read) {
    Label chip = Controls.chip(glyph, "");
    var count = model.cacheCounts().map(read::applyAsLong);
    chip.textProperty().bind(count.map(n -> title + " " + Formats.compactCount(n)).orElse(""));
    var tip = new javafx.scene.control.Tooltip();
    tip.textProperty().bind(count.map(n -> title + " " + Formats.thousands(n) + " 条").orElse(""));
    chip.setTooltip(tip);
    chip.accessibleTextProperty().bind(tip.textProperty());
    return chip;
  }

  // ---------- about ----------

  private Node about(About about) {
    // The name and icon stand in the window's frame; here only what can be told apart: versions.
    GridPane grid = settingsGrid();
    Label version = Controls.label(BuildInfo.version(), "latin");
    version.setAccessibleText(BuildInfo.PRODUCT + " 版本 " + BuildInfo.version());
    grid.addRow(0, fieldLabel("应用"), version);
    grid.addRow(1, fieldLabel("引擎 API"), backendVersion(about.engineVersion()));
    grid.addRow(2, fieldLabel("Airflow"), backendVersion(about.airflowVersion()));
    return group(Page.heading("版本"), grid);
  }

  private static Label backendVersion(javafx.beans.value.ObservableStringValue version) {
    Label label = Controls.label("", "latin");
    label
        .textProperty()
        .bind(
            javafx.beans.binding.Bindings.createStringBinding(
                () -> version.get() == null || version.get().isBlank() ? "—" : version.get(),
                version));
    return label;
  }

  private static GridPane settingsGrid() {
    GridPane grid = new GridPane();
    grid.setHgap(12);
    grid.setVgap(12);
    ColumnConstraints labels = new ColumnConstraints(64);
    ColumnConstraints fields = new ColumnConstraints();
    fields.setHgrow(Priority.ALWAYS);
    grid.getColumnConstraints().addAll(labels, fields);
    return grid;
  }

  @Override
  public Node node() {
    return root;
  }

  @Override
  public void shown() {
    model.load();
  }

  @Override
  public void refresh() {
    model.refreshLocalData();
  }
}
