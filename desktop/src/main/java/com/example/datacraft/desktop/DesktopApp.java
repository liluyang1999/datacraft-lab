package com.example.datacraft.desktop;

import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.app.BuildInfo;
import com.example.datacraft.desktop.app.Logging;
import com.example.datacraft.desktop.app.Preferences;
import com.example.datacraft.desktop.app.SingleInstance;
import com.example.datacraft.desktop.store.LocalStore;
import com.example.datacraft.desktop.ui.FxWatchdog;
import com.example.datacraft.desktop.ui.Motion;
import com.example.datacraft.desktop.ui.shell.MainWindow;
import com.example.datacraft.desktop.ui.shell.Navigator.Destination;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.stage.Stage;

/**
 * 数艺工坊. The local store and the services open on a background thread while JavaFX starts ({@link
 * #prepare}), the window is built as soon as both are ready, and the health checks begin after it
 * is shown. Phase logs use OS process-age estimates; packaging independently measures elapsed
 * startup time with the parent's monotonic clock.
 */
public final class DesktopApp extends Application {

  private static final System.Logger LOG = System.getLogger(DesktopApp.class.getName());
  static final long STALL_THRESHOLD_MS = 50;

  /**
   * The watchdog starts this long after the first frame: the first mouse event, the first render
   * and the first health results load classes once, and that warm-up is part of the start-up.
   */
  static final javafx.util.Duration WARM_UP = javafx.util.Duration.seconds(3);

  /** With this property set, the app quits two seconds after its first frame (start-up checks). */
  static final String SMOKE_PROPERTY = "datacraft.desktop.smoke";

  private static volatile CompletableFuture<AppContext> preparing;
  private static volatile SingleInstance instance;

  private AppContext context;
  private Throwable openFailure;
  private MainWindow window;
  private FxWatchdog watchdog;

  /** The data folder's lock this process holds; the launcher takes it before JavaFX starts. */
  static void instance(SingleInstance held) {
    instance = held;
  }

  /** Starts opening ~/.datacraft and the services; called by the launcher before JavaFX starts. */
  static void prepare(AppPaths paths) {
    preparing =
        CompletableFuture.supplyAsync(
            () -> {
              mark("store opening");
              AppContext opened = AppContext.open(paths);
              mark("store and services ready");
              return opened;
            },
            task -> Thread.ofPlatform().name("datacraft-prepare").start(task));
  }

  /** The data folder cannot be used at all; the app starts only to say so. */
  static void cannotPrepare(Throwable failure) {
    preparing = CompletableFuture.failedFuture(failure);
  }

  @Override
  public void init() {
    mark("toolkit ready");
    if (preparing == null) {
      AppPaths paths = AppPaths.resolve().ensureCreated();
      Logging.configure(paths);
      prepare(paths);
    }
    try {
      context = preparing.join();
    } catch (CompletionException failure) {
      openFailure = failure.getCause() == null ? failure : failure.getCause();
      LOG.log(System.Logger.Level.ERROR, "The local data cannot be opened", openFailure);
    }
  }

  @Override
  public void start(Stage stage) {
    if (context == null) {
      showOpenFailure();
      return;
    }
    Motion.followSystem(Platform.getPreferences().reducedMotionProperty());
    window = new MainWindow(context, stage, this::openFolder);
    mark("window built");
    window.show();
    mark("window shown");
    afterFirstFrame();
  }

  /** The store could not be opened (a newer schema, a locked or damaged file): say so and quit. */
  private void showOpenFailure() {
    Alert alert = new Alert(Alert.AlertType.ERROR);
    alert.setTitle(BuildInfo.PRODUCT);
    alert.setHeaderText("无法打开本机数据");
    alert.setContentText(openFailureText(openFailure, AppPaths.resolve().home()));
    alert.showAndWait();
    Platform.exit();
  }

  /** What to do about it; the technical reason is in the log. */
  static String openFailureText(Throwable failure, Path home) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof LocalStore.NewerSchema) {
        // Moving the folder away would only hide the user's data from the app that can read it.
        return "数据来自更新版本的数艺工坊。安装新版后再打开。";
      }
      if (cause instanceof java.io.UncheckedIOException) {
        return "数据目录无法写入。检查磁盘空间与访问权限后再打开。\n\n数据目录：" + home;
      }
    }
    return "先关闭其他正在运行的数艺工坊再试。若仍失败，把数据目录移到别处后重新打开。\n\n数据目录：" + home;
  }

  /** Things that need not delay the first frame: the window icons and the stall watchdog. */
  private void afterFirstFrame() {
    new AnimationTimer() {
      private boolean layoutPulsePassed;

      @Override
      public void handle(long now) {
        // AnimationTimer runs BEFORE CSS/layout/render. Let the first pulse finish before
        // recording readiness or doing optional work (notably generating the window icons).
        if (!layoutPulsePassed) {
          layoutPulsePassed = true;
          return;
        }
        stop();
        mark("first frame");
        Platform.runLater(
            () -> {
              window.finishFrame();
              window.startBackground();
              if (instance != null) {
                instance.onActivate(() -> Platform.runLater(window::activate));
              }
            });
        PauseTransition warmUp = new PauseTransition(WARM_UP);
        warmUp.setOnFinished(
            event -> {
              watchdog = new FxWatchdog(STALL_THRESHOLD_MS);
              watchdog.start();
            });
        warmUp.play();
        if (Boolean.getBoolean(SMOKE_PROPERTY)) {
          if (Boolean.getBoolean("datacraft.desktop.aotTraining")) {
            trainViews();
            return;
          }
          PauseTransition quit = new PauseTransition(javafx.util.Duration.seconds(2));
          quit.setOnFinished(event -> Platform.exit());
          quit.play();
        }
      }
    }.start();
  }

  /** The package's disposable training profile covers every possible restored view and theme. */
  private void trainViews() {
    new AnimationTimer() {
      private int pulses;
      private int next;

      @Override
      public void handle(long now) {
        if (++pulses % 3 != 0) {
          return;
        }
        Destination[] views = Destination.values();
        if (next == views.length * 2) {
          stop();
          LOG.log(System.Logger.Level.INFO, "AOT training completed: all six views in both themes");
          Platform.exit();
          return;
        }
        context
            .preferences()
            .theme(next < views.length ? Preferences.Theme.LIGHT : Preferences.Theme.DARK);
        window.go(views[next % views.length]);
        next++;
      }
    }.start();
  }

  /** Logs the OS process-age estimate, whose Linux boot-time baseline has only second precision. */
  static void mark(String phase) {
    mark(phase, Instant.now(), ProcessHandle.current().info());
  }

  /** Keeps early launcher observations intact instead of counting later logging setup as entry. */
  static void mark(String phase, Instant observed, ProcessHandle.Info process) {
    process
        .startInstant()
        .ifPresent(
            started ->
                LOG.log(
                    System.Logger.Level.INFO,
                    "Start-up: "
                        + phase
                        + " at "
                        + Duration.between(started, observed).toMillis()
                        + " ms; process CPU "
                        + process
                            .totalCpuDuration()
                            .map(cpu -> cpu.toMillis() + " ms")
                            .orElse("unavailable")));
  }

  /** Opens a folder in the system's file manager (without loading AWT). */
  private void openFolder(Path folder) {
    getHostServices().showDocument(folder.toUri().toString());
  }

  @Override
  public void stop() {
    if (watchdog != null) {
      watchdog.stop();
    }
    if (window != null) {
      window.saveBounds();
    }
    if (context != null) {
      context.close();
    }
    if (instance != null) {
      instance.close();
    }
  }
}
