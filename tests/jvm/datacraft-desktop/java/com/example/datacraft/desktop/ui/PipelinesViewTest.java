package com.example.datacraft.desktop.ui;

import static com.example.datacraft.desktop.ui.FxTesting.onFx;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.AirflowModels.Dag;
import com.example.datacraft.desktop.api.AirflowModels.Task;
import com.example.datacraft.desktop.api.StubServer;
import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.service.FakeBackends;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.ui.shell.Drawer;
import com.example.datacraft.desktop.ui.shell.Toasts;
import com.example.datacraft.desktop.ui.theme.ThemeManager;
import com.example.datacraft.desktop.ui.view.PipelinesView;
import com.example.datacraft.desktop.util.Fx;
import com.example.datacraft.desktop.viewmodel.DagRow;
import com.example.datacraft.desktop.viewmodel.PipelinesModel;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javafx.scene.AccessibleRole;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PipelinesViewTest {
  @TempDir Path home;
  private AppContext context;
  private Drawer drawer;
  private ToggleButton asJson;
  private PipelinesModel model;
  private PipelinesView view;
  private StackPane root;

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @BeforeEach
  void open() {
    context = AppContext.open(new AppPaths(home));
    onFx(
        () -> {
          drawer = new Drawer();
          model =
              new PipelinesModel(
                  context.pipelines(),
                  context.catalog(),
                  context.json(),
                  context.session(),
                  context.preferences(),
                  context.ticker(),
                  Fx.UI);
          ThemeManager theme = new ThemeManager(context.preferences());
          Dialogs dialogs = new Dialogs(theme);
          view =
              new PipelinesView(
                  model,
                  context.clock(),
                  drawer,
                  new Toasts(dialogs::details),
                  context.json(),
                  () -> {},
                  dialogs);
          root = new StackPane(view.node(), drawer);
          Scene scene = new Scene(root, 760, 520);
          scene.getStylesheets().setAll(theme.stylesheets());
          theme.style(root);
          root.resize(760, 520);
          view.trigger("datacraft_spark_etl");
          root.applyCss();
          asJson = FxTesting.find(drawer, ToggleButton.class).getFirst();
        });
  }

  @AfterEach
  void close() {
    onFx(() -> List.copyOf(Window.getWindows()).forEach(Window::hide));
    onFx(drawer::close);
    context.close();
    FxTesting.assertHealthy();
  }

  private TextArea jsonText() {
    drawer.applyCss();
    return FxTesting.find(drawer, TextArea.class).getFirst();
  }

  private Button button(String text) {
    return FxTesting.find(drawer, Button.class).stream()
        .filter(button -> text.equals(button.getText()))
        .findFirst()
        .orElseThrow();
  }

  private boolean errorContains(String text) {
    Optional<Button> action =
        FxTesting.find(drawer, Button.class).stream()
            .filter(
                button ->
                    button.isVisible()
                        && button.getAccessibleText() != null
                        && button.getAccessibleText().startsWith("运行未提交："))
            .findFirst();
    if (action.isEmpty()) {
      return false;
    }
    action.get().fire();
    try {
      return Window.getWindows().stream()
          .flatMap(window -> FxTesting.find(window.getScene().getRoot(), TextArea.class).stream())
          .anyMatch(area -> !area.isEditable() && area.getText().contains(text));
    } finally {
      List.copyOf(Window.getWindows()).forEach(Window::hide);
    }
  }

  @Test
  void longPipelineNamesLeaveTheRunActionsInsideThePage() {
    onFx(
        () -> {
          String name = "很长的流水线名称".repeat(60);
          model
              .dags()
              .setAll(
                  new DagRow(
                      new Dag(name, name, false, "", null, List.of(), false, Optional.empty()),
                      List.of()));
          model.selectDag(name);
          root.applyCss();
          root.layout();
          List<Label> names =
              FxTesting.find(root, Label.class).stream()
                  .filter(label -> name.equals(label.getText()))
                  .toList();
          assertEquals(2, names.size());
          for (Label label : names) {
            FxTesting.assertYields(label);
            assertEquals(name, label.getTooltip().getText());
          }
          Button trigger =
              FxTesting.find((javafx.scene.Parent) root.getChildren().getFirst(), Button.class)
                  .stream()
                  .filter(button -> "触发运行".equals(button.getText()))
                  .findFirst()
                  .orElseThrow();
          assertTrue(
              trigger.localToScene(trigger.getBoundsInLocal()).getMaxX() <= 760,
              "the trigger action must remain inside the page");
        });
  }

  @Test
  void aLongPipelineFailureHasACompactActionAndCompleteReadableDetails() {
    try (FakeBackends backends = new FakeBackends()) {
      String detail = "诊断原因与下一步 ".repeat(90);
      backends.airflow.on("GET /api/v2/dags", 500, "{\"detail\":\"" + detail + "\"}");
      context
          .profiles()
          .saveAndActivate(
              new Profile(
                  Profile.NEW, "测试", backends.engine.uri(), backends.airflow.uri(), "admin", false),
              new Profile.Secrets(
                  Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD)))
          .join();
      onFx(model::shown);
      FxTesting.waitUntil("the pipeline error arrives", () -> !model.dagProblem().get().isEmpty());
      onFx(
          () -> {
            root.applyCss();
            root.layout();
            String complete = model.dagProblem().get();
            assertTrue(complete.contains("诊断原因"));
            assertFalse(
                FxTesting.find(root, Label.class).stream()
                    .anyMatch(label -> complete.equals(label.getText())),
                "diagnostics must not fill the page");
            Button action =
                FxTesting.find(root, Button.class).stream()
                    .filter(button -> "流水线读取失败".equals(button.getText()))
                    .findFirst()
                    .orElseThrow();
            assertTrue(action.isFocusTraversable());
            assertTrue(action.getHeight() < 70);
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
            assertEquals(complete, model.dagProblem().get());
          });
      onFx(model::hidden);
    }
  }

  @Test
  void aLaneTellsUnknownRunsFromNone() {
    onFx(
        () -> {
          Dag dag = new Dag("a", "名称甲", false, "", null, List.of(), false, Optional.empty());
          Dag other = new Dag("b", "名称乙", false, "", null, List.of(), false, Optional.empty());
          model
              .dags()
              .setAll(new DagRow(dag, List.of(), false), new DagRow(other, List.of(), true));
          root.applyCss();
          root.layout();
          // Not connected, so the page lies under the empty state: read the labels themselves.
          List<String> texts =
              FxTesting.find(root, Label.class).stream().map(Label::getText).toList();
          assertTrue(texts.contains("运行未知"), "a failed read is not an empty history");
          assertTrue(texts.contains("还没有运行"));
          assertTrue(
              FxTesting.find(root, HBox.class).stream()
                  .filter(row -> row.getStyleClass().contains("lane"))
                  .allMatch(
                      row ->
                          row.getAccessibleText().startsWith("名称")
                              && row.getAccessibleRole() == AccessibleRole.BUTTON));
          // The same two controls stand in every row: each names the pipeline it changes.
          List<String> actions =
              FxTesting.find(root, javafx.scene.control.ButtonBase.class).stream()
                  .map(control -> String.valueOf(control.getAccessibleText()))
                  .toList();
          assertTrue(
              actions.containsAll(List.of("触发运行 名称甲", "触发运行 名称乙", "调度开关 名称甲", "调度开关 名称乙")),
              actions.toString());
        });
  }

  @Test
  void theDrawerNamesThePipelineAsItsLaneDoes() {
    onFx(
        () -> {
          model
              .dags()
              .setAll(
                  new DagRow(
                      new Dag(
                          "datacraft_spark_etl",
                          "销售汇总",
                          false,
                          "",
                          null,
                          List.of(),
                          false,
                          Optional.empty()),
                      List.of()));
          FxTesting.find((javafx.scene.Parent) root.getChildren().getFirst(), Button.class).stream()
              .filter(button -> "触发运行".equals(button.getText()))
              .findFirst()
              .orElseThrow()
              .fire();
          assertTrue(FxTesting.shows(drawer, "触发 销售汇总"));
        });
  }

  @Test
  void jsonStringEditsAndUnknownFieldsSurviveARoundTripThroughTheForm() {
    onFx(
        () -> {
          TextField input =
              FxTesting.find(drawer, Label.class).stream()
                  .filter(label -> "input".equals(label.getText()))
                  .map(label -> (TextField) label.getLabelFor())
                  .findFirst()
                  .orElseThrow();
          input.setText("original.csv");
          asJson.fire();
          assertEquals(
              "original.csv",
              model.parseConf(jsonText().getText()).value().orElseThrow().get("input"));
          String configuration = "{\"input\":\"新输入.csv\",\"unknown\":\"保留的值\"}";
          jsonText().setText(configuration);
          asJson.fire();
          assertFalse(asJson.isSelected());
          asJson.fire();
          assertEquals(
              model.parseConf(configuration).value(),
              model.parseConf(jsonText().getText()).value());
        });
  }

  @Test
  void valuesTheFormCannotRepresentStayInJsonWithoutChangingTheDraft() {
    onFx(
        () -> {
          asJson.fire();
          for (String value : List.of("42", "true", "null", "[]", "{}", "\"\"", "\"a\\nb\"")) {
            String configuration = "{\"unknown\":" + value + "}";
            TextArea text = jsonText();
            text.setText(configuration);
            asJson.fire();
            assertTrue(asJson.isSelected(), configuration);
            assertEquals(configuration, text.getText());
            assertTrue(errorContains("JSON"));
          }
        });
  }

  @Test
  void invalidJsonCannotBeSubmittedOrReplaceTheFormAndCanBeCorrected() {
    onFx(
        () -> {
          asJson.fire();
          for (String configuration : List.of("{", "[]", "{\"x\":\"a\",\"x\":\"b\"}", "{} {}")) {
            jsonText().setText(configuration);
            asJson.fire();
            assertTrue(asJson.isSelected(), configuration);
            assertEquals(configuration, jsonText().getText());
            button("触发运行").fire();
            assertFalse(button("触发运行").isDisabled());
            assertTrue(errorContains("JSON"));
          }
          jsonText().setText("{\"unknown\":\"fixed\"}");
          asJson.fire();
          assertFalse(asJson.isSelected());
          assertFalse(errorContains("JSON"));
          asJson.fire();
          assertEquals(
              "fixed", model.parseConf(jsonText().getText()).value().orElseThrow().get("unknown"));
        });
  }

  @Test
  void duplicateAndUnnamedParametersCannotBeConvertedOrSubmitted() {
    onFx(
        () -> {
          button("添加参数").fire();
          drawer.applyCss();
          TextField key =
              FxTesting.find(drawer, TextField.class).stream()
                  .filter(field -> "参数名".equals(field.getPromptText()))
                  .findFirst()
                  .orElseThrow();
          TextField value =
              FxTesting.find(drawer, TextField.class).stream()
                  .filter(field -> "值".equals(field.getPromptText()))
                  .findFirst()
                  .orElseThrow();
          key.setText(" input ");
          value.setText("another.csv");
          asJson.fire();
          assertFalse(asJson.isSelected());
          assertTrue(errorContains("重复"));
          button("触发运行").fire();
          assertFalse(button("触发运行").isDisabled());
          assertTrue(errorContains("重复"));
          key.setText("");
          asJson.fire();
          assertFalse(asJson.isSelected());
          assertTrue(errorContains("参数名称"));
          assertEquals("another.csv", value.getText());
        });
  }

  @Test
  void theGraphSheetFitsItsTasksAndMakesRoomForAScrollBarOnlyWhenThereIsOne() {
    for (int tasks : new int[] {2, 6}) {
      onFx(
          () -> {
            model.structure().setAll(chain(tasks));
            Controls.settleLayout(root);
          });
      onFx(
          () -> {
            Controls.settleLayout(root);
            ScrollPane scroll = (ScrollPane) root.lookup(".graph-scroll");
            double graph = scroll.getContent().getLayoutBounds().getHeight();
            boolean overflows =
                scroll.getContent().getLayoutBounds().getWidth() > scroll.getWidth();
            assertEquals(tasks == 6, overflows, tasks + " tasks");
            assertEquals(graph + (overflows ? 12 : 0), scroll.getHeight(), 0.5, tasks + " tasks");
          });
    }
  }

  private static List<Task> chain(int count) {
    return IntStream.range(0, count)
        .mapToObj(
            index ->
                new Task(
                    "task_" + index,
                    "task_" + index,
                    index + 1 < count ? List.of("task_" + (index + 1)) : List.<String>of(),
                    ""))
        .toList();
  }

  @Test
  void aPipelineOpenedBeforeTheListArrivesIsStillBroughtIntoView() {
    StringBuilder dags = new StringBuilder();
    for (int i = 0; i < 30; i++) {
      dags.append("{\"dag_id\":\"dag_").append(i).append("\"},");
    }
    dags.append("{\"dag_id\":\"datacraft_spark_etl\"}");
    CountDownLatch listed = new CountDownLatch(1);
    try (FakeBackends backends = new FakeBackends().withPipelines()) {
      backends.airflow.on(
          "GET /api/v2/dags",
          request -> {
            try {
              listed.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
            return StubServer.Answer.json(200, "{\"dags\":[" + dags + "],\"total_entries\":31}");
          });
      context
          .profiles()
          .saveAndActivate(
              new Profile(
                  Profile.NEW, "A", backends.engine.uri(), backends.airflow.uri(), "admin", true),
              new Profile.Secrets(
                  Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD)))
          .join();
      FxTesting.waitUntil("the connection is active", () -> model.connected().get());
      onFx(
          () -> {
            drawer.close();
            view.shown();
            view.select("datacraft_spark_etl");
          });
      onFx(() -> {}); // whatever select() left for later ran before there was a list
      listed.countDown();
      FxTesting.waitUntil("the lanes are listed", () -> model.dags().size() == 31);
      onFx(() -> {});
      ScrollPane page = onFx(() -> FxTesting.find(root, ScrollPane.class).getFirst());
      assertTrue(onFx(page::getVvalue) > 0, "the detail lies below thirty lanes");
      onFx(view::hidden);
    } finally {
      listed.countDown();
    }
  }

  @Test
  void withoutAnyRunNoFactsOfAnEarlierOneRemain() {
    try (FakeBackends backends = new FakeBackends().withPipelines()) {
      context
          .profiles()
          .saveAndActivate(
              new Profile(
                  Profile.NEW, "A", backends.engine.uri(), backends.airflow.uri(), "admin", true),
              new Profile.Secrets(
                  Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD)))
          .join();
      onFx(
          () -> {
            drawer.close();
            view.shown();
          });
      try {
        FxTesting.waitUntil("a run is selected", () -> model.selected().isPresent());
        backends.airflow.on(
            "GET /api/v2/dags/datacraft_engine_jobs/dagRuns",
            200,
            "{\"dag_runs\":[],\"total_entries\":0}");
        FxTesting.waitUntil(
            "the list is empty",
            () -> {
              model.refresh(); // one that meets a request on its way is dropped
              return model.runs().isEmpty();
            });
        onFx(
            () ->
                assertFalse(
                    FxTesting.find(root, Button.class).stream()
                        .anyMatch(
                            button ->
                                "运行时间详情".equals(button.getAccessibleText())
                                    && FxTesting.visible(button))));
      } finally {
        onFx(view::hidden);
      }
    }
  }
}
