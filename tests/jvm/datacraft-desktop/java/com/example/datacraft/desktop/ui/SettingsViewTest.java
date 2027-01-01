package com.example.datacraft.desktop.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.service.FakeBackends;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.ui.shell.Toasts;
import com.example.datacraft.desktop.ui.theme.ThemeManager;
import com.example.datacraft.desktop.ui.view.SettingsView;
import com.example.datacraft.desktop.util.Fx;
import com.example.datacraft.desktop.viewmodel.SettingsModel;
import java.nio.file.Path;
import java.util.List;
import javafx.scene.AccessibleAttribute;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsViewTest {
  @TempDir Path home;

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @Test
  void connectionFieldsHaveLabelsWithoutReplacingTheirActualValues() {
    withView(
        root -> {
          for (String name : List.of("名称", "引擎地址", "Airflow 地址", "用户名")) {
            TextField field = assertInstanceOf(TextField.class, labeled(root, name));
            field.setText("中文实际值");
            assertEquals("中文实际值", field.queryAccessibleAttribute(AccessibleAttribute.TEXT));
          }
          assertInstanceOf(PasswordField.class, labeled(root, "引擎令牌"));
          assertInstanceOf(PasswordField.class, labeled(root, "口令"));
        });
  }

  @Test
  void timeoutAndDataLocationHaveSeparateLabels() {
    withView(
        root -> {
          assertInstanceOf(Spinner.class, labeled(root, "等待上限"));
          TextField location = assertInstanceOf(TextField.class, labeled(root, "位置"));
          assertEquals(
              home.toString(), location.queryAccessibleAttribute(AccessibleAttribute.TEXT));
        });
  }

  @Test
  void aLongDataDirectoryKeepsItsFullAccessiblePathAndAShortPreview() {
    Path location = home.resolve("数艺工坊".repeat(12) + "新建文件夹😀");
    withView(
        location,
        (root, model) -> {
          TextField field = assertInstanceOf(TextField.class, labeled(root, "位置"));
          assertEquals("数艺工坊数艺工坊…工坊新建文件夹😀", field.getText());
          assertEquals(17, field.getText().codePointCount(0, field.getText().length()));
          assertEquals(location.toString(), field.getTooltip().getText());
          assertEquals(
              location.toString(), field.queryAccessibleAttribute(AccessibleAttribute.TEXT));
          assertFalse(field.isEditable());
        });
  }

  @Test
  void aClearRequiresKnownNonEmptyCountsAndRefreshSignalsPendingWork() {
    withView(
        (root, model) -> {
          var buttons = FxTesting.find(root, Button.class);
          var clear =
              buttons.stream()
                  .filter(button -> "清除缓存".equals(button.getText()))
                  .findFirst()
                  .orElseThrow();
          var refresh =
              buttons.stream()
                  .filter(button -> "刷新本机数据".equals(button.getAccessibleText()))
                  .findFirst()
                  .orElseThrow();
          assertTrue(clear.isDisabled(), "cannot clear unknown counts");
          assertFalse(refresh.isDisabled());
          refresh.fire();
          assertTrue(refresh.isDisabled());
          assertTrue(clear.isDisabled());
        });
  }

  @Test
  void theWindowRefreshActionUpdatesLocalDataWithoutReplacingADraft() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      FxTesting.onFx(
          () -> {
            var model =
                new SettingsModel(
                    context.profiles(),
                    context.session(),
                    context.preferences(),
                    context.store().cache(),
                    context.paths(),
                    context.vault().description(),
                    javafx.application.Platform::runLater);
            var theme = new ThemeManager(context.preferences());
            var dialogs = new Dialogs(theme);
            var view =
                new SettingsView(
                    model,
                    dialogs,
                    new Toasts(dialogs::details),
                    ignored -> {},
                    SettingsView.About.none());
            model.name().set("正在编辑");
            view.refresh();
            assertTrue(model.refreshing().get());
            assertEquals("正在编辑", model.name().get());
          });
    }
  }

  @Test
  void confirmingClearReturnsFocusToRefreshAndDisablesTheEmptyAction() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      context
          .activity()
          .record(
              com.example.datacraft.desktop.store.ActivityRepository.Level.INFO,
              com.example.datacraft.desktop.store.ActivityRepository.Source.APP,
              "cached");
      var stage =
          FxTesting.onFx(
              () -> {
                var model =
                    new SettingsModel(
                        context.profiles(),
                        context.session(),
                        context.preferences(),
                        context.store().cache(),
                        context.paths(),
                        context.vault().description(),
                        Fx.UI);
                var window = new javafx.stage.Stage();
                var dialogs = new Dialogs(new ThemeManager(context.preferences()));
                dialogs.owner(window);
                var view =
                    new SettingsView(
                        model,
                        dialogs,
                        new Toasts(dialogs::details),
                        ignored -> {},
                        SettingsView.About.none());
                window.setScene(new Scene((Parent) view.node(), 760, 650));
                window.show();
                view.refresh();
                return window;
              });
      try {
        var clear =
            FxTesting.onFx(
                () ->
                    FxTesting.find(stage.getScene().getRoot(), Button.class).stream()
                        .filter(b -> "清除缓存".equals(b.getText()))
                        .findFirst()
                        .orElseThrow());
        FxTesting.waitUntil("nonempty cache", () -> !clear.isDisabled());
        FxTesting.onFx(
            () -> {
              clear.requestFocus();
              javafx.application.Platform.runLater(
                  () -> {
                    var dialog =
                        Window.getWindows().stream()
                            .filter(javafx.stage.Stage.class::isInstance)
                            .map(javafx.stage.Stage.class::cast)
                            .filter(window -> window.getOwner() == stage)
                            .findFirst()
                            .orElseThrow();
                    try {
                      FxTesting.find(dialog.getScene().getRoot(), Button.class).stream()
                          .filter(button -> "清除".equals(button.getText()))
                          .findFirst()
                          .orElseThrow()
                          .fire();
                    } finally {
                      dialog.hide();
                    }
                  });
              clear.fire();
            });
        FxTesting.waitUntil(
            "focus after clear",
            () ->
                clear.isDisabled()
                    && stage.getScene().getFocusOwner() instanceof Button button
                    && "刷新本机数据".equals(button.getAccessibleText())
                    && !button.isDisabled());
        assertTrue(context.activity().recent(5).join().isEmpty());
        FxTesting.assertHealthy();
      } finally {
        FxTesting.onFx(stage::close);
      }
    }
  }

  @Test
  void cacheControlsAreDiscoverableWithTheKeyboard() {
    withView(
        root -> {
          var buttons = FxTesting.find(root, Button.class);
          assertTrue(
              buttons.stream()
                  .anyMatch(
                      button ->
                          "刷新本机数据".equals(button.getAccessibleText())
                              && button.isFocusTraversable()));
          assertTrue(
              buttons.stream()
                  .anyMatch(
                      button -> "清除缓存".equals(button.getText()) && button.isFocusTraversable()));
        });
  }

  @Test
  void aLongConnectionNameFitsItsListAndRetainsItsFullTooltip() {
    withView(
        (root, model) -> {
          String name = "很长的连接名称".repeat(70);
          Profile defaults = Profile.localDefaults();
          model
              .profiles()
              .setAll(
                  new Profile(
                      12, name, defaults.engineUrl(), defaults.airflowUrl(), "admin", false));
          root.applyCss();
          root.layout();
          Label label =
              FxTesting.find(root, Label.class).stream()
                  .filter(item -> name.equals(item.getText()))
                  .findFirst()
                  .orElseThrow();
          assertTrue(label.getWidth() <= 140, "connection names must not widen the profile list");
          assertEquals(name, label.getTooltip().getText());
        });
  }

  @Test
  void connectionTestDiagnosticsCanBeOpenedWithoutChangingTheDraft() {
    try (AppContext context = AppContext.open(new AppPaths(home));
        FakeBackends backends = new FakeBackends()) {
      String detail = "服务诊断与恢复方法 ".repeat(90);
      backends.engine.on("GET /health", 500, "{\"error\":\"" + detail + "\"}");
      SettingsModel model =
          FxTesting.onFx(
              () ->
                  new SettingsModel(
                      context.profiles(),
                      context.session(),
                      context.preferences(),
                      context.store().cache(),
                      context.paths(),
                      context.vault().description(),
                      Fx.UI));
      Parent root =
          FxTesting.onFx(
              () -> {
                ThemeManager theme = new ThemeManager(context.preferences());
                Dialogs dialogs = new Dialogs(theme);
                SettingsView view =
                    new SettingsView(
                        model,
                        dialogs,
                        new Toasts(dialogs::details),
                        ignored -> {},
                        SettingsView.About.none());
                Parent page = (Parent) view.node();
                Scene scene = new Scene(page, 760, 700);
                scene.getStylesheets().setAll(theme.stylesheets());
                theme.style(page);
                page.resize(760, 700);
                page.applyCss();
                page.layout();
                model.name().set("尚未保存的连接");
                model.engineUrl().set(backends.engine.uri().toString());
                model.engineToken().set(FakeBackends.TOKEN);
                model.airflowUrl().set(backends.airflow.uri().toString());
                model.airflowUser().set("admin");
                model.airflowPassword().set(FakeBackends.PASSWORD);
                model.test();
                return page;
              });
      FxTesting.waitUntil("connection diagnostics arrive", () -> model.testResult().get() != null);
      try {
        FxTesting.onFx(
            () -> {
              root.applyCss();
              root.layout();
              String complete = model.testResult().get().engine().summary();
              assertTrue(complete.contains("服务诊断"));
              Button action =
                  FxTesting.find(root, Button.class).stream()
                      .filter(button -> "引擎 API 详情".equals(button.getAccessibleText()))
                      .findFirst()
                      .orElseThrow();
              assertTrue(action.isFocusTraversable());
              action.fire();
              TextArea shown =
                  Window.getWindows().stream()
                      .flatMap(
                          window ->
                              FxTesting.find(window.getScene().getRoot(), TextArea.class).stream())
                      .filter(area -> complete.equals(area.getText()))
                      .findFirst()
                      .orElseThrow();
              assertFalse(shown.isEditable());
              assertEquals("尚未保存的连接", model.name().get());
              assertEquals(backends.engine.uri().toString(), model.engineUrl().get());
              assertTrue(context.profiles().list().join().isEmpty());
            });
      } finally {
        FxTesting.onFx(() -> List.copyOf(Window.getWindows()).forEach(Window::hide));
      }
    }
    FxTesting.assertHealthy();
  }

  @Test
  void aRefusedFieldIsMarkedAndTheReasonStandsOnThePage() {
    withView(
        (root, model) -> {
          TextField engine = (TextField) labeled(root, "引擎地址");
          model.name().set("连接");
          engine.setText("ftp://example.test");
          model.save();
          assertTrue(engine.getStyleClass().contains("invalid"));
          assertTrue(
              FxTesting.find(root, Button.class).stream()
                  .anyMatch(
                      button ->
                          button.isVisible() && button.getText().equals(model.formError().get())),
              "the reason itself is shown, not only that there is one");
          engine.setText("http://example.test");
          assertFalse(engine.getStyleClass().contains("invalid"));
          assertEquals("", model.formError().get());
        });
  }

  @Test
  void aWaitLimitThatIsNoNumberFallsBackToTheCurrentOne() {
    withView(
        (root, model) -> {
          Spinner<?> limit = (Spinner<?>) labeled(root, "等待上限");
          TextField text = limit.getEditor();
          for (String typed : List.of("", "很久", "99999999999")) {
            text.setText(typed);
            text.fireEvent(new javafx.event.ActionEvent());
            assertEquals(30, model.runTimeout().get(), typed);
            assertEquals("30", text.getText(), typed);
          }
          text.setText(" 45 ");
          text.fireEvent(new javafx.event.ActionEvent());
          assertEquals(45, model.runTimeout().get());
          assertEquals("45", text.getText());
        });
  }

  @Test
  void leavingAnEditedConnectionAsksFirst() {
    withView(
        (root, model) -> {
          model.name().set("尚未保存");
          assertTrue(model.dirty());
          Button add =
              FxTesting.find(root, Button.class).stream()
                  .filter(button -> "添加连接".equals(button.getText()))
                  .findFirst()
                  .orElseThrow();
          answerNextDialog("取消");
          add.fire();
          assertEquals("尚未保存", model.name().get());
          answerNextDialog("放弃修改");
          add.fire();
          assertFalse(model.dirty());
        });
  }

  /** Presses this button in the dialog that the next action opens and waits for. */
  private static void answerNextDialog(String choice) {
    List<Window> before = List.copyOf(Window.getWindows());
    javafx.application.Platform.runLater(
        () ->
            Window.getWindows().stream()
                .filter(window -> !before.contains(window))
                .flatMap(
                    window -> FxTesting.find(window.getScene().getRoot(), Button.class).stream())
                .filter(button -> choice.equals(button.getText()))
                .findFirst()
                .orElseThrow()
                .fire());
  }

  private void withView(java.util.function.Consumer<Parent> check) {
    withView((root, model) -> check.accept(root));
  }

  private void withView(java.util.function.BiConsumer<Parent, SettingsModel> check) {
    withView(home, check);
  }

  private void withView(
      Path directory, java.util.function.BiConsumer<Parent, SettingsModel> check) {
    try (AppContext context = AppContext.open(new AppPaths(directory))) {
      FxTesting.onFx(
          () -> {
            SettingsModel model =
                new SettingsModel(
                    context.profiles(),
                    context.session(),
                    context.preferences(),
                    context.store().cache(),
                    context.paths(),
                    context.vault().description(),
                    javafx.application.Platform::runLater);
            ThemeManager theme = new ThemeManager(context.preferences());
            Dialogs dialogs = new Dialogs(theme);
            SettingsView view =
                new SettingsView(
                    model,
                    dialogs,
                    new Toasts(dialogs::details),
                    ignored -> {},
                    SettingsView.About.none());
            Parent root = (Parent) view.node();
            Scene scene = new Scene(root, 760, 700);
            scene.getStylesheets().setAll(theme.stylesheets());
            theme.style(root);
            root.resize(760, 700);
            root.applyCss();
            root.layout();
            check.accept(root, model);
          });
    }
    FxTesting.assertHealthy();
  }

  private static Node labeled(Parent root, String name) {
    Label label =
        FxTesting.find(root, Label.class).stream()
            .filter(item -> name.equals(item.getText()))
            .findFirst()
            .orElseThrow();
    Node field = label.getLabelFor();
    assertNotNull(field, name + " must label its input");
    assertEquals(label, field.queryAccessibleAttribute(AccessibleAttribute.LABELED_BY));
    return field;
  }
}
