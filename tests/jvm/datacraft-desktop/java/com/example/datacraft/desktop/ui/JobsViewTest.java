package com.example.datacraft.desktop.ui;

import static com.example.datacraft.desktop.ui.FxTesting.onFx;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.EngineModels.JobInfo;
import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.service.FakeBackends;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.store.RecentRunRepository.RecentRun;
import com.example.datacraft.desktop.ui.component.RunBars;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.ui.theme.ThemeManager;
import com.example.datacraft.desktop.ui.view.JobsView;
import com.example.datacraft.desktop.util.Fx;
import com.example.datacraft.desktop.viewmodel.JobsModel;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JobsViewTest {
  @TempDir Path home;
  private AppContext context;
  private JobsModel model;
  private JobsView view;
  private Parent root;
  private TextField search;
  private ComboBox<?> kind;
  private ListView<?> list;
  private Button clear;

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @BeforeEach
  void open() {
    context = AppContext.open(new AppPaths(home));
    onFx(
        () -> {
          model =
              new JobsModel(
                  context.jobs(),
                  context.catalog(),
                  context.presets(),
                  context.session(),
                  context.preferences(),
                  context.ticker(),
                  Fx.UI);
          view =
              new JobsView(
                  model,
                  context.clock(),
                  new Dialogs(new ThemeManager(context.preferences())),
                  () -> {});
          root = (Parent) view.node();
          new Scene(root);
          root.applyCss();
          model
              .jobs()
              .setAll(
                  new JobInfo("csv-profile", "CSV profile"),
                  new JobInfo("csv-to-parquet", "Convert CSV"),
                  new JobInfo("echo", "Echo message"),
                  new JobInfo("custom-task", "自定义检查"));
          search = (TextField) root.lookup("#job-search");
          kind = (ComboBox<?>) root.lookup("#job-kind");
          clear = (Button) root.lookup("#job-filter-clear");
          list = (ListView<?>) root.lookup("#job-list");
          view.select("echo");
        });
  }

  @AfterEach
  void close() {
    context.close();
    FxTesting.assertHealthy();
  }

  private List<String> names() {
    return list.getItems().stream().map(item -> ((JobInfo) item).name()).toList();
  }

  private void filterKind(String label) {
    for (int index = 0; index < kind.getItems().size(); index++) {
      if (label.equals(kind.getItems().get(index).toString())) {
        kind.getSelectionModel().select(index);
        return;
      }
    }
    throw new AssertionError("No kind: " + label);
  }

  @Test
  void nameAndChineseSummarySearchCombineWithKindAndClear() {
    onFx(
        () -> {
          search.setText("  CSV  ");
          assertEquals(List.of("csv-profile", "csv-to-parquet"), names());
          filterKind("Spark");
          assertEquals(List.of("csv-to-parquet"), names());
          clear.fire();
          assertEquals(4, names().size());
          assertFalse(clear.isVisible(), "nothing to clear, no button");
          search.setText("字节");
          assertEquals(List.of("csv-profile"), names());
          search.setText("自定义");
          filterKind("其他");
          assertEquals(List.of("custom-task"), names());
        });
  }

  @Test
  void hidingTheSelectionPreservesItsDraftAndRestoresTheHighlight() {
    onFx(
        () -> {
          var draft = model.params().getFirst();
          draft.value().set("中文草稿");
          search.setText("csv");
          assertEquals("echo", model.selected().get().name());
          assertNull(list.getSelectionModel().getSelectedItem());
          assertSame(draft, model.params().getFirst());
          assertEquals("中文草稿", draft.value().get());
          assertTrue(
              FxTesting.find(root, Label.class).stream()
                  .anyMatch(label -> label.isVisible() && "所选作业已被筛掉".equals(label.getText())));
          search.setText("does-not-exist");
          assertTrue(list.getItems().isEmpty());
          assertEquals("没有匹配的作业", ((Label) list.getPlaceholder()).getText());
          clear.fire();
          assertEquals(model.selected().get(), list.getSelectionModel().getSelectedItem());
          assertSame(draft, model.params().getFirst());
        });
  }

  @Test
  void aDirectoryRefreshDoesNotChooseAnotherJobOrDiscardTheDraft() {
    onFx(
        () -> {
          var draft = model.params().getFirst();
          draft.value().set("keep");
          search.setText("csv");
          model
              .jobs()
              .setAll(
                  new JobInfo("csv-to-parquet", "New description"),
                  new JobInfo("echo", "Echo message"));
          assertEquals(List.of("csv-to-parquet"), names());
          assertEquals("echo", model.selected().get().name());
          assertSame(draft, model.params().getFirst());
          assertEquals("keep", draft.value().get());
          search.setText("echo");
          model.jobs().set(1, new JobInfo("echo", "Updated description"));
          assertEquals(
              "Updated description",
              ((JobInfo) list.getSelectionModel().getSelectedItem()).description());
          assertSame(draft, model.params().getFirst());
          search.setText("csv");
          list.getSelectionModel().selectFirst();
          assertEquals("csv-to-parquet", model.selected().get().name());
        });
  }

  @Test
  void navigationToAJobRevealsItAndUnknownNamesLeaveTheFilterAlone() {
    onFx(
        () -> {
          search.setText("no match");
          filterKind("Spark");
          view.select("unknown-name");
          assertEquals("no match", search.getText());
          view.select("csv-profile");
          assertEquals("", search.getText());
          assertEquals("全部", kind.getValue().toString());
          assertEquals("csv-profile", model.selected().get().name());
          assertEquals(model.selected().get(), list.getSelectionModel().getSelectedItem());
          assertFalse(list.getItems().isEmpty());
        });
  }

  @Test
  void aJobOpenedBeforeTheListIsReadIsTheOneShownOnceItArrives() {
    try (FakeBackends backends = new FakeBackends()) {
      context
          .profiles()
          .saveAndActivate(
              new Profile(
                  Profile.NEW, "A", backends.engine.uri(), backends.airflow.uri(), "admin", true),
              new Profile.Secrets(
                  Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD)))
          .join();
      onFx(() -> {}); // the switch of the connection reaches the models of this test first
      JobsView fresh =
          onFx(
              () -> {
                model =
                    new JobsModel(
                        context.jobs(),
                        context.catalog(),
                        context.presets(),
                        context.session(),
                        context.preferences(),
                        context.ticker(),
                        Fx.UI);
                JobsView opened =
                    new JobsView(
                        model,
                        context.clock(),
                        new Dialogs(new ThemeManager(context.preferences())),
                        () -> {});
                opened.select("noop"); // the overview opens the view with one of its runs
                assertNull(model.selected().get());
                opened.shown();
                return opened;
              });
      try {
        FxTesting.waitUntil("the jobs are listed", () -> model.selected().get() != null);
        assertEquals("noop", onFx(() -> model.selected().get().name()));
      } finally {
        onFx(fresh::hidden);
      }
    }
  }

  /** The open dialog with this title, once it is there. */
  private static DialogPane dialog(String title) {
    FxTesting.waitUntil("the dialog " + title, () -> pane(title) != null);
    return onFx(() -> pane(title));
  }

  private static DialogPane pane(String title) {
    return Window.getWindows().stream()
        .filter(window -> window instanceof Stage stage && title.equals(stage.getTitle()))
        .filter(Window::isShowing)
        .map(window -> (DialogPane) window.getScene().getRoot())
        .findFirst()
        .orElse(null);
  }

  private static void press(DialogPane pane, String button) {
    Platform.runLater(
        () ->
            FxTesting.find(pane, Button.class).stream()
                .filter(each -> button.equals(each.getText()))
                .findFirst()
                .orElseThrow()
                .fire());
  }

  private void savePresetAs(String name) {
    // The dialog waits for its answer inside this call, so the test must not wait for it.
    Platform.runLater(
        () -> {
          MenuButton presets =
              FxTesting.find(root, MenuButton.class).stream()
                  .filter(menu -> "预设".equals(menu.getText()))
                  .findFirst()
                  .orElseThrow();
          presets.getOnShowing().handle(null);
          presets.getItems().stream()
              .filter(item -> "保存为预设".equals(item.getText()))
              .findFirst()
              .orElseThrow()
              .fire();
        });
    DialogPane pane = dialog("保存预设");
    onFx(() -> FxTesting.find(pane, TextField.class).getFirst().setText(name));
    press(pane, "保存");
    FxTesting.waitUntil("the name was taken", () -> pane("保存预设") == null);
  }

  private String savedValue() {
    return context.presets().list("echo").join().getFirst().params().get("message");
  }

  @Test
  void aPresetIsReplacedOnlyAfterItWasConfirmed() {
    onFx(() -> model.params().getFirst().value().set("first"));
    savePresetAs("生产");
    FxTesting.waitUntil("the preset is listed", () -> model.presets().size() == 1);
    onFx(() -> model.params().getFirst().value().set("second"));

    savePresetAs(" 生产 ");
    press(dialog("覆盖预设"), "取消");
    FxTesting.waitUntil("the question is answered", () -> pane("覆盖预设") == null);
    assertEquals("first", savedValue());

    savePresetAs("生产");
    press(dialog("覆盖预设"), "覆盖");
    FxTesting.waitUntil("the preset is replaced", () -> "second".equals(savedValue()));
  }

  @Test
  void aLongPresetNameDoesNotWidenItsMenu() {
    String name = "很长的预设名称".repeat(30);
    onFx(() -> model.savePreset(name));
    FxTesting.waitUntil("the preset is listed", () -> model.presets().size() == 1);
    onFx(
        () -> {
          MenuButton presets =
              FxTesting.find(root, MenuButton.class).stream()
                  .filter(menu -> "预设".equals(menu.getText()))
                  .findFirst()
                  .orElseThrow();
          presets.getOnShowing().handle(null);
          assertTrue(presets.getItems().getFirst().getText().length() <= 32);
        });
  }

  @Test
  void theRecentRunsCanBeReadWithTheKeyboard() {
    Instant now = context.clock().instant();
    onFx(
        () -> {
          model
              .recent()
              .setAll(
                  run("echo", "FAILED", "newest\nsecond line", now),
                  run("echo", "SUCCEEDED", "older", now.minusSeconds(60)));
          RunBars bars = FxTesting.find(root, RunBars.class).getFirst();
          assertTrue(bars.isFocusTraversable());
          assertFalse(captionNames("newest"));
          for (String message : List.of("newest", "older")) {
            bars.fireEvent(
                new KeyEvent(
                    KeyEvent.KEY_PRESSED, "", "", KeyCode.LEFT, false, false, false, false));
            assertTrue(bars.getAccessibleText().contains(message), bars.getAccessibleText());
            assertTrue(captionNames(message), "not on screen: " + message);
          }
          model.recent().setAll(run("echo", "SUCCEEDED", "other", now.plusSeconds(60)));
          assertFalse(captionNames("older"), "that run is no longer among the bars");
        });
  }

  private boolean captionNames(String message) {
    return FxTesting.find(root, Label.class).stream()
        .filter(label -> label.getStyleClass().contains("caption") && label.isVisible())
        .map(Label::getText)
        .anyMatch(text -> text.contains(message) && !text.contains("\n"));
  }

  private static RecentRun run(String job, String status, String message, Instant at) {
    return new RecentRun(1, job, Map.of(), status, message, Map.of(), at, Duration.ofMillis(5));
  }
}
