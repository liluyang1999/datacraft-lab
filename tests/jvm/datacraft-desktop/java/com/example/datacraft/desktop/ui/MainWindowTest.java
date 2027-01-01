package com.example.datacraft.desktop.ui;

import static com.example.datacraft.desktop.ui.FxTesting.find;
import static com.example.datacraft.desktop.ui.FxTesting.onFx;
import static com.example.datacraft.desktop.ui.FxTesting.settle;
import static com.example.datacraft.desktop.ui.FxTesting.shows;
import static com.example.datacraft.desktop.ui.FxTesting.showsPrefix;
import static com.example.datacraft.desktop.ui.FxTesting.snapshot;
import static com.example.datacraft.desktop.ui.FxTesting.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.api.StubServer;
import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.app.BuildInfo;
import com.example.datacraft.desktop.app.Preferences;
import com.example.datacraft.desktop.service.FakeBackends;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.ui.component.LogPager;
import com.example.datacraft.desktop.ui.component.RunBars;
import com.example.datacraft.desktop.ui.component.RunMark;
import com.example.datacraft.desktop.ui.component.StatusRing;
import com.example.datacraft.desktop.ui.component.TaskGraph;
import com.example.datacraft.desktop.ui.component.TimeStrip;
import com.example.datacraft.desktop.ui.shell.Drawer;
import com.example.datacraft.desktop.ui.shell.MainWindow;
import com.example.datacraft.desktop.ui.shell.Navigator.Destination;
import com.example.datacraft.desktop.ui.shell.ViewTabs;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javafx.scene.AccessibleAttribute;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.robot.Robot;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The whole window against scripted backends: every view opens and shows live data, a job runs, the
 * trigger panel opens, both themes apply without CSS warnings, and the FX thread never stalls once
 * warm. Each view is saved as a PNG under target/ui-snapshots for review.
 */
class MainWindowTest {

  @TempDir Path home;
  private FakeBackends backends;
  private AppContext context;
  private Stage stage;
  private MainWindow window;

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @BeforeEach
  void open() {
    backends = new FakeBackends().withPipelines();
    context = AppContext.open(new AppPaths(home));
    // Snapshots are taken at rest: no fade or slide in progress.
    context.preferences().reducedMotion(true);
    context
        .profiles()
        .save(
            new Profile(
                Profile.NEW, "本机部署", backends.engine.uri(), backends.airflow.uri(), "admin", true),
            new Profile.Secrets(
                Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD)))
        .join();
    onFx(
        () -> {
          stage = new Stage();
          window = new MainWindow(context, stage, folder -> {});
          window.show();
        });
    context.monitor().start();
  }

  @AfterEach
  void close() {
    onFx(() -> stage.close());
    context.close();
    backends.close();
    FxTesting.assertHealthy();
  }

  /**
   * Turns motion on through the preference. Every preference write (the last view, on each
   * navigation) applies the preference again, so setting Motion directly would last one step.
   */
  private void parkPointerInClientArea() {
    // The physical pointer is shared with the desktop. Windows title-bar tooltips animate inside
    // GetMessage (CreateTooltipWindow -> AnimateWindow -> SleepEx), blocking the FX thread even
    // when no application work is queued. Make the input precondition repeatable without disabling
    // window decorations, accessibility, application animations, or the response-time budgets.
    onFx(
        () ->
            new Robot()
                .mouseMove(
                    stage.getX() + stage.getWidth() / 2, stage.getY() + stage.getHeight() / 2));
    settle();
  }

  private void motionOn() {
    context.preferences().reducedMotion(false);
    waitUntil("motion is on", () -> !Motion.reduced());
  }

  private Parent root() {
    return onFx(() -> stage.getScene().getRoot());
  }

  private Scene scene() {
    return onFx(() -> stage.getScene());
  }

  private void go(Destination destination) {
    onFx(() -> window.go(destination));
  }

  private Drawer openFirstTrigger() {
    Parent root = root();
    go(Destination.PIPELINES);
    waitUntil("the first DAG is loaded", () -> pickableRuns(root) == 12);
    onFx(
        () ->
            find(root, Button.class).stream()
                .filter(button -> "触发运行".equals(button.getText()))
                .findFirst()
                .orElseThrow()
                .fire());
    settle(); // ScrollPane's skin attaches the form to the scene during a real pulse.
    Drawer opened = onFx(() -> find(root, Drawer.class).getFirst());
    waitUntil("the local receipt is loaded", () -> shows(opened, "触发运行") || shows(opened, "核对运行"));
    return opened;
  }

  private static String accessibleName(Button button) {
    return button.getAccessibleText() == null ? "" : button.getAccessibleText();
  }

  private static void fireButton(Parent root, String text) {
    onFx(
        () ->
            find(root, Button.class).stream()
                .filter(b -> text.equals(b.getText()))
                .findFirst()
                .orElseThrow()
                .fire());
  }

  @Test
  void aLostReceiptSurvivesClosingThePanelAndRecheckingNeverPosts() {
    String runs = "/api/v2/dags/datacraft_engine_jobs/dagRuns";
    var issued = new java.util.concurrent.atomic.AtomicReference<String>();
    backends.airflow.on(
        "POST " + runs,
        request -> {
          issued.set(request.runId());
          backends.airflow.on("GET " + runs + "/" + request.runId(), 404, "{}");
          return StubServer.Answer.disconnect();
        });
    Drawer drawer = openFirstTrigger();
    fireButton(drawer, "触发运行");
    waitUntil("pending receipt", () -> shows(drawer, "核对运行") && shows(drawer, "另建运行"));
    assertTrue(onFx(() -> shows(drawer, "还没有查到这次运行。稍后再核对。")));
    settle();
    snapshot(scene(), "pending-trigger-light");
    onFx(drawer::close);
    settle();
    openFirstTrigger();
    assertTrue(onFx(() -> shows(drawer, "触发待确认") && !shows(drawer, "触发运行")));
    String read = "GET " + runs + "/" + issued.get();
    backends.airflow.on(read, 403, "{}");
    fireButton(drawer, "核对运行");
    waitUntil("forbidden read leaves pending", () -> shows(drawer, "核对运行"));
    backends.airflow.on(
        read,
        200,
        """
        {"dag_run_id":"%s","dag_id":"datacraft_engine_jobs","state":"queued",
         "run_type":"manual","run_after":"2026-10-27T10:00:00Z"}
        """
            .formatted(issued.get()));
    fireButton(drawer, "核对运行");
    waitUntil("the matching receipt closes the drawer", () -> !drawer.isOpen());
    assertEquals(
        1L,
        backends.airflow.requests().stream()
            .filter(r -> r.path().equals(runs) && r.method().equals("POST"))
            .count());
    assertEquals(
        3L,
        backends.airflow.requests().stream()
            .filter(r -> r.path().equals(runs + "/" + issued.get()))
            .count());
  }

  @Test
  void startingOverRequiresAnExplicitDecisionAndASeparateSubmit() {
    String runs = "/api/v2/dags/datacraft_engine_jobs/dagRuns";
    backends.airflow.on("POST " + runs, 409, "{}");
    Drawer drawer = openFirstTrigger();
    fireButton(drawer, "触发运行");
    waitUntil("first intent pending", () -> shows(drawer, "另建运行"));
    chooseNewRun(drawer, "取消");
    assertTrue(onFx(() -> shows(drawer, "核对运行")));
    chooseNewRun(drawer, "停止核对");
    waitUntil("a separate form", () -> shows(drawer, "触发运行"));
    assertEquals(
        1,
        backends.airflow.requests().stream()
            .filter(r -> r.path().equals(runs) && r.method().equals("POST"))
            .count());
    fireButton(drawer, "触发运行");
    waitUntil("new intent pending", () -> shows(drawer, "核对运行"));
    assertEquals(
        2,
        backends.airflow.requests().stream()
            .filter(r -> r.path().equals(runs) && r.method().equals("POST"))
            .map(StubServer.Request::runId)
            .distinct()
            .count());
  }

  private static void chooseNewRun(Drawer drawer, String choice) {
    onFx(
        () -> {
          var original = List.copyOf(Window.getWindows());
          var defaultAction = new java.util.concurrent.atomic.AtomicReference<String>();
          javafx.application.Platform.runLater(
              () -> {
                Window prompt =
                    Window.getWindows().stream()
                        .filter(w -> !original.contains(w))
                        .findFirst()
                        .orElseThrow();
                try {
                  var actions = find(prompt.getScene().getRoot(), Button.class);
                  defaultAction.set(
                      actions.stream()
                          .filter(Button::isDefaultButton)
                          .map(Button::getText)
                          .findFirst()
                          .orElse(""));
                  actions.stream()
                      .filter(b -> choice.equals(b.getText()))
                      .findFirst()
                      .orElseThrow()
                      .fire();
                } finally {
                  if (prompt.isShowing()) {
                    prompt.hide();
                  }
                }
              });
          find(drawer, Button.class).stream()
              .filter(b -> "另建运行".equals(b.getText()))
              .findFirst()
              .orElseThrow()
              .fire();
          assertEquals("取消", defaultAction.get());
        });
  }

  @Test
  void aRefusalThatArrivesAfterThePanelWasClosedIsStillReported() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    backends.airflow.on(
        "POST /api/v2/dags/datacraft_engine_jobs/dagRuns",
        request -> {
          entered.countDown();
          try {
            release.await(10, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return StubServer.Answer.json(422, "{}");
        });
    Drawer drawer = openFirstTrigger();
    try {
      fireButton(drawer, "触发运行");
      assertTrue(entered.await(10, TimeUnit.SECONDS), "the trigger request reached Airflow");
      onFx(drawer::close);
      release.countDown();
      Parent root = root();
      waitUntil(
          "the refusal is shown",
          () ->
              find(root, Label.class).stream()
                  .anyMatch(label -> label.getText().endsWith("未触发。Airflow 拒绝了请求。检查配置和参数。")));
    } finally {
      release.countDown();
    }
  }

  @Test
  void aRunOfAPausedPipelineSaysThatItWaitsForTheSchedule() {
    String dag = "datacraft_sftp_ingest"; // paused, as every pipeline is on a new deployment
    backends.airflow.on(
        "POST /api/v2/dags/" + dag + "/dagRuns",
        request ->
            StubServer.Answer.json(
                200,
                """
                {"dag_run_id":"%s","dag_id":"%s","state":"queued","run_type":"manual",
                 "run_after":"2026-10-27T10:00:00Z","conf":{},
                 "queued_at":"2026-10-27T10:00:00Z","start_date":null,
                 "end_date":null,"duration":null}
                """
                    .formatted(request.runId(), dag)));
    backends.airflow.on(
        "PATCH /api/v2/dags/" + dag,
        request -> {
          // From now on the list says what was asked for.
          backends.airflow.on(
              "GET /api/v2/dags",
              200,
              """
              {"total_entries":1,"dags":[{"dag_id":"%s","dag_display_name":"%s","is_paused":false,
               "description":null,"timetable_summary":null,"tags":[],"has_import_errors":false,
               "next_dagrun_run_after":null}]}
              """
                  .formatted(dag, dag));
          return StubServer.Answer.json(200, "{}");
        });
    Parent root = root();
    go(Destination.PIPELINES);
    waitUntil("the first DAG is loaded", () -> pickableRuns(root) == 12);
    Drawer drawer = onFx(() -> find(root, Drawer.class).getFirst());
    openTrigger(root, dag);
    waitUntil("the receipt is read", () -> shows(drawer, "触发运行"));
    assertTrue(onFx(() -> shows(drawer, "调度已暂停，恢复后才会运行")));
    snapshot(scene(), "trigger-paused-light");
    fireButton(drawer, "触发运行");
    waitUntil("the run is accepted", () -> shows(root, dag + "：已排队，恢复调度后才会运行。"));

    openTrigger(root, dag);
    waitUntil("the receipt is read again", () -> shows(drawer, "触发运行"));
    fireButton(drawer, "恢复调度");
    waitUntil("nothing holds the run back", () -> !shows(drawer, "调度已暂停，恢复后才会运行"));
    fireButton(drawer, "触发运行");
    waitUntil("the run is confirmed", () -> shows(root, "已确认触发 " + dag));
  }

  private void openTrigger(Parent root, String dag) {
    onFx(
        () ->
            find(root, Button.class).stream()
                .filter(button -> accessibleName(button).equals("触发运行 " + dag))
                .filter(FxTesting::visible)
                .findFirst()
                .orElseThrow()
                .fire());
    settle();
  }

  @Test
  void aLateTriggerResponseCannotCloseThePanelThatReplacedItsForm() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    backends.airflow.on(
        "POST /api/v2/dags/datacraft_engine_jobs/dagRuns",
        request -> {
          entered.countDown();
          try {
            if (!release.await(10, TimeUnit.SECONDS)) {
              return StubServer.Answer.json(504, "{}");
            }
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return StubServer.Answer.json(503, "{}");
          }
          return StubServer.Answer.json(
              200,
              """
              {"dag_run_id":"%s","dag_id":"datacraft_engine_jobs",
               "state":"queued","run_type":"manual","run_after":"2026-10-27T10:00:00Z",
               "conf":{},"queued_at":"2026-10-27T10:00:00Z","start_date":null,
               "end_date":null,"duration":null}
              """
                  .formatted(request.runId()));
        });
    Drawer drawer = openFirstTrigger();
    Button submit =
        onFx(
            () ->
                find(drawer, Button.class).stream()
                    .filter(button -> "触发运行".equals(button.getText()))
                    .findFirst()
                    .orElseThrow());
    try {
      onFx(submit::fire);
      assertTrue(entered.await(10, TimeUnit.SECONDS), "the trigger request reached Airflow");
      onFx(() -> drawer.open("新的面板", new Label("新的内容"), () -> {}));
      release.countDown();
      waitUntil("the original response was handled", () -> !submit.isDisabled());
      assertTrue(onFx(() -> drawer.isOpen() && shows(drawer, "新的内容")));
    } finally {
      release.countDown();
    }
  }

  @Test
  void reopeningADrawerDuringItsExitKeepsTheNewContentAndReleasesTheOldOnce() {
    motionOn();
    Parent root = root();
    Drawer drawer = onFx(() -> find(root, Drawer.class).getFirst());
    AtomicInteger oldClosed = new AtomicInteger();
    AtomicInteger newClosed = new AtomicInteger();
    Label replacement = onFx(() -> new Label("新的内容"));
    onFx(
        () -> {
          drawer.open("原来的面板", new Label("原来的内容"), oldClosed::incrementAndGet);
          drawer.close();
          drawer.open("新的面板", replacement, newClosed::incrementAndGet);
        });
    Parent panel = onFx(replacement::getParent);
    settle();
    waitUntil("the entrance animation finished", () -> Math.abs(panel.getTranslateX()) < 0.1);
    assertTrue(onFx(() -> drawer.isOpen() && shows(drawer, "新的内容")));
    assertEquals(1, oldClosed.get());
    assertEquals(0, newClosed.get());
  }

  @Test
  void changingConnectionClosesThePreviousTriggerForm() {
    Drawer drawer = openFirstTrigger();
    Parent root = root();
    context.session().clear();
    waitUntil("the connection is cleared", () -> shows(root, "先连接你的 Airflow"));
    assertFalse(onFx(drawer::isOpen));
  }

  @Test
  void monitorKeepsLargeCountersCompactAndOpensTheirExactValues() {
    backends.engine.on(
        "GET /status",
        200,
        """
        {"startedAt":"2026-11-20T07:00:00Z","uptimeMillis":1,"jobs":7,"maxConcurrentRuns":4,
         "runs":{"active":0,"started":987654321012345,"succeeded":987654321012345,
                 "failed":0,"rejected":0},"activeRuns":[]}
        """);
    Parent root = root();
    go(Destination.MONITOR);
    waitUntil("the monitor shows compact counters", () -> shows(root, "9.88e+14"));
    onFx(
        () -> {
          List<Window> existing = List.copyOf(Window.getWindows());
          find(root, Button.class).stream()
              .filter(button -> "引擎运行详情".equals(button.getAccessibleText()))
              .findFirst()
              .orElseThrow()
              .fire();
          List<Window> opened =
              Window.getWindows().stream()
                  .filter(candidate -> !existing.contains(candidate))
                  .toList();
          try {
            assertEquals(1, opened.size());
            TextArea detail =
                find(opened.getFirst().getScene().getRoot(), TextArea.class).getFirst();
            assertTrue(detail.getText().contains("987654321012345"));
            assertFalse(detail.isEditable());
          } finally {
            opened.forEach(Window::hide);
          }
        });
  }

  @Test
  void theNativeMonitorOnlyShowsEmptySuccessWhenEveryRelevantPageIsComplete() {
    String pools = "GET /api/v2/pools";
    String errors = "GET /api/v2/importErrors";
    backends.airflow.on(pools, 200, "{\"pools\":[],\"total_entries\":1}");
    backends.airflow.on(errors, 200, "{\"import_errors\":[]}");
    Parent root = root();
    go(Destination.MONITOR);
    waitUntil(
        "both sections flag partial coverage",
        () -> showsPrefix(root, "仅部分资源池") && showsPrefix(root, "仅部分文件"));
    onFx(
        () -> {
          assertFalse(shows(root, "全部可解析"));
          assertFalse(shows(root, "没有资源池"));
          assertFalse(shows(root, "一切正常"));
        });
    backends.airflow.on(errors, 503, "{}");
    backends.airflow.on(pools, 200, "{\"pools\":[],\"total_entries\":0}");
    refreshView(root);
    waitUntil(
        "pool recovery independent of failed import errors",
        () -> shows(root, "没有资源池") && showsPrefix(root, "导入错误未更新"));
    onFx(() -> assertFalse(shows(root, "全部可解析")));
    backends.airflow.on(errors, 200, "{\"import_errors\":[],\"total_entries\":0}");
    refreshView(root);
    waitUntil("no errors confirmed", () -> shows(root, "全部可解析") && shows(root, "一切正常"));
  }

  @Test
  void anEngineThatNeverAnsweredLeavesNoBlankSheet() {
    var nowhere = java.net.URI.create("http://127.0.0.1:1");
    context
        .profiles()
        .saveAndActivate(
            new Profile(Profile.NEW, "引擎停机", nowhere, backends.airflow.uri(), "admin", true),
            new Profile.Secrets(
                Optional.of(FakeBackends.TOKEN), Optional.of(FakeBackends.PASSWORD)))
        .join();
    Parent root = root();
    go(Destination.MONITOR);
    waitUntil("the problem is named", () -> showsPrefix(root, "引擎状态未更新"));
    onFx(
        () -> {
          assertTrue(shows(root, "暂无数据"));
          assertFalse(shows(root, "正在读取"));
        });
  }

  @Test
  void windowIconsUseBytePixelsAcceptedByTheNativeStage() {
    onFx(
        () -> {
          window.finishFrame();
          var icons = stage.getIcons();
          assertTrue(icons.stream().anyMatch(image -> image.getWidth() == 32));
          assertTrue(icons.stream().anyMatch(image -> image.getWidth() == 128));
          for (var image : icons) {
            var pixels = image.getPixelReader();
            assertEquals(
                javafx.scene.image.PixelFormat.Type.BYTE_BGRA_PRE,
                pixels.getPixelFormat().getType());
            assertEquals(0, pixels.getArgb(0, 0));
            assertEquals(
                255,
                pixels.getArgb((int) image.getWidth() / 2, (int) image.getHeight() / 2) >>> 24);
          }
        });
  }

  @Test
  void anOldHeartbeatCannotGiveTheMonitorAnAllClear() {
    backends.airflow.on(
        "GET /api/v2/monitor/health",
        200,
        """
        {"metadatabase":{"status":"healthy"},
         "scheduler":{"status":"healthy","latest_scheduler_heartbeat":"2000-01-01T00:00:00Z"},
         "triggerer":{"status":"healthy","latest_triggerer_heartbeat":"2000-01-01T00:00:00Z"}}
        """);
    Parent root = root();
    go(Destination.MONITOR);
    context.monitor().refresh();
    waitUntil("stale heartbeat", () -> shows(root, "心跳过期") && !shows(root, "一切正常"));
    backends.healthyAirflow();
    context.monitor().refresh();
    waitUntil("heartbeat recovers", () -> !shows(root, "心跳过期") && shows(root, "一切正常"));
  }

  @Test
  void humanWaitIsVisibleEvenWithHealthyBackends() {
    backends.airflow.on(
        "GET /api/v2/dags/~/dagRuns/~/taskInstances",
        request ->
            StubServer.Answer.json(
                200,
                request.query().contains("state=awaiting_input")
                    ? FakeBackends.activeTaskPage(1, "1")
                        .replace("\"queued\"", "\"awaiting_input\"")
                    : FakeBackends.activeTaskPage(0, "0")));
    Parent root = root();
    go(Destination.MONITOR);
    waitUntil(
        "a visible human wait is not all clear",
        () -> shows(root, "1 个任务等待人工输入") && shows(root, "等待输入") && !shows(root, "一切正常"));
    snapshot(scene(), "monitor-human-light");
  }

  @Test
  void queuedTimeAndActualStartAreDistinctAndDetailsAreKeyboardAccessible() {
    String runs = "GET /api/v2/dags/datacraft_engine_jobs/dagRuns";
    String queued =
        """
        {"dag_runs":[{"dag_id":"datacraft_engine_jobs","dag_run_id":"time-check","state":"queued",
        "run_type":"manual","run_after":"2031-12-31T23:59:00.125Z","start_date":null}],"total_entries":1}
        """;
    backends.airflow.on(runs, 200, queued);
    Parent root = root();
    go(Destination.PIPELINES);
    waitUntil("queued run", () -> shows(root, "time-check") || pickableRuns(root) == 1);
    assertTrue(onFx(() -> shows(root, "未开始")), "run_after is not a start date");
    assertTimeDetail(root, "实际开始  未开始");
    backends.airflow.on(
        runs,
        200,
        queued.replace("queued", "running").replace("null", "\"2032-01-01T00:02:00.567Z\""));
    refreshView(root);
    waitUntil("actual start is visible", () -> showsPrefix(root, "开始 "));
    assertTimeDetail(root, "2032-01-01T00:02:00.567Z");
  }

  private static void assertTimeDetail(Parent root, String expected) {
    onFx(
        () -> {
          Button time =
              find(root, Button.class).stream()
                  .filter(b -> "运行时间详情".equals(b.getAccessibleText()))
                  .findFirst()
                  .orElseThrow();
          assertTrue(time.isFocusTraversable());
          var existing = List.copyOf(Window.getWindows());
          time.fire();
          var opened =
              Window.getWindows().stream()
                  .filter(w -> !existing.contains(w))
                  .findFirst()
                  .orElseThrow();
          try {
            var area = find(opened.getScene().getRoot(), TextArea.class).getFirst();
            String text = area.getText();
            assertFalse(area.isEditable());
            assertTrue(text.contains(expected), text);
            assertTrue(text.contains("最早调度") && text.contains("2031-12-31T23:59:00.125Z"));
            assertTrue(
                text.contains("UTC") && text.contains(java.time.ZoneId.systemDefault().getId()));
            assertTrue(text.contains("time-check"));
          } finally {
            opened.hide();
          }
        });
  }

  @Test
  void focusedMappedCardIdentifiesTheCurrentLogAcrossPolls() {
    onFx(
        () -> {
          stage.setMinWidth(800);
          stage.setMinHeight(560);
          stage.setWidth(853);
          stage.setHeight(560);
        });
    String runs = "/api/v2/dags/datacraft_engine_jobs/dagRuns";
    String tasks = runs + "/mapped/taskInstances";
    backends.airflow.on(
        "GET " + runs,
        200,
        """
        {"dag_runs":[{"dag_id":"datacraft_engine_jobs","dag_run_id":"mapped",
          "state":"running","run_type":"manual","run_after":"2026-12-17T00:00:00Z"}],"total_entries":1}
        """);
    var changed = new java.util.concurrent.atomic.AtomicBoolean();
    backends.airflow.on(
        "GET " + tasks,
        request -> {
          int index = request.query().contains("offset=1") ? 1 : 0;
          String state =
              changed.get()
                  ? (index == 0 ? "success" : "failed")
                  : (index == 0 ? "failed" : "running");
          return StubServer.Answer.json(
              200,
              """
          {"task_instances":[{"dag_id":"datacraft_engine_jobs","dag_run_id":"mapped","task_id":"load",
           "map_index":%d,"state":"%s","try_number":%d,"max_tries":2}],"total_entries":2}
          """
                  .formatted(index, state, index + 1));
        });
    backends.airflow.on("GET " + tasks + "/load/logs/2", 200, "{\"content\":[\"second\"]}");
    Parent root = root();
    go(Destination.PIPELINES);
    waitUntil("first aggregate", () -> shows(root, "失败 1 / 2"));
    Parent focused = onFx(() -> (Parent) card(root, "load").orElseThrow());
    onFx(focused::requestFocus);
    waitUntil("keyboard focus", () -> focused.getScene().getFocusOwner() == focused);
    assertCardInView(focused);
    boolean first = onFx(() -> shows(focused, "映射 0 · 第 1 次"));
    changed.set(true);
    refreshView(root);
    waitUntil(
        "new representative",
        () -> focused.getAccessibleText().contains("映射 1") && shows(focused, "失败 1 / 2"));
    assertTrue(
        onFx(
            () ->
                focused == card(root, "load").orElseThrow()
                    && focused.getScene().getFocusOwner() == focused));
    boolean second = onFx(() -> shows(focused, "映射 1 · 第 2 次"));
    assertCardInView(focused);
    snapshot(scene(), "focused-mapped-light");
    onFx(() -> focused.fireEvent(key(javafx.scene.input.KeyCode.ENTER)));
    waitUntil("current log", () -> shows(root, "load 的日志 · 映射 1 · 第 2 次") && shows(root, "1 行"));
    var reads =
        backends.airflow.requests().stream().filter(r -> r.path().contains("/load/logs/")).toList();
    assertEquals(1, reads.size());
    assertEquals(tasks + "/load/logs/2", reads.getFirst().path());
    assertTrue(reads.getFirst().query().contains("map_index=1"));
    assertTrue(first && second, "visible target before=" + first + ", after=" + second);
    backends.airflow.on("GET " + tasks, 503, "{}");
    refreshView(root);
    waitUntil(
        "a stale page cannot keep a readable log",
        () -> !find(root, Drawer.class).getFirst().isOpen() && !focused.isFocusTraversable());
    onFx(() -> focused.fireEvent(key(javafx.scene.input.KeyCode.ENTER)));
    assertFalse(onFx(() -> find(root, Drawer.class).getFirst().isOpen()));
  }

  private static void assertCardInView(Parent card) {
    settle();
    onFx(
        () -> {
          var bounds = card.localToScene(card.getLayoutBounds());
          int ancestors = 0;
          for (Parent node = card.getParent(); node != null; node = node.getParent()) {
            if (node instanceof javafx.scene.control.ScrollPane scroll) {
              var viewport = scroll.lookup(".viewport");
              var clip = viewport.localToScene(viewport.getLayoutBounds());
              assertTrue(clip.contains(bounds), "focused card " + bounds + " outside " + clip);
              ancestors++;
            }
          }
          assertEquals(2, ancestors);
        });
  }

  @Test
  void aMappedFailureOpensItsExactLogAndAccessLossClosesIt() {
    String dag = "datacraft_engine_jobs";
    backends.structure(dag, "start", "extract", "validate", "transform", "stage", "commit", "load");
    String runs = "/api/v2/dags/" + dag + "/dagRuns";
    String tasks = runs + "/mapped/taskInstances";
    backends.airflow.on(
        "GET " + runs,
        200,
        """
        {"dag_runs":[{"dag_id":"datacraft_engine_jobs","dag_run_id":"mapped",
                      "state":"failed","run_type":"manual","run_after":"2026-12-17T00:00:00Z"}],
         "total_entries":1}
        """);
    backends.airflow.on(
        "GET " + tasks,
        request -> {
          boolean second = request.query().contains("offset=100");
          return StubServer.Answer.json(
              200,
              FakeBackends.mappedPage(dag, "mapped", second ? 100 : 0, second ? 1 : 100, "101"));
        });
    backends.airflow.on(
        "GET " + tasks + "/load/logs/2",
        request ->
            request.query().contains("map_index=100")
                ? StubServer.Answer.json(200, "{\"content\":[\"mapped log\"]}")
                : StubServer.Answer.json(404, "{}"));
    Parent root = root();
    go(Destination.PIPELINES);
    waitUntil(
        "the 101st instance determines the mapped card",
        () ->
            shows(root, "可见实例  101")
                && shows(root, "失败 1 / 101")
                && cardIs(root, "load", "failed"));
    Parent current = onFx(() -> (Parent) card(root, "load").orElseThrow());
    onFx(current::requestFocus);
    waitUntil("rightmost task focused", () -> current.getScene().getFocusOwner() == current);
    assertCardInView(current);
    snapshot(scene(), "pipelines-mapped-light");
    onFx(() -> current.fireEvent(key(javafx.scene.input.KeyCode.ENTER)));
    waitUntil(
        "the mapped log belongs to the right attempt",
        () -> shows(root, "load 的日志 · 映射 100 · 第 2 次") && shows(root, "1 行"));
    backends.airflow.on("GET " + tasks, 403, "{}");
    refreshView(root);
    waitUntil(
        "access loss clears the task and its drawer",
        () ->
            shows(root, "暂无数据")
                && card(root, "load").isEmpty()
                && !find(root, Drawer.class).getFirst().isOpen());
  }

  @Test
  void theNativeMonitorShowsPartialCoverageThenFailureThenRecovery() {
    String route = "GET /api/v2/dags/~/dagRuns/~/taskInstances";
    backends.airflow.on(route, 200, FakeBackends.activeTaskPage(50, "51"));
    Parent root = root();
    go(Destination.MONITOR);
    waitUntil("coverage is visible", () -> shows(root, "50 / 51") && shows(root, "仅部分任务"));
    onFx(
        () -> {
          assertFalse(shows(root, "一切正常"));
          assertTrue(
              find(root, Label.class).stream()
                  .anyMatch(
                      label ->
                          label.isVisible()
                              && label.getTooltip() != null
                              && label.getTooltip().getText().contains("当前账号可见")
                              && label.getText().matches("\\d{2}:\\d{2}(:\\d{2})?")),
              "the check time is on the page and its scope is one hover away");
        });
    snapshot(scene(), "monitor-partial-light");

    backends.airflow.on(route, 503, "{}");
    refreshView(root);
    waitUntil(
        "the last page remains with a failure warning",
        () -> shows(root, "50 / 51") && showsPrefix(root, "任务未更新"));
    onFx(() -> assertFalse(shows(root, "一切正常")));

    backends.airflow.on(route, 200, FakeBackends.activeTaskPage(49, "49"));
    refreshView(root);
    waitUntil("the complete response recovers", () -> shows(root, "49") && shows(root, "一切正常"));
    onFx(() -> assertFalse(shows(root, "50 / 51")));
  }

  private static void refreshView(Parent root) {
    onFx(
        () ->
            find(root, Button.class).stream()
                .filter(button -> "刷新（Ctrl+R）".equals(button.getAccessibleText()))
                .findFirst()
                .orElseThrow()
                .fire());
  }

  @Test
  void everyViewShowsLiveDataInBothThemes() {
    // The same compiled styles must be present in tests and the packaged app, without a text
    // fallback.
    for (String name : List.of("base", "light", "dark")) {
      assertNotNull(
          MainWindow.class.getResource("/com/example/datacraft/desktop/theme/" + name + ".bss"));
    }
    Parent root = root();
    waitUntil("both backends are up", () -> bothUp(root));

    go(Destination.OVERVIEW);
    waitUntil(
        "the overview lists the DAGs",
        () -> shows(root, "datacraft_spark_etl") && shows(root, "datacraft_engine_jobs"));
    // 14 successes and 3 failures among the finished runs on screen.
    waitUntil("the donut shows the success share", () -> shows(root, "82%"));
    waitUntil(
        "the recent runs are dots on the time line, the newest three named below it",
        () ->
            find(root, TimeStrip.class).stream().anyMatch(strip -> strip.count() == 8)
                && find(root, javafx.scene.layout.HBox.class).stream()
                        .filter(row -> row.getStyleClass().contains("recent-row"))
                        .count()
                    == 3);
    waitUntil(
        "each lane draws its runs as bars",
        () ->
            find(root, RunBars.class).stream()
                .map(RunBars::count)
                .sorted()
                .toList()
                .equals(List.of(0, 6, 10)));
    settle();
    snapshot(scene(), "overview-light");

    go(Destination.JOBS);
    waitUntil("the job list is loaded", () -> shows(root, "csv-profile"));
    onFx(
        () -> {
          TextField input =
              find(root, TextField.class).stream()
                  .filter(
                      field ->
                          field.queryAccessibleAttribute(AccessibleAttribute.LABELED_BY)
                                  instanceof Label label
                              && "input".equals(label.getText()))
                  .findFirst()
                  .orElseThrow();
          input.setText("/opt/datacraft/data/input.csv");
          TextField limit =
              find(root, TextField.class).stream()
                  .filter(
                      field ->
                          field.queryAccessibleAttribute(AccessibleAttribute.LABELED_BY)
                                  instanceof Label label
                              && "maxBytes".equals(label.getText()))
                  .findFirst()
                  .orElseThrow();
          assertEquals("默认 64 MiB", limit.getPromptText());
          assertTrue(limit.getTooltip().getText().contains("67108864"));
          assertTrue(limit.getText().isEmpty());
        });
    Button run =
        onFx(
            () ->
                find(root, Button.class).stream()
                    .filter(b -> "运行作业".equals(b.getText()))
                    .findFirst()
                    .orElseThrow());
    waitUntil("the run button is enabled", () -> !run.isDisabled());
    onFx(run::fire);
    waitUntil("the result is shown", () -> shows(root, "结果详情"));
    onFx(
        () ->
            assertFalse(
                shows(root, "Profiled 12,480 rows in 6 columns"),
                "after a success the figures say what the sentence would repeat"));
    waitUntil(
        "the outcome is a success mark with the metrics as figures",
        () ->
            find(root, RunMark.class).stream().anyMatch(mark -> "success".equals(mark.tone()))
                && shows(root, "12,480")
                && shows(root, "1.8 MiB"));
    onFx(
        () -> {
          List<Window> existing = List.copyOf(Window.getWindows());
          button(root, "结果详情").fire();
          List<Window> opened =
              Window.getWindows().stream()
                  .filter(candidate -> !existing.contains(candidate))
                  .toList();
          try {
            assertEquals(1, opened.size());
            TextArea detail =
                find(opened.getFirst().getScene().getRoot(), TextArea.class).getFirst();
            assertTrue(detail.getText().startsWith("Profiled 12,480 rows in 6 columns"));
            assertTrue(detail.getText().contains("rows = 12480"));
            assertFalse(detail.isEditable());
          } finally {
            opened.forEach(Window::hide);
          }
        });
    waitUntil(
        "the run is a bar of the recent runs",
        () ->
            find(root, RunBars.class).stream()
                .anyMatch(
                    bars ->
                        bars.count() == 1
                            && bars.segments().getFirst().tone()
                                == com.example.datacraft.desktop.api.RunTone.SUCCESS));
    settle();
    snapshot(scene(), "jobs-light");

    go(Destination.PIPELINES);
    waitUntil("the runs of the first DAG are bars to pick from", () -> pickableRuns(root) == 12);
    waitUntil(
        "its newest run is drawn as the DAG",
        () ->
            find(root, TaskGraph.class).stream()
                .anyMatch(
                    graph -> graph.taskIds().equals(List.of("noop", "echo", "spark_version"))));
    settle();
    snapshot(scene(), "pipelines-light");

    go(Destination.MONITOR);
    waitUntil(
        "the live monitor is healthy", () -> shows(root, "default_pool") && shows(root, "一切正常"));
    settle();
    snapshot(scene(), "monitor-light");

    go(Destination.ACTIVITY);
    waitUntil("the activity lists the run", () -> shows(root, "作业 csv-profile 运行成功"));
    settle();
    snapshot(scene(), "activity-light");

    go(Destination.SETTINGS);
    waitUntil(
        "the profile form is filled",
        () -> find(root, TextField.class).stream().anyMatch(f -> "本机部署".equals(f.getText())));
    settle();
    waitUntil("About shows the connected engine version", () -> shows(root, "1.4.2"));
    onFx(() -> assertBuildIdentity(root));
    snapshot(scene(), "settings-light");

    Scene scene = scene();
    context.preferences().theme(Preferences.Theme.DARK);
    waitUntil(
        "the dark theme is applied",
        () ->
            scene
                .getRoot()
                .getPseudoClassStates()
                .contains(javafx.css.PseudoClass.getPseudoClass("dark")));
    for (Destination destination :
        List.of(
            Destination.OVERVIEW,
            Destination.JOBS,
            Destination.PIPELINES,
            Destination.MONITOR,
            Destination.ACTIVITY,
            Destination.SETTINGS)) {
      go(destination);
      settle();
      snapshot(scene(), destination.id() + "-dark");
    }
    assertEquals(List.of(), FxTesting.javafxWarnings(), "JavaFX logged warnings (CSS or layout)");
  }

  /** The icon and the name stand in the window's frame and nowhere else; the page has versions. */
  private void assertBuildIdentity(Parent root) {
    assertEquals(BuildInfo.PRODUCT, stage.getTitle());
    assertEquals(
        List.of(),
        find(root, Label.class).stream()
            .map(Label::getText)
            .filter(text -> text != null && text.contains(BuildInfo.PRODUCT))
            .toList(),
        "the name is not repeated inside the window");
    assertEquals(
        0,
        find(root, javafx.scene.image.ImageView.class).size(),
        "the icon is not repeated inside the window");
    assertTrue(shows(root, BuildInfo.version()), "the settings show this build's version");
    assertTrue(shows(root, "1.4.2"), "the settings show the engine's own version");
  }

  private static javafx.scene.input.MouseEvent click() {
    return new javafx.scene.input.MouseEvent(
        javafx.scene.input.MouseEvent.MOUSE_CLICKED,
        0,
        0,
        0,
        0,
        javafx.scene.input.MouseButton.PRIMARY,
        1,
        false,
        false,
        false,
        false,
        true,
        false,
        false,
        true,
        false,
        true,
        null);
  }

  /** Lists below each other read as one table: their names, marks and actions share columns. */
  @Test
  void rowsOfAPageShareTheirColumns() {
    Parent root = root();
    waitUntil(
        "the overview lists pipelines and recent runs",
        () ->
            root.lookupAll(".lane").size() == 3 && !root.lookupAll(".recent-row .name").isEmpty());
    settle();
    onFx(
        () -> {
          assertEquals(1, leftEdges(root, ".lane .name", ".recent-row .name").size());
          assertEquals(1, leftEdges(root, ".lane .status-ring", ".recent-row .status-ring").size());
          // The time line ends where the play buttons end: on the sheet's inner edge.
          double edge = rightEdge(root.lookup(".time-strip"));
          for (Node play : root.lookupAll(".lane .icon-button .icon")) {
            assertEquals(edge, rightEdge(play), 4, "a play button");
          }
        });

    go(Destination.MONITOR);
    waitUntil(
        "the monitor lists tasks and pools",
        () -> shows(root, "default_pool") && shows(root, "一切正常") && shows(root, "csv_to_parquet"));
    settle();
    onFx(
        () ->
            assertEquals(
                1,
                Stream.of("一切正常", "default_pool", "datacraft_spark_etl")
                    .map(name -> Math.round(leftEdge(shown(root, name))))
                    .distinct()
                    .count(),
                "what each row names begins on one line"));
  }

  private static Set<Long> leftEdges(Parent root, String... selectors) {
    return Stream.of(selectors)
        .flatMap(selector -> root.lookupAll(selector).stream())
        .filter(FxTesting::visible)
        .map(node -> Math.round(leftEdge(node)))
        .collect(Collectors.toSet());
  }

  private static double leftEdge(Node node) {
    return node.localToScene(node.getLayoutBounds()).getMinX();
  }

  private static double rightEdge(Node node) {
    return node.localToScene(node.getLayoutBounds()).getMaxX();
  }

  private static Label shown(Parent root, String text) {
    return find(root, Label.class).stream()
        .filter(label -> text.equals(label.getText()) && FxTesting.visible(label))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void pipelineActionsRemainVisibleAtTheMinimumWindowWidth() {
    Parent root = root();
    onFx(
        () -> {
          stage.setWidth(stage.getMinWidth());
          stage.setHeight(stage.getMinHeight());
        });
    for (Destination destination : List.of(Destination.PIPELINES, Destination.OVERVIEW)) {
      go(destination);
      waitUntil("the DAGs are listed", () -> shows(root, "datacraft_spark_etl"));
      settle();
      snapshot(scene(), destination.id() + "-minimum-light");
      onFx(
          () -> {
            var actions =
                find(root, Button.class).stream()
                    .filter(button -> accessibleName(button).startsWith("触发运行 "))
                    .filter(FxTesting::visible)
                    .toList();
            assertEquals(3, actions.size());
            for (Button action : actions) {
              var bounds = action.localToScene(action.getBoundsInLocal());
              assertTrue(
                  bounds.getMaxX() <= stage.getScene().getWidth(),
                  "a pipeline action lies outside the window: " + bounds);
            }
            var page =
                find(root, javafx.scene.control.ScrollPane.class).stream()
                    .filter(scroll -> scroll.getContent().getStyleClass().contains("view-content"))
                    .filter(FxTesting::visible)
                    .findFirst()
                    .orElseThrow();
            assertTrue(
                page.getContent().getLayoutBounds().getWidth()
                    <= page.getViewportBounds().getWidth() + 1,
                destination + " should fit without horizontal scrolling");
          });
    }
  }

  private static boolean bothUp(Parent root) {
    return find(root, StatusRing.class).stream()
            .filter(ring -> "success".equals(ring.tone()))
            .count()
        >= 2;
  }

  /** The run bars of the selected DAG, the ones a click picks from, if they are on screen. */
  private static java.util.Optional<RunBars> selectableBars(Parent root) {
    return find(root, RunBars.class).stream()
        .filter(bars -> bars.getStyleClass().contains("selectable") && FxTesting.visible(bars))
        .findFirst();
  }

  private static int pickableRuns(Parent root) {
    return selectableBars(root).map(RunBars::count).orElse(-1);
  }

  /** The card of a task in the graph; its user data is the task instance it shows. */
  private static java.util.Optional<javafx.scene.Node> card(Parent root, String taskId) {
    return find(root, javafx.scene.layout.HBox.class).stream()
        .filter(
            node ->
                node.getStyleClass().contains("task-card")
                    && node.getUserData()
                        instanceof com.example.datacraft.desktop.api.AirflowModels.TaskInstance task
                    && task.taskId().equals(taskId))
        .<javafx.scene.Node>map(node -> node)
        .findFirst();
  }

  private static boolean cardIs(Parent root, String taskId, String tone) {
    return card(root, taskId).map(node -> node.getStyleClass().contains(tone)).orElse(false);
  }

  /** A primary click at a point of a node, given in the node's own coordinates. */
  private static javafx.scene.input.MouseEvent clickAt(javafx.scene.Node node, double x, double y) {
    javafx.geometry.Point2D scene = node.localToScene(x, y);
    return new javafx.scene.input.MouseEvent(
        javafx.scene.input.MouseEvent.MOUSE_CLICKED,
        scene.getX(),
        scene.getY(),
        scene.getX(),
        scene.getY(),
        javafx.scene.input.MouseButton.PRIMARY,
        1,
        false,
        false,
        false,
        false,
        true,
        false,
        false,
        true,
        false,
        true,
        null);
  }

  @Test
  void theOverviewsPlayButtonOpensTheTriggerPanelAndABarPicksTheRunTheGraphShows() {
    Parent root = root();
    go(Destination.OVERVIEW);
    waitUntil("the overview lists the DAGs", () -> shows(root, "datacraft_spark_etl"));
    onFx(
        () ->
            find(root, javafx.scene.layout.HBox.class).stream()
                .filter(
                    row ->
                        row.getStyleClass().contains("lane")
                            && row.getUserData()
                                instanceof com.example.datacraft.desktop.viewmodel.DagRow dag
                            && dag.dagId().equals("datacraft_spark_etl"))
                .findFirst()
                .flatMap(
                    lane ->
                        find(lane, Button.class).stream()
                            .filter(button -> accessibleName(button).startsWith("触发运行 "))
                            .findFirst())
                .orElseThrow()
                .fire());
    waitUntil(
        "the pipelines view opened the spark ETL trigger panel",
        () -> shows(root, "触发 datacraft_spark_etl") && shows(root, "encoding"));
    onFx(() -> window.go(Destination.PIPELINES)); // closes the panel
    waitUntil("the spark ETL runs are bars", () -> pickableRuns(root) == 6);
    waitUntil("the running run is drawn", () -> cardIs(root, "row_count", "running"));
    // The second bar from the right is the failed run before it.
    RunBars bars = onFx(() -> selectableBars(root).orElseThrow());
    onFx(() -> bars.fireEvent(clickAt(bars, 23 * (12 + 4) + 6, 40)));
    waitUntil(
        "the failed run is drawn instead",
        () -> cardIs(root, "row_count", "failed") && cardIs(root, "csv_to_parquet", "success"));
    assertEquals(
        List.of(23),
        onFx(
            () -> {
              List<Integer> marked = new java.util.ArrayList<>();
              var children = bars.getChildrenUnmodifiable();
              for (int slot = 0; slot < children.size(); slot++) {
                if (children.get(slot).getStyleClass().contains("selected")) {
                  marked.add(slot);
                }
              }
              return marked;
            }),
        "the picked bar, and only it, is marked");
    // The keyboard does the same: Left picks the older run, a successful one.
    onFx(() -> bars.fireEvent(key(javafx.scene.input.KeyCode.LEFT)));
    waitUntil(
        "Left picked the older, successful run",
        () -> cardIs(root, "row_count", "success") && cardIs(root, "csv_to_parquet", "success"));
    // Enter on a lane selects its pipeline: the SFTP DAG has no run yet, so its shape stands alone.
    onFx(
        () ->
            find(root, javafx.scene.layout.HBox.class).stream()
                .filter(
                    row ->
                        row.getStyleClass().contains("lane")
                            && FxTesting.visible(row)
                            && row.getUserData()
                                instanceof com.example.datacraft.desktop.viewmodel.DagRow dag
                            && dag.dagId().equals("datacraft_sftp_ingest"))
                .findFirst()
                .orElseThrow()
                .fireEvent(key(javafx.scene.input.KeyCode.ENTER)));
    waitUntil(
        "Enter selected the SFTP pipeline and drew its shape",
        () ->
            find(root, TaskGraph.class).stream()
                .anyMatch(
                    graph ->
                        graph
                            .taskIds()
                            .equals(List.of("download", "csv_to_parquet", "row_count"))));
    assertEquals(List.of(), FxTesting.javafxWarnings(), "JavaFX logged warnings (CSS or layout)");
  }

  private static javafx.scene.input.KeyEvent key(javafx.scene.input.KeyCode code) {
    return new javafx.scene.input.KeyEvent(
        javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false);
  }

  @Test
  void theTriggerPanelShowsTheKnownParametersAndClosesWithEscape() {
    Parent root = root();
    go(Destination.PIPELINES);
    waitUntil("the DAGs are listed", () -> shows(root, "datacraft_spark_etl"));
    onFx(() -> window.go(Destination.OVERVIEW));
    waitUntil("the overview lists the DAGs", () -> shows(root, "datacraft_spark_etl"));
    // Open the spark ETL DAG by clicking its overview lane.
    onFx(
        () ->
            find(root, javafx.scene.layout.HBox.class).stream()
                .filter(
                    row ->
                        row.getStyleClass().contains("lane")
                            && row.getUserData()
                                instanceof com.example.datacraft.desktop.viewmodel.DagRow dag
                            && dag.dagId().equals("datacraft_spark_etl"))
                .findFirst()
                .orElseThrow()
                .fireEvent(click()));
    waitUntil("the spark ETL runs are bars", () -> pickableRuns(root) == 6);
    waitUntil(
        "its tasks are drawn with the newest run's states",
        () -> shows(root, "row_count") && card(root, "row_count").isPresent());
    Button trigger =
        onFx(
            () ->
                find(root, Button.class).stream()
                    .filter(b -> "触发运行".equals(b.getText()))
                    .findFirst()
                    .orElseThrow());
    onFx(trigger::fire);
    waitUntil(
        "the trigger panel shows the spark ETL parameters",
        () -> shows(root, "encoding") && !shows(root, "remote_path"));
    settle();
    snapshot(scene(), "trigger-light");
    onFx(
        () ->
            javafx.event.Event.fireEvent(
                stage.getScene().getRoot(),
                new javafx.scene.input.KeyEvent(
                    javafx.scene.input.KeyEvent.KEY_PRESSED,
                    "",
                    "",
                    javafx.scene.input.KeyCode.ESCAPE,
                    false,
                    false,
                    false,
                    false)));
    waitUntil("Esc closed the panel", () -> !shows(root, "encoding"));

    // A click on the task's card opens its log.
    onFx(() -> card(root, "row_count").orElseThrow().fireEvent(click()));
    waitUntil(
        "the log is read",
        () ->
            shows(root, "row_count 的日志")
                && find(root, javafx.scene.control.ListView.class).stream()
                    .anyMatch(list -> list.getItems().size() == 3));
    settle();
    snapshot(scene(), "log-light");
  }

  @Test
  void aRunningJobTurnsItsRingUntilTheMarkOfItsOutcomeArrives() throws Exception {
    motionOn(); // the ring only turns with motion on
    java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    backends.engine.on(
        "POST /jobs/echo/runs",
        request -> {
          try {
            release.await(10, java.util.concurrent.TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return com.example.datacraft.desktop.api.StubServer.Answer.json(
              200,
              "{\"jobName\":\"echo\",\"status\":\"FAILED\",\"message\":\"echo was told to fail\","
                  + "\"metrics\":{\"durationMillis\":\"5\"}}");
        });
    Parent root = root();
    go(Destination.JOBS);
    waitUntil("the job list is loaded", () -> shows(root, "echo"));
    onFx(() -> window.go(Destination.JOBS));
    @SuppressWarnings("unchecked")
    javafx.scene.control.ListView<com.example.datacraft.desktop.api.EngineModels.JobInfo> jobs =
        (javafx.scene.control.ListView<com.example.datacraft.desktop.api.EngineModels.JobInfo>)
            onFx(
                () ->
                    find(root, javafx.scene.control.ListView.class).stream()
                        .filter(list -> list.getStyleClass().contains("job-list"))
                        .findFirst()
                        .orElseThrow());
    onFx(
        () ->
            jobs.getSelectionModel()
                .select(
                    jobs.getItems().stream()
                        .filter(job -> job.name().equals("echo"))
                        .findFirst()
                        .orElseThrow()));
    Button run =
        onFx(
            () ->
                find(root, Button.class).stream()
                    .filter(b -> "运行作业".equals(b.getText()))
                    .findFirst()
                    .orElseThrow());
    waitUntil("the run button is enabled", () -> !run.isDisabled());
    // The button becomes "停止等待" at once: the second half of a double click must not press that.
    onFx(
        () -> {
          click(run, 1);
          click(run, 2);
        });
    waitUntil("the button offers to stop waiting", () -> "停止等待".equals(run.getText()));
    waitUntil(
        "the button holds the ring",
        () -> run.getGraphic() instanceof com.example.datacraft.desktop.ui.component.BusyRing);
    waitUntil(
        "the ring turns",
        () -> ((com.example.datacraft.desktop.ui.component.BusyRing) run.getGraphic()).spinning());
    com.example.datacraft.desktop.ui.component.BusyRing busy =
        onFx(() -> (com.example.datacraft.desktop.ui.component.BusyRing) run.getGraphic());
    // Another view hides the ring: it stops turning, and turns again on the way back.
    go(Destination.ACTIVITY);
    assertTrue(!onFx(busy::spinning), "a hidden ring does not turn");
    go(Destination.JOBS);
    assertTrue(onFx(busy::spinning), "it turns again when shown");
    release.countDown();
    waitUntil(
        "the failure mark replaces the ring",
        () ->
            "运行作业".equals(run.getText())
                && !busy.spinning()
                && find(root, RunMark.class).stream()
                    .anyMatch(mark -> "failed".equals(mark.tone()) && FxTesting.visible(mark)));
  }

  /** One press and release of the left button, the {@code count}-th in quick succession. */
  private static void click(Button button, int count) {
    for (var type :
        List.of(
            javafx.scene.input.MouseEvent.MOUSE_PRESSED,
            javafx.scene.input.MouseEvent.MOUSE_RELEASED)) {
      boolean pressed = type == javafx.scene.input.MouseEvent.MOUSE_PRESSED;
      button.fireEvent(
          new javafx.scene.input.MouseEvent(
              type,
              5,
              5,
              5,
              5,
              javafx.scene.input.MouseButton.PRIMARY,
              count,
              false,
              false,
              false,
              false,
              pressed,
              false,
              false,
              false,
              false,
              true,
              null));
    }
  }

  @Test
  void maximizingDoesNotReplaceTheSavedNormalWindowSize() {
    settle();
    onFx(
        () -> {
          stage.setWidth(1100);
          stage.setHeight(720);
        });
    settle();
    assertEquals(List.of(1100.0, 720.0), onFx(() -> List.of(stage.getWidth(), stage.getHeight())));
    onFx(() -> stage.setMaximized(true));
    settle();
    onFx(window::saveBounds);
    var saved = context.preferences().window().orElseThrow();
    assertEquals(1100, saved.width());
    assertEquals(720, saved.height());
  }

  @Test
  void aConnectionThatCannotBeRestoredSaysWhy() {
    context
        .store()
        .submit(
            connection -> {
              try (var change =
                  connection.prepareStatement("UPDATE profiles SET airflow_password = ?")) {
                change.setBytes(1, new byte[] {1, 2, 3});
                return change.executeUpdate();
              }
            })
        .join();
    Parent root = root();
    onFx(window::startBackground);
    waitUntil("the reason is shown", () -> shows(root, "保存的口令无法解密：在设置里重新输入。"));
  }

  @Test
  void aWindowClosedWhileMinimisedKeepsItsLastPlace() {
    settle();
    onFx(
        () -> {
          stage.setWidth(1100);
          stage.setHeight(720);
        });
    settle();
    onFx(() -> stage.setIconified(true));
    waitUntil("the window is minimised", stage::isIconified);
    settle();
    onFx(window::saveBounds);
    var saved = context.preferences().window().orElseThrow();
    assertEquals(List.of(1100.0, 720.0), List.of(saved.width(), saved.height()));
    assertTrue(saved.x() > -1000 && saved.y() > -1000, "not where Windows parks icons: " + saved);
  }

  @Test
  void allViewsKeepActionsWithinASmallScaledWorkArea() {
    Parent root = root();
    Scene compactScene = scene();
    String scale = System.getProperty("datacraft.requireScale");
    if (scale != null) {
      double expected = Double.parseDouble(scale);
      onFx(
          () -> {
            assertEquals(expected, stage.getOutputScaleX(), 0.001);
            assertEquals(expected, stage.getOutputScaleY(), 0.001);
          });
    }
    onFx(
        () -> {
          stage.setMinWidth(800);
          stage.setMinHeight(560);
          stage.setWidth(853);
          stage.setHeight(560);
        });
    settle();
    onFx(
        () -> {
          var tabs = find(root, ViewTabs.class).getFirst();
          for (ToggleButton item : find(tabs, ToggleButton.class)) {
            assertTrue(
                item.getWidth() >= item.prefWidth(-1) - 0.5, item.getText() + " is not shortened");
          }
        });
    for (Destination destination : Destination.values()) {
      go(destination);
      settle();
      snapshot(scene(), destination.id() + "-compact-light");
      if (destination == Destination.SETTINGS) {
        onFx(
            () -> {
              var page =
                  find(root, javafx.scene.control.ScrollPane.class).stream()
                      .filter(
                          scroll -> scroll.getContent().getStyleClass().contains("view-content"))
                      .filter(FxTesting::visible)
                      .findFirst()
                      .orElseThrow();
              page.setVvalue(page.getVmax());
            });
        settle();
        waitUntil(
            "cache counts visible",
            () ->
                List.of("运行 ", "活动 ").stream()
                    .allMatch(
                        prefix ->
                            find(root, Label.class).stream()
                                .anyMatch(
                                    label ->
                                        FxTesting.visible(label)
                                            && label.getStyleClass().contains("chip")
                                            && label.getText().startsWith(prefix)
                                            && label.getGraphic() != null
                                            && label.getAccessibleText().endsWith(" 条")
                                            && label
                                                .getAccessibleText()
                                                .equals(label.getTooltip().getText())
                                            && label.getWidth() + 1 >= label.prefWidth(-1))));
        onFx(
            () -> {
              var actions =
                  find(root, Button.class).stream()
                      .filter(FxTesting::visible)
                      .filter(
                          button ->
                              "清除缓存".equals(button.getText())
                                  || "刷新本机数据".equals(button.getAccessibleText()))
                      .toList();
              assertEquals(2, actions.size());
              for (Button action : actions) {
                var bounds = action.localToScene(action.getBoundsInLocal());
                assertTrue(bounds.getMinY() >= 0 && bounds.getMaxY() <= compactScene.getHeight());
                assertTrue(action.getWidth() + 1 >= action.prefWidth(-1));
              }
            });
        snapshot(scene(), "settings-cache-compact-light");
      }
      onFx(
          () -> {
            for (Label label : find(root, Label.class)) {
              if (FxTesting.visible(label) && List.of("引擎", "Airflow").contains(label.getText())) {
                assertTrue(
                    label.getWidth() + 1 >= label.prefWidth(-1),
                    "backend name is truncated: " + label.getText());
              }
            }
            for (Button button : find(root, Button.class)) {
              if (FxTesting.visible(button)) {
                var bounds = button.localToScene(button.getBoundsInLocal());
                assertTrue(
                    bounds.getMinX() >= -1 && bounds.getMaxX() <= compactScene.getWidth() + 1,
                    destination + " action outside the window: " + button.getText() + " " + bounds);
                if (List.of("保存", "测试连接", "使用此连接", "删除", "运行作业", "触发运行")
                    .contains(button.getText())) {
                  assertTrue(
                      button.getWidth() + 1 >= button.prefWidth(-1),
                      destination + " action text is truncated: " + button.getText());
                }
              }
            }
          });
    }
  }

  @Test
  void aPartlyVisibleSavedWindowIsBroughtEntirelyIntoTheWorkArea() {
    onFx(
        () -> {
          var area = javafx.stage.Screen.getPrimary().getVisualBounds();
          stage.close();
          context
              .preferences()
              .window(
                  new Preferences.Bounds(
                      area.getMaxX() - 20,
                      area.getMinY() - 1000,
                      area.getWidth() * 2,
                      area.getHeight() * 2,
                      false));
          stage = new Stage();
          window = new MainWindow(context, stage, folder -> {});
          window.show();
        });
    settle();
    onFx(
        () -> {
          var area = javafx.stage.Screen.getPrimary().getVisualBounds();
          assertTrue(stage.getX() >= area.getMinX(), "left edge is reachable");
          assertTrue(stage.getY() >= area.getMinY(), "title bar is reachable");
          assertTrue(stage.getX() + stage.getWidth() <= area.getMaxX() + 1, "right edge fits");
          assertTrue(stage.getY() + stage.getHeight() <= area.getMaxY() + 1, "bottom fits");
        });
  }

  @Test
  void theWindowComesBackWhereItWasLeftAfterARestart() {
    // On GTK the first native configure event may arrive after show() returns. Let the
    // initial window and theme settle before simulating a user move and resize.
    onFx(() -> context.preferences().theme(Preferences.Theme.DARK));
    settle();
    var expected =
        onFx(
            () -> {
              var area = javafx.stage.Screen.getPrimary().getVisualBounds();
              double width = Math.min(1100, Math.max(stage.getMinWidth(), area.getWidth() - 48));
              double height = Math.min(720, Math.max(stage.getMinHeight(), area.getHeight() - 48));
              double x = Math.floor(area.getMinX() + (area.getWidth() - width) / 2);
              double y = Math.floor(area.getMinY() + (area.getHeight() - height) / 2);
              window.go(Destination.ACTIVITY);
              stage.setX(x);
              stage.setY(y);
              stage.setWidth(width);
              stage.setHeight(height);
              return new Preferences.Bounds(x, y, width, height, false);
            });
    settle();
    onFx(
        () -> {
          assertEquals(expected, liveBounds(), "native geometry before saving");
          window.saveBounds();
          stage.close();
        });
    context.close(); // the store finishes the queued writes before it closes
    context = AppContext.open(new AppPaths(home));
    assertEquals(expected, context.preferences().window().orElseThrow(), "persisted geometry");
    onFx(
        () -> {
          stage = new Stage();
          window = new MainWindow(context, stage, folder -> {});
          window.show();
        });
    settle();
    assertEquals(Destination.ACTIVITY, onFx(() -> window.navigator().current().get()));
    assertEquals(expected, onFx(this::liveBounds), "restored native geometry");
    assertTrue(
        onFx(
            () ->
                stage
                    .getScene()
                    .getRoot()
                    .getPseudoClassStates()
                    .contains(javafx.css.PseudoClass.getPseudoClass("dark"))));
  }

  private Preferences.Bounds liveBounds() {
    return new Preferences.Bounds(
        stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight(), stage.isMaximized());
  }

  @Test
  void aLogOfFifteenHundredLinesScrollsWithoutStalls() {
    parkPointerInClientArea();
    Parent root = root();
    motionOn();
    go(Destination.PIPELINES);
    waitUntil(
        "the newest engine-jobs run's tasks are on their cards",
        () -> card(root, FakeBackends.LONG_LOG_TASK).isPresent());
    onFx(() -> card(root, FakeBackends.LONG_LOG_TASK).orElseThrow().fireEvent(click()));
    LogPager pager = onFx(() -> find(root, LogPager.class).getFirst());
    var lines = pager.lines();
    waitUntil("the whole log is read", () -> pager.lineCount() == FakeBackends.LONG_LOG_LINES);
    settle();
    FxWatchdog watchdog = new FxWatchdog(50);
    onFx(watchdog::start);
    try {
      onFx(() -> button(pager, "首页").fire());
      List<String> visited = new ArrayList<>();
      while (visited.size() < FakeBackends.LONG_LOG_LINES) {
        List<String> page = onFx(() -> List.copyOf(lines.getItems()));
        assertFalse(page.isEmpty(), "a loaded log page must make progress");
        assertTrue(page.size() <= 100, "native accessibility traversal must be bounded");
        visited.addAll(page);
        for (int line = 0; line < page.size(); line += 40) {
          int target = line;
          onFx(() -> lines.scrollTo(target));
          settle();
        }
        if (onFx(() -> button(pager, "下一页").isDisabled())) {
          break;
        }
        onFx(() -> button(pager, "下一页").fire());
        settle();
      }
      assertEquals(FakeBackends.LONG_LOG_LINES, visited.size());
      assertTrue(onFx(() -> button(pager, "下一页").isDisabled()));
      for (int line = 0; line < visited.size(); line++) {
        assertTrue(
            visited
                .get(line)
                .endsWith(
                    "Spark stage "
                        + line / 50
                        + " task "
                        + line % 50
                        + " finished in "
                        + (line % 13 + 2)
                        + " ms"),
            "missing or reordered log line " + line);
      }
      onFx(() -> button(pager, "首页").fire());
      settle();
    } finally {
      watchdog.stop();
    }
    assertTrue(watchdog.stalls().isEmpty(), "stalls: " + watchdog.stalls());
  }

  private static Button button(Parent root, String text) {
    return find(root, Button.class).stream()
        .filter(button -> text.equals(button.getText()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void theFxThreadDoesNotStallOnceWarm() {
    parkPointerInClientArea();
    Parent root = root();
    motionOn(); // the animations are part of what must stay smooth
    FxWatchdog firstViews = new FxWatchdog(200);
    onFx(firstViews::start);
    try {
      for (Destination destination : Destination.values()) {
        go(destination);
        // Constructing a view is not warming it: opacity zero can defer its first render peer.
        // Complete the real fade and paint before measuring subsequent navigation.
        waitUntil(
            "the first view fade finishes",
            () -> window.navigator().view().node().getOpacity() == 1);
        settle();
      }
    } finally {
      firstViews.stop();
    }
    assertTrue(firstViews.stalls().isEmpty(), "first views stalled: " + firstViews.stalls());
    go(Destination.PIPELINES);
    waitUntil("the pipelines are loaded", () -> shows(root, "datacraft_spark_etl"));
    settle();
    // Switching views: no pause over 50 ms.
    FxWatchdog views = new FxWatchdog(50);
    onFx(views::start);
    try {
      for (int round = 0; round < 3; round++) {
        for (Destination destination : Destination.values()) {
          go(destination);
          settle();
        }
      }
    } finally {
      views.stop();
    }
    assertTrue(views.stalls().isEmpty(), "view switches stalled: " + views.stalls());
    // Switching the theme restyles every node on screen at once: its budget is 100 ms.
    FxWatchdog themes = new FxWatchdog(100);
    onFx(themes::start);
    try {
      for (Destination destination : Destination.values()) {
        go(destination);
        settle();
        context.preferences().theme(Preferences.Theme.DARK);
        settle();
        context.preferences().theme(Preferences.Theme.LIGHT);
        settle();
      }
    } finally {
      themes.stop();
    }
    assertTrue(themes.stalls().isEmpty(), "theme switches stalled: " + themes.stalls());
  }
}
