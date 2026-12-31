package com.example.datacraft.desktop.ui;

import static com.example.datacraft.desktop.ui.FxTesting.find;
import static com.example.datacraft.desktop.ui.FxTesting.onFx;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.ui.shell.Drawer;
import com.example.datacraft.desktop.ui.shell.Navigator.Destination;
import com.example.datacraft.desktop.ui.shell.Sidebar;
import com.example.datacraft.desktop.ui.shell.Toasts;
import com.example.datacraft.desktop.ui.theme.ThemeManager;
import com.example.datacraft.desktop.util.Fx;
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
  void theSidebarListsEveryViewInOrderAndBadgesTheMonitorWithoutLosingAnItem() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      onFx(
          () -> {
            Sidebar sidebar =
                new Sidebar(
                    ignored -> {},
                    context.profiles(),
                    context.session(),
                    Runnable::run,
                    ignored -> {});
            javafx.beans.property.SimpleIntegerProperty alerts =
                new javafx.beans.property.SimpleIntegerProperty(0);
            sidebar.badge(Destination.MONITOR, alerts);
            List<String> titles =
                find(sidebar, ToggleButton.class).stream().map(ToggleButton::getText).toList();
            assertEquals(
                java.util.Arrays.stream(Destination.values()).map(Destination::title).toList(),
                titles);
            Label pill =
                find(sidebar, Label.class).stream()
                    .filter(label -> label.getStyleClass().contains("nav-badge"))
                    .findFirst()
                    .orElseThrow();
            assertFalse(pill.isVisible());
            alerts.set(3);
            assertTrue(pill.isVisible());
            assertEquals("3", pill.getText());
            ToggleButton monitor =
                find(sidebar, ToggleButton.class).stream()
                    .filter(item -> "监控".equals(item.getText()))
                    .findFirst()
                    .orElseThrow();
            assertEquals("监控，3 项需要关注", monitor.getAccessibleText());
            alerts.set(120);
            assertEquals("99+", pill.getText());
          });
    }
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
                Sidebar sidebar =
                    new Sidebar(
                        ignored -> {}, context.profiles(), context.session(), Fx.UI, ignored -> {});
                MenuButton connections = find(sidebar, MenuButton.class).getFirst();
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
