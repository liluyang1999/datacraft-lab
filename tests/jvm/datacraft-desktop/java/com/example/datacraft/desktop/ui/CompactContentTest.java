package com.example.datacraft.desktop.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.AirflowModels.Task;
import com.example.datacraft.desktop.api.AirflowModels.TaskInstance;
import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.TaskGraph;
import com.example.datacraft.desktop.ui.component.TaskGraph.Coverage;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.ui.shell.Drawer;
import com.example.datacraft.desktop.ui.shell.Toasts;
import com.example.datacraft.desktop.ui.theme.ThemeManager;
import com.example.datacraft.desktop.viewmodel.Labels;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javafx.beans.property.SimpleStringProperty;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompactContentTest {
  @TempDir Path home;

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @Test
  void detailsActionUsesTheLatestCompleteValueAndHidesWhenEmpty() {
    FxTesting.onFx(
        () -> {
          SimpleStringProperty detail = new SimpleStringProperty("");
          AtomicReference<String> opened = new AtomicReference<>();
          Button button =
              Controls.details("查看详情", "诊断", detail, (title, text) -> opened.set(title + text));
          assertFalse(button.isVisible());
          assertFalse(button.isManaged());
          detail.set("完整内容".repeat(200));
          assertTrue(button.isFocusTraversable());
          assertTrue(button.isVisible());
          assertEquals("查看详情", button.getText());
          button.fire();
          assertEquals("诊断" + detail.get(), opened.get());
          detail.set(" ");
          assertFalse(button.isManaged());
        });
  }

  @Test
  void graphKeepsEvidenceAndKeyboardActionsScopedToTheLatestMappedInstance() {
    FxTesting.onFx(
        () -> {
          AtomicReference<TaskInstance> opened = new AtomicReference<>();
          TaskGraph graph = new TaskGraph(opened::set);
          var shape = List.of(new Task("load", "旧名称", List.of(), "operator"));
          var ok = mapped(0, "success", 1);
          var failed = mapped(100, "failed", 2);
          graph.set(shape, List.of(ok), Coverage.PARTIAL);
          var card = graph.lookup(".task-card");
          assertTrue(
              card.getStyleClass().contains("none"), "a partial success is not a group success");
          assertTrue(card.getAccessibleText().contains("已读"));
          assertTrue(card.isFocusTraversable());
          var renamed = List.of(new Task("load", "新名称", List.of(), "operator"));
          graph.set(renamed, List.of(ok, failed), Coverage.CURRENT);
          assertTrue(card.getAccessibleText().contains("新名称"));
          assertTrue(card.getAccessibleText().contains("失败 1 / 2"));
          assertTrue(card.getAccessibleText().contains("映射 100"));
          assertTrue(card.getAccessibleText().contains("第 2 次"));
          assertTrue(card.getStyleClass().contains("failed"));
          card.fireEvent(
              new KeyEvent(
                  KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
          assertEquals(failed, opened.get());
          graph.set(renamed, List.of(ok), Coverage.STALE);
          assertTrue(card.getStyleClass().contains("none"));
          assertTrue(card.getAccessibleText().contains("上次"));
          assertFalse(card.isFocusTraversable());
          opened.set(null);
          card.fireEvent(
              new KeyEvent(
                  KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
          assertEquals(null, opened.get());
          graph.set(renamed, List.of(ok, mapped(1, null, 0)), Coverage.CURRENT);
          assertFalse(card.getStyleClass().contains("success"));
          graph.set(renamed, List.of(), Coverage.PARTIAL);
          assertTrue(card.getAccessibleText().contains("未读取"));
          assertFalse(card.isFocusTraversable());
          opened.set(null);
          card.fireEvent(
              new KeyEvent(
                  KeyEvent.KEY_PRESSED, "", "", KeyCode.SPACE, false, false, false, false));
          assertEquals(null, opened.get());
        });
    FxTesting.assertHealthy();
  }

  @Test
  void onlyARetryOrAMappedInstanceNamesItsAttempt() {
    assertEquals("", Labels.attempt(-1, 0));
    assertEquals("", Labels.attempt(-1, 1));
    assertEquals("第 2 次", Labels.attempt(-1, 2));
    assertEquals("映射 3 · 第 1 次", Labels.attempt(3, 1));
    FxTesting.onFx(
        () -> {
          TaskGraph graph = new TaskGraph(ignored -> {});
          var shape = List.of(new Task("load", "载入", List.of(), "operator"));
          graph.set(shape, List.of(mapped(-1, "success", 1)), Coverage.CURRENT);
          var card = graph.lookup(".task-card");
          assertFalse(card.getAccessibleText().contains("第 1 次"));
          assertTrue(card.getAccessibleText().contains("查看日志"));
        });
  }

  @Test
  void aFocusedCardIsRevealedWhereTheNextLayoutPutsIt() {
    record Page(Stage stage, Button above, TaskGraph graph) {}
    Page page =
        FxTesting.onFx(
            () -> {
              Button above = new Button("别处"); // has the focus first
              above.setMinHeight(100);
              TaskGraph graph = new TaskGraph(ignored -> {});
              var shape = List.of(new Task("load", "载入", List.of(), "operator"));
              graph.set(shape, List.of(mapped(0, "failed", 1)), Coverage.CURRENT);
              Region below = new Region();
              below.setMinHeight(600);
              ScrollPane scroll = new ScrollPane(new VBox(above, graph, below));
              Stage stage = new Stage();
              stage.setScene(new Scene(scroll, 500, 300));
              stage.show();
              above.requestFocus();
              return new Page(stage, above, graph);
            });
    try {
      FxTesting.settle();
      FxTesting.onFx(
          () -> {
            // New data grows the page in the same moment in which the card gets the focus.
            page.above().setMinHeight(700);
            page.graph().lookup(".task-card").requestFocus();
          });
      FxTesting.settle();
      FxTesting.onFx(
          () -> {
            var card = page.graph().lookup(".task-card");
            var bounds = card.localToScene(card.getLayoutBounds());
            assertTrue(
                bounds.getMinY() >= 0 && bounds.getMaxY() <= 300, "card out of view: " + bounds);
          });
    } finally {
      FxTesting.onFx(page.stage()::close);
    }
  }

  @Test
  void hoverTextWrapsInsteadOfRunningAcrossTheScreen() {
    FxTesting.onFx(
        () -> {
          var tip = Controls.tip("很长的说明".repeat(80));
          assertTrue(tip.isWrapText());
          assertEquals(420, tip.getMaxWidth());
          assertTrue(Controls.info("说明").isFocusTraversable());
        });
  }

  private static TaskInstance mapped(int index, String state, int attempt) {
    return new TaskInstance(
        "load",
        "Load",
        index,
        Optional.ofNullable(state),
        attempt,
        2,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        "operator");
  }

  @Test
  void graphAndDrawerNamesCannotDisplaceTheirControls() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      FxTesting.onFx(
          () -> {
            String name = "很长的任务名称".repeat(100);
            TaskGraph graph = new TaskGraph(task -> {});
            graph.set(
                List.of(new Task("id", name, List.of(), "operator")),
                List.of(),
                TaskGraph.Coverage.NO_RUN);
            Drawer drawer = new Drawer();
            drawer.open(name, graph, () -> {});
            StackPane root = new StackPane(drawer);
            new Scene(root, 960, 640);
            ThemeManager theme = new ThemeManager(context.preferences());
            root.getStylesheets().setAll(theme.stylesheets());
            theme.style(root);
            root.resize(960, 640);
            root.applyCss();
            root.layout();
            Label taskName = (Label) graph.lookup(".task-name");
            assertTrue(taskName.getWidth() <= 150, "task name stays inside its card");
            Label title = (Label) drawer.lookup(".section-title");
            assertTrue(title.getWidth() <= 440, "drawer title leaves its close action visible");
            assertEquals(name, title.getTooltip().getText());
            drawer.close();
            graph.pause();
          });
    }
    FxTesting.assertHealthy();
  }

  @Test
  void aShortDetailTakesALittleWindowAndADecisionShowsWhatCannotBeUndone() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      FxTesting.onFx(
          () -> {
            Stage owner = new Stage();
            owner.setScene(new Scene(new StackPane(), 960, 640));
            owner.show();
            try {
              Dialogs dialogs = new Dialogs(new ThemeManager(context.preferences()));
              dialogs.owner(owner);
              dialogs.details("作业说明", "csv-profile\n\n一句话的说明。");
              Window details = dialogOf(owner);
              TextArea area = (TextArea) details.getScene().lookup(".text-area");
              assertTrue(area.getHeight() < 140, "height " + area.getHeight());
              assertTrue(area.getHeight() > 60, "three lines fit: " + area.getHeight());
              details.hide();
              var danger = new java.util.concurrent.atomic.AtomicBoolean();
              javafx.application.Platform.runLater(
                  () -> {
                    Window prompt = dialogOf(owner);
                    danger.set(
                        FxTesting.find(prompt.getScene().getRoot(), Button.class).stream()
                            .filter(button -> "删除".equals(button.getText()))
                            .anyMatch(button -> button.getStyleClass().contains("danger")));
                    prompt.hide();
                  });
              dialogs.confirm("删除预设", "删除预设“一”？", "删除");
              assertTrue(danger.get(), "the action that deletes looks like one");
            } finally {
              owner.close();
            }
          });
    }
    FxTesting.assertHealthy();
  }

  private static Window dialogOf(Stage owner) {
    return Window.getWindows().stream()
        .filter(window -> window instanceof Stage stage && stage.getOwner() == owner)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void theSentenceOfANotificationStandsLevelWithItsIcon() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      FxTesting.onFx(
          () -> {
            ThemeManager theme = new ThemeManager(context.preferences());
            Toasts toasts = new Toasts((title, text) -> {});
            Scene scene = new Scene(new StackPane(toasts), 600, 300);
            scene.getStylesheets().setAll(theme.stylesheets());
            theme.style(scene.getRoot());
            toasts.success("已触发");
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            var toast = (javafx.scene.Parent) toasts.getChildren().getFirst();
            // The skin's text node: the label itself may be taller than its one line.
            var words =
                FxTesting.find(toast, javafx.scene.text.Text.class).stream()
                    .filter(text -> "已触发".equals(text.getText()))
                    .findFirst()
                    .orElseThrow();
            assertEquals(
                middle(FxTesting.find(toast, Button.class).getFirst()), middle(words), 1.5);
          });
    }
  }

  private static double middle(javafx.scene.Node node) {
    return node.localToScene(node.getBoundsInLocal()).getCenterY();
  }

  @Test
  void detailsDialogKeepsLongContentScrollableAndComplete() {
    try (AppContext context = AppContext.open(new AppPaths(home))) {
      FxTesting.onFx(
          () -> {
            Stage owner = new Stage();
            owner.setScene(new Scene(new StackPane(), 960, 640));
            owner.show();
            try {
              Dialogs dialogs = new Dialogs(new ThemeManager(context.preferences()));
              dialogs.owner(owner);
              String content = "完整的诊断信息 😀\n".repeat(500);
              dialogs.details("诊断详情", content);
              Window window =
                  Window.getWindows().stream()
                      .filter(
                          candidate ->
                              candidate != owner
                                  && candidate instanceof Stage stage
                                  && stage.getOwner() == owner)
                      .findFirst()
                      .orElseThrow();
              TextArea area = (TextArea) window.getScene().lookup(".text-area");
              assertEquals(content, area.getText());
              assertEquals(
                  content, area.queryAccessibleAttribute(javafx.scene.AccessibleAttribute.TEXT));
              assertFalse(area.isEditable());
              assertTrue(window.getWidth() <= owner.getWidth());
              assertTrue(window.getHeight() <= owner.getHeight());
              window.hide();
            } finally {
              owner.close();
            }
          });
    }
    FxTesting.assertHealthy();
  }
}
