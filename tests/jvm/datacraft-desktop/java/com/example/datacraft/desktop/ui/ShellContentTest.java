package com.example.datacraft.desktop.ui;

import static com.example.datacraft.desktop.ui.FxTesting.find;
import static com.example.datacraft.desktop.ui.FxTesting.onFx;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.service.BackendStatus;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.ui.shell.ConnectionSwitch;
import com.example.datacraft.desktop.ui.shell.Drawer;
import com.example.datacraft.desktop.ui.shell.Navigator.Destination;
import com.example.datacraft.desktop.ui.shell.Toasts;
import com.example.datacraft.desktop.ui.shell.ViewTabs;
import com.example.datacraft.desktop.ui.theme.ThemeManager;
import com.example.datacraft.desktop.util.Fx;
import com.example.datacraft.desktop.viewmodel.StatusModel;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShellContentTest {
  @TempDir Path home;

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @Test
  void theTabsListEveryViewInOrderAndBadgeTheMonitorWithoutMovingAnItem() {
    onFx(
        () -> {
          ViewTabs tabs = new ViewTabs(ignored -> {});
          javafx.beans.property.SimpleIntegerProperty alerts =
              new javafx.beans.property.SimpleIntegerProperty(0);
          tabs.badge(Destination.MONITOR, alerts);
          tabs.select(Destination.OVERVIEW);
          lay(tabs);
          List<ToggleButton> items = find(tabs, ToggleButton.class);
          assertEquals(
              java.util.Arrays.stream(Destination.values()).map(Destination::title).toList(),
              items.stream().map(ToggleButton::getText).toList());
          for (int index = 0; index < items.size(); index++) {
            assertEquals(
                items.get(index).getText() + "（Ctrl+" + (index + 1) + "）",
                items.get(index).getTooltip().getText());
          }
          Label pill = badge(tabs);
          assertFalse(pill.isVisible());
          List<Double> before = items.stream().map(Node::getLayoutX).toList();
          alerts.set(3);
          tabs.layout();
          assertTrue(pill.isVisible());
          assertEquals("3", pill.getText());
          ToggleButton monitor = items.get(Destination.MONITOR.ordinal());
          assertEquals("监控，3 项需要关注", monitor.getAccessibleText());
          alerts.set(120);
          tabs.layout();
          assertEquals("99+", pill.getText());
          assertEquals(
              before,
              items.stream().map(Node::getLayoutX).toList(),
              "an alert does not move the views away from the pointer");
          assertTrue(
              pill.getLayoutX() >= monitor.getLayoutX() + monitor.getWidth() - 14.5,
              "the count stays clear of the word");
        });
    FxTesting.assertHealthy();
  }

  @Test
  void thePlateLiesUnderTheCurrentViewAndJumpsWithReducedMotion() {
    onFx(
        () -> {
          boolean reduced = Motion.reduced();
          Motion.reduced(true);
          try {
            ViewTabs tabs = new ViewTabs(ignored -> {});
            tabs.select(Destination.OVERVIEW);
            lay(tabs);
            Region plate = (Region) tabs.lookup(".view-plate");
            assertPlate(tabs, plate, Destination.OVERVIEW);
            tabs.select(Destination.PIPELINES);
            tabs.layout();
            assertPlate(tabs, plate, Destination.PIPELINES);
          } finally {
            Motion.reduced(reduced);
          }
        });
    FxTesting.assertHealthy();
  }

  @Test
  void thePlateSlidesAndEndsUnderTheLastOfSeveralQuickChoices() {
    Stage stage = onFx(() -> new Stage());
    boolean reduced = onFx(() -> Motion.reduced());
    try {
      ViewTabs tabs =
          onFx(
              () -> {
                Motion.reduced(false);
                ViewTabs strip = new ViewTabs(ignored -> {});
                strip.select(Destination.OVERVIEW);
                stage.setScene(styled(strip));
                stage.show();
                return strip;
              });
      Region plate = onFx(() -> (Region) tabs.lookup(".view-plate"));
      FxTesting.waitUntil("the plate is placed", () -> plate.getWidth() > 0);
      onFx(
          () -> {
            double start = plate.getLayoutX();
            tabs.select(Destination.SETTINGS);
            tabs.layout();
            assertEquals(start, plate.getLayoutX(), "it slides instead of jumping");
            tabs.select(Destination.JOBS);
          });
      ToggleButton jobs =
          onFx(() -> find(tabs, ToggleButton.class).get(Destination.JOBS.ordinal()));
      FxTesting.waitUntil(
          "the plate arrives",
          () -> plate.getLayoutX() == jobs.getLayoutX() && plate.getWidth() == jobs.getWidth());
    } finally {
      onFx(
          () -> {
            stage.close();
            Motion.reduced(reduced);
          });
    }
    FxTesting.assertHealthy();
  }

  @Test
  void theArrowKeysReallyOpenTheViewTheyMark() {
    onFx(
        () -> {
          List<Destination> opened = new java.util.ArrayList<>();
          ViewTabs tabs = new ViewTabs(opened::add);
          tabs.select(Destination.OVERVIEW);
          lay(tabs);
          assertEquals(List.of(), opened, "marking the current view opens nothing");
          List<ToggleButton> items = find(tabs, ToggleButton.class);
          items.getFirst().requestFocus();
          items.getFirst().fireEvent(key(KeyCode.RIGHT));
          assertEquals(List.of(Destination.JOBS), opened);
          assertTrue(items.get(1).isSelected());
          items.get(1).fire();
          assertTrue(items.get(1).isSelected(), "the current view stays marked");
          items.get(4).fire();
          assertEquals(Destination.ACTIVITY, opened.getLast());
        });
    FxTesting.assertHealthy();
  }

  private static void assertPlate(ViewTabs tabs, Region plate, Destination destination) {
    ToggleButton item = find(tabs, ToggleButton.class).get(destination.ordinal());
    assertTrue(plate.getWidth() > 0);
    assertEquals(item.getBoundsInParent(), plate.getBoundsInParent());
  }

  private static Label badge(ViewTabs tabs) {
    return find(tabs, Label.class).stream()
        .filter(label -> label.getStyleClass().contains("nav-badge"))
        .findFirst()
        .orElseThrow();
  }

  private static Scene styled(javafx.scene.Parent content) {
    StackPane root = new StackPane(content);
    Scene scene = new Scene(root, 960, 200);
    for (String file : List.of("base.css", "light.css", "dark.css", "press-motion.css")) {
      scene
          .getStylesheets()
          .add(
              java.util.Objects.requireNonNull(
                      ShellContentTest.class.getResource(
                          "/com/example/datacraft/desktop/theme/" + file))
                  .toExternalForm());
    }
    return scene;
  }

  private static void lay(javafx.scene.Parent content) {
    Scene scene = styled(content);
    scene.getRoot().applyCss();
    scene.getRoot().layout();
  }

  private static KeyEvent key(KeyCode code) {
    return new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false);
  }

  @Test
  void aLongFailureStaysCompactAndOffersCompleteDetails() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      onFx(
          () -> {
            AtomicReference<String> title = new AtomicReference<>();
            AtomicReference<String> opened = new AtomicReference<>();
            Toasts toasts =
                new Toasts(
                    (name, text) -> {
                      title.set(name);
                      opened.set(text);
                    });
            String complete = "服务器诊断信息 😀\n".repeat(150) + "最后一行";
            toasts.failure(complete);
            layout(toasts, context);
            Region toast = (Region) toasts.getChildren().getFirst();
            assertTrue(toast.getHeight() <= 160, "a notification must not cover the page");
            assertTrue(toast.getWidth() <= 380.5);
            Button details =
                find(toast, Button.class).stream()
                    .filter(button -> "查看详情".equals(button.getText()))
                    .findFirst()
                    .orElseThrow();
            assertTrue(details.isVisible());
            assertTrue(details.isFocusTraversable());
            details.fire();
            assertEquals("通知详情", title.get());
            assertEquals(complete, opened.get());
          });
    }
    FxTesting.assertHealthy();
  }

  @Test
  void shortNotificationsKeepTheirLimitAndCloseActionWithoutExtraDetails() {
    onFx(
        () -> {
          boolean reduced = Motion.reduced();
          Motion.reduced(true);
          try {
            Toasts toasts = new Toasts((title, text) -> {});
            toasts.success("已保存");
            Region first = (Region) toasts.getChildren().getFirst();
            assertEquals(1, find(first, Button.class).size());
            toasts.failure("请求失败一");
            toasts.failure("请求失败二");
            toasts.failure("请求失败三");
            assertEquals(3, toasts.getChildren().size());
            assertFalse(toasts.getChildren().contains(first));
            Region latest = (Region) toasts.getChildren().getLast();
            Button close = find(latest, Button.class).getFirst();
            assertEquals("关闭通知", close.getAccessibleText());
            close.fire();
            assertEquals(2, toasts.getChildren().size());
            assertFalse(toasts.getChildren().contains(latest));
          } finally {
            Motion.reduced(reduced);
          }
        });
    FxTesting.assertHealthy();
  }

  @Test
  void aSuccessGivesWayBeforeAnUnreadFailure() {
    onFx(
        () -> {
          Toasts toasts = new Toasts((title, text) -> {});
          toasts.failure("请求失败");
          Node failure = toasts.getChildren().getFirst();
          toasts.success("已保存");
          toasts.success("已删除");
          toasts.success("已恢复");
          assertEquals(3, toasts.getChildren().size());
          assertTrue(toasts.getChildren().contains(failure), "a failure waits until it is read");
        });
    FxTesting.assertHealthy();
  }

  @Test
  void theConnectionMenuOpensAtOnceAndMarksTheActiveConnection() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      MenuButton menu =
          onFx(
              () -> {
                MenuButton connections = connections(context);
                // Still in the task that built it, so no answer from the store can have come in.
                assertFalse(connections.getItems().isEmpty(), "the first click opens the menu");
                return connections;
              });
      assertEquals("管理连接", onFx(() -> menu.getItems().getLast().getText()));
      context.profiles().saveAndActivate(Profile.localDefaults(), Profile.Secrets.NONE).join();
      String name = Profile.localDefaults().name();
      FxTesting.waitUntil(
          "the menu follows the saved connection",
          () ->
              menu.getItems().stream()
                  .anyMatch(item -> name.equals(item.getText()) && item.getGraphic() != null));
      assertEquals("管理连接", onFx(() -> menu.getItems().getLast().getText()));
      assertEquals(name, onFx(menu::getText));
    }
    FxTesting.assertHealthy();
  }

  @Test
  void theConnectionSaysOnlyWhatIsWrongAndTheHoverTextSaysTheRest() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      onFx(
          () -> {
            MenuButton menu = connections(context);
            assertEquals("未连接", menu.getText());
            assertEquals(2, menu.getTooltip().getText().lines().skip(1).count());
            assertTrue(menu.getAccessibleText().startsWith("未连接，引擎 "));
          });
    }
    java.time.Instant now = java.time.Instant.EPOCH;
    BackendStatus up = BackendStatus.up(java.time.Duration.ofMillis(3), "11 个作业", now);
    BackendStatus down = status(BackendStatus.State.DOWN);
    BackendStatus degraded = status(BackendStatus.State.DEGRADED);
    BackendStatus refused = status(BackendStatus.State.UNAUTHORIZED);
    assertEquals("", ConnectionSwitch.trouble(up, up));
    assertEquals("", ConnectionSwitch.trouble(BackendStatus.connecting(now), up));
    assertEquals("", ConnectionSwitch.trouble(up, status(BackendStatus.State.NOT_CONFIGURED)));
    assertEquals("引擎不可达", ConnectionSwitch.trouble(down, up));
    assertEquals("Airflow 认证失败", ConnectionSwitch.trouble(up, refused));
    assertEquals("均不可达", ConnectionSwitch.trouble(down, down));
    assertEquals("均异常", ConnectionSwitch.trouble(down, degraded));
    FxTesting.assertHealthy();
  }

  @Test
  void aNewNameOfTheActiveConnectionIsShownAtOnce() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      var address = java.net.URI.create("http://127.0.0.1:1");
      var saved =
          context
              .profiles()
              .saveAndActivate(
                  new com.example.datacraft.desktop.store.Profile(
                      com.example.datacraft.desktop.store.Profile.NEW,
                      "旧名称",
                      address,
                      address,
                      "admin",
                      true),
                  com.example.datacraft.desktop.store.Profile.Secrets.NONE)
              .join();
      MenuButton shown = onFx(() -> connections(context));
      assertEquals("旧名称", onFx(() -> shown.getText()));
      context
          .profiles()
          .save(
              new com.example.datacraft.desktop.store.Profile(
                  saved.id(), "新名称", address, address, "admin", true),
              com.example.datacraft.desktop.store.Profile.Secrets.NONE)
          .join();
      FxTesting.waitUntil("the new name is shown", () -> "新名称".equals(shown.getText()));
    }
  }

  @Test
  void choosingTheActiveConnectionAgainAsksItOnceMoreAndKeepsItsDrafts() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      context.profiles().saveAndActivate(Profile.localDefaults(), Profile.Secrets.NONE).join();
      var connection = context.session().current().orElseThrow();
      java.util.concurrent.atomic.AtomicInteger refreshed =
          new java.util.concurrent.atomic.AtomicInteger();
      MenuButton menu = onFx(() -> connections(context, refreshed::incrementAndGet));
      FxTesting.waitUntil(
          "the menu marks the active connection",
          () -> menu.getItems().stream().anyMatch(item -> item.getGraphic() != null));
      onFx(
          () ->
              menu.getItems().stream()
                  .filter(item -> item.getGraphic() != null)
                  .findFirst()
                  .orElseThrow()
                  .fire());
      assertEquals(1, refreshed.get());
      org.junit.jupiter.api.Assertions.assertSame(
          connection, context.session().current().orElseThrow());
    }
    FxTesting.assertHealthy();
  }

  @Test
  void namesWithUnderscoresAreShownAsTheyAre() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      var address = java.net.URI.create("http://127.0.0.1:1");
      context
          .profiles()
          .saveAndActivate(
              new Profile(Profile.NEW, "dev_eu_1", address, address, "admin", true),
              Profile.Secrets.NONE)
          .join();
      String reason = "参数名称重复：local_path";
      MenuButton menu = onFx(() -> connections(context));
      FxTesting.waitUntil("the connections are listed", () -> menu.getItems().size() == 3);
      onFx(
          () -> {
            var root =
                new javafx.scene.layout.VBox(
                    menu,
                    com.example.datacraft.desktop.ui.component.Controls.reason(
                        "参数检查",
                        new javafx.beans.property.SimpleStringProperty(reason),
                        (title, text) -> {}));
            lay(root);
            List<String> drawn =
                FxTesting.find(root, javafx.scene.text.Text.class).stream()
                    .map(javafx.scene.text.Text::getText)
                    .toList();
            assertTrue(drawn.contains("dev_eu_1"), drawn.toString());
            assertTrue(drawn.contains(reason), drawn.toString());
            assertTrue(
                menu.getItems().stream()
                    .noneMatch(item -> item.isMnemonicParsing() && item.getText() != null));
          });
    }
    FxTesting.assertHealthy();
  }

  private static BackendStatus status(BackendStatus.State state) {
    return new BackendStatus(state, java.util.Optional.empty(), "原因", java.time.Instant.EPOCH);
  }

  private static MenuButton connections(AppContext context) {
    return connections(context, () -> {});
  }

  private static MenuButton connections(AppContext context, Runnable refresh) {
    return new ConnectionSwitch(
        context.profiles(),
        context.session(),
        new StatusModel(context.monitor(), Fx.UI),
        Fx.UI,
        () -> {},
        refresh,
        ignored -> {});
  }

  @Test
  void theDrawerKeepsTheKeyboardInsideAndReturnsItOnClosing() {
    Stage stage =
        onFx(
            () -> {
              Stage window = new Stage();
              window.setScene(new Scene(new StackPane(new Button("打开"), new Drawer()), 900, 600));
              window.show();
              return window;
            });
    try {
      onFx(
          () -> {
            boolean reduced = Motion.reduced();
            Motion.reduced(true);
            try {
              StackPane root = (StackPane) stage.getScene().getRoot();
              Button opener = (Button) root.getChildren().getFirst();
              Drawer drawer = (Drawer) root.getChildren().getLast();
              opener.requestFocus();
              Button first = new Button("一");
              Button last = new Button("二");
              drawer.open("标题", new VBox(first, last), () -> {});
              root.applyCss();
              root.layout();
              last.requestFocus();
              last.fireEvent(tab(false));
              Node owner = stage.getScene().getFocusOwner();
              assertTrue(inside(owner, drawer) && owner != last, "Tab goes round in the panel");
              owner.fireEvent(tab(true));
              assertEquals(last, stage.getScene().getFocusOwner());
              drawer.close();
              assertEquals(opener, stage.getScene().getFocusOwner());
            } finally {
              Motion.reduced(reduced);
            }
          });
    } finally {
      onFx(stage::close);
    }
    FxTesting.assertHealthy();
  }

  private static boolean inside(Node node, Node ancestor) {
    for (Node each = node; each != null; each = each.getParent()) {
      if (each == ancestor) {
        return true;
      }
    }
    return false;
  }

  private static KeyEvent tab(boolean back) {
    return new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.TAB, back, false, false, false);
  }

  private static void layout(Toasts toasts, AppContext context) {
    StackPane root = new StackPane(toasts);
    new Scene(root, 960, 640);
    ThemeManager theme = new ThemeManager(context.preferences());
    root.getStylesheets().setAll(theme.stylesheets());
    theme.style(root);
    root.resize(960, 640);
    root.applyCss();
    root.layout();
  }

  @Test
  void aSuccessBesideThreeUnreadFailuresHidesNoneOfThem() {
    onFx(
        () -> {
          Toasts toasts = new Toasts((title, text) -> {});
          toasts.failure("请求失败一");
          toasts.failure("请求失败二");
          toasts.failure("请求失败三");
          List<Node> failures = List.copyOf(toasts.getChildren());
          toasts.success("已保存");
          toasts.success("已删除");
          assertTrue(toasts.getChildren().containsAll(failures));
          assertEquals(4, toasts.getChildren().size(), "one place more for what goes by itself");
          toasts.failure("请求失败四");
          assertEquals(3, toasts.getChildren().size());
          assertFalse(toasts.getChildren().contains(failures.getFirst()));
        });
    FxTesting.assertHealthy();
  }

  @Test
  void aControlThatStopsInTheDrawerDoesNotSendTheKeyboardBehindIt() {
    Stage stage =
        onFx(
            () -> {
              Stage window = new Stage();
              StackPane root =
                  new StackPane(new VBox(new Button("打开"), new Button("后面")), new Drawer());
              window.setScene(new Scene(root, 900, 600));
              window.show();
              return window;
            });
    boolean reduced = onFx(() -> Motion.reduced());
    try {
      Button more = new Button("继续读取");
      Drawer drawer =
          onFx(
              () -> {
                Motion.reduced(true);
                StackPane root = (StackPane) stage.getScene().getRoot();
                find(root, Button.class).getFirst().requestFocus();
                Drawer opened = (Drawer) root.getChildren().getLast();
                opened.open("日志", new VBox(more), () -> {});
                more.requestFocus();
                return opened;
              });
      for (Runnable stop :
          List.<Runnable>of(
              () -> more.setDisable(true),
              () -> more.setVisible(false),
              () -> ((VBox) more.getParent()).getChildren().remove(more))) {
        onFx(
            () -> {
              more.setDisable(false);
              more.setVisible(true);
              more.requestFocus();
              assertEquals(more, stage.getScene().getFocusOwner());
              stop.run();
            });
        // JavaFX moves the focus of a hidden or removed node with the next frame.
        FxTesting.settle();
        assertTrue(onFx(() -> inside(stage.getScene().getFocusOwner(), drawer)));
      }
      onFx(
          () -> {
            drawer.close();
            assertEquals("打开", ((Button) stage.getScene().getFocusOwner()).getText());
          });
    } finally {
      onFx(
          () -> {
            Motion.reduced(reduced);
            stage.close();
          });
    }
    FxTesting.assertHealthy();
  }
}
