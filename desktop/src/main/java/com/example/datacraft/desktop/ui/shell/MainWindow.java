package com.example.datacraft.desktop.ui.shell;

import com.example.datacraft.desktop.app.AppContext;
import com.example.datacraft.desktop.app.BuildInfo;
import com.example.datacraft.desktop.app.Preferences;
import com.example.datacraft.desktop.service.Messages;
import com.example.datacraft.desktop.ui.Motion;
import com.example.datacraft.desktop.ui.shell.Navigator.Destination;
import com.example.datacraft.desktop.ui.theme.ThemeManager;
import com.example.datacraft.desktop.ui.view.ActivityView;
import com.example.datacraft.desktop.ui.view.JobsView;
import com.example.datacraft.desktop.ui.view.MonitorView;
import com.example.datacraft.desktop.ui.view.OverviewView;
import com.example.datacraft.desktop.ui.view.PipelinesView;
import com.example.datacraft.desktop.ui.view.SettingsView;
import com.example.datacraft.desktop.ui.view.View;
import com.example.datacraft.desktop.util.Fx;
import com.example.datacraft.desktop.viewmodel.ActivityModel;
import com.example.datacraft.desktop.viewmodel.JobsModel;
import com.example.datacraft.desktop.viewmodel.MonitorModel;
import com.example.datacraft.desktop.viewmodel.OverviewModel;
import com.example.datacraft.desktop.viewmodel.PipelinesModel;
import com.example.datacraft.desktop.viewmodel.SettingsModel;
import com.example.datacraft.desktop.viewmodel.StatusModel;
import java.nio.file.Path;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Stage;

/**
 * The window: the top bar, the content area with the side panel over it, and the toast layer. Views
 * and their models are created the first time they are opened.
 */
public final class MainWindow {

  private static final System.Logger LOG = System.getLogger(MainWindow.class.getName());

  private final AppContext context;
  private final Stage stage;
  private final ThemeManager theme;
  private final Dialogs dialogs;
  private final Toasts toasts;
  private final Drawer drawer = new Drawer();
  private final StackPane viewHost = new StackPane();
  private final StatusModel status;
  private final MonitorModel monitor;
  private final ViewTabs tabs;
  private final Navigator navigator;
  private final Consumer<Path> openFolder;
  private PipelinesView pipelinesView;
  private JobsView jobsView;
  private Preferences.Bounds normalBounds;
  private boolean boundsQueued;

  public MainWindow(AppContext context, Stage stage, Consumer<Path> openFolder) {
    this.context = context;
    this.stage = stage;
    this.openFolder = openFolder;
    Preferences preferences = context.preferences();
    Motion.reduced(preferences.reducedMotion());
    this.theme = new ThemeManager(preferences);
    this.dialogs = new Dialogs(theme);
    this.toasts = new Toasts(dialogs::details);
    this.status = new StatusModel(context.monitor(), Fx.UI);
    // Created with the window, not with its view: the alert count in the top bar needs it.
    this.monitor =
        new MonitorModel(
            context.live(),
            status,
            context.session(),
            preferences,
            context.ticker(),
            context.clock(),
            Fx.UI);
    this.navigator = new Navigator(viewHost, this::create);
    this.tabs = new ViewTabs(this::go);
    tabs.badge(Destination.MONITOR, monitor.alertCount());
    TopBar topBar =
        new TopBar(
            tabs,
            new ConnectionSwitch(
                context.profiles(),
                context.session(),
                status,
                Fx.UI,
                () -> go(Destination.SETTINGS),
                this::refresh,
                toasts::failure),
            this::refresh);
    theme.beforeSwitch(navigator::detachHidden);
    theme.afterSwitch(this::paintFrame);

    StackPane content = new StackPane(viewHost, drawer);
    VBox frame = new VBox(topBar, content);
    frame.setAlignment(Pos.TOP_CENTER);
    VBox.setVgrow(content, Priority.ALWAYS);
    StackPane root = new StackPane(frame, toasts);
    StackPane.setAlignment(toasts, Pos.BOTTOM_RIGHT);

    Scene scene = new Scene(root);
    theme.style(scene);
    dialogs.owner(stage);
    keys(scene);
    stage.setScene(scene);
    stage.setTitle(BuildInfo.PRODUCT);
    restoreBounds(preferences);
    javafx.beans.InvalidationListener moved = ignored -> rememberNormalBounds();
    stage.xProperty().addListener(moved);
    stage.yProperty().addListener(moved);
    stage.widthProperty().addListener(moved);
    stage.heightProperty().addListener(moved);
    stage.maximizedProperty().addListener(moved);

    preferences.subscribe(
        key ->
            Fx.UI.execute(
                () -> {
                  theme.apply();
                  Motion.reduced(preferences.reducedMotion());
                }));
    stage
        .iconifiedProperty()
        .addListener(
            (property, before, minimised) -> {
              navigator.windowShown(!minimised);
              monitor.windowShown(!minimised);
              if (minimised) {
                context.monitor().pause();
              } else {
                context.monitor().start();
                context.monitor().refresh();
              }
            });
    go(Destination.of(preferences.lastView()));
  }

  /**
   * Starts what runs in the background once the first frame is shown: the last connection, its
   * checks and the alert count.
   */
  public void startBackground() {
    context
        .profiles()
        .restore()
        .whenComplete(
            (profile, failure) -> {
              if (failure != null) {
                LOG.log(
                    System.Logger.Level.WARNING,
                    "The last connection could not be restored",
                    failure);
                // Without a word the window would look as if no connection had ever been saved.
                Fx.UI.execute(() -> toasts.failure(Messages.of("恢复连接", failure)));
              }
            });
    context.monitor().start();
    monitor.start();
  }

  private View create(Destination destination) {
    return switch (destination) {
      case OVERVIEW ->
          new OverviewView(
              new OverviewModel(
                  context.pipelines(),
                  context.jobs(),
                  context.session(),
                  context.preferences(),
                  context.ticker(),
                  context.clock(),
                  Fx.UI),
              status,
              context.clock(),
              this::openPipeline,
              this::triggerPipeline,
              this::openJob,
              () -> go(Destination.SETTINGS),
              dialogs);
      case JOBS -> {
        jobsView =
            new JobsView(
                new JobsModel(
                    context.jobs(),
                    context.catalog(),
                    context.presets(),
                    context.session(),
                    context.preferences(),
                    context.ticker(),
                    Fx.UI),
                context.clock(),
                dialogs,
                () -> go(Destination.SETTINGS));
        yield jobsView;
      }
      case PIPELINES -> {
        pipelinesView =
            new PipelinesView(
                new PipelinesModel(
                    context.pipelines(),
                    context.catalog(),
                    context.json(),
                    context.session(),
                    context.preferences(),
                    context.ticker(),
                    Fx.UI),
                context.clock(),
                drawer,
                toasts,
                context.json(),
                () -> go(Destination.SETTINGS),
                dialogs);
        yield pipelinesView;
      }
      case MONITOR ->
          new MonitorView(
              monitor,
              status,
              context.clock(),
              this::openPipeline,
              () -> go(Destination.SETTINGS),
              dialogs);
      case ACTIVITY ->
          new ActivityView(
              new ActivityModel(context.activity(), Fx.UI), context.clock(), dialogs, toasts);
      case SETTINGS ->
          new SettingsView(
              new SettingsModel(
                  context.profiles(),
                  context.session(),
                  context.preferences(),
                  context.store().cache(),
                  context.paths(),
                  context.vault().description(),
                  Fx.UI),
              dialogs,
              toasts,
              openFolder,
              new SettingsView.About(monitor.engineVersion(), monitor.airflowVersion()));
    };
  }

  public void go(Destination destination) {
    if (drawer.isOpen()) {
      drawer.close();
    }
    navigator.go(destination);
    tabs.select(destination);
    context.preferences().lastView(destination.id());
  }

  private void openPipeline(String dagId) {
    go(Destination.PIPELINES);
    if (pipelinesView != null) {
      pipelinesView.select(dagId);
    }
  }

  private void triggerPipeline(String dagId) {
    go(Destination.PIPELINES);
    if (pipelinesView != null) {
      pipelinesView.trigger(dagId);
    }
  }

  private void openJob(String jobName) {
    go(Destination.JOBS);
    if (jobsView != null) {
      jobsView.select(jobName);
    }
  }

  private void refresh() {
    status.refresh();
    View view = navigator.view();
    if (view != null) {
      view.refresh();
    }
  }

  private void keys(Scene scene) {
    Destination[] order = Destination.values();
    KeyCode[] digits = {
      KeyCode.DIGIT1, KeyCode.DIGIT2, KeyCode.DIGIT3, KeyCode.DIGIT4, KeyCode.DIGIT5, KeyCode.DIGIT6
    };
    for (int index = 0; index < order.length; index++) {
      Destination destination = order[index];
      scene
          .getAccelerators()
          .put(
              new KeyCodeCombination(digits[index], KeyCombination.SHORTCUT_DOWN),
              () -> go(destination));
    }
    scene
        .getAccelerators()
        .put(new KeyCodeCombination(KeyCode.R, KeyCombination.SHORTCUT_DOWN), this::refresh);
    scene.addEventFilter(
        javafx.scene.input.KeyEvent.KEY_PRESSED,
        event -> {
          if (event.getCode() == KeyCode.ESCAPE && drawer.isOpen()) {
            drawer.close();
            event.consume();
          }
        });
  }

  private void restoreBounds(Preferences preferences) {
    var placement =
        WindowPlacement.resolve(
            preferences.window(),
            Screen.getScreens().stream().map(Screen::getVisualBounds).toList(),
            Screen.getPrimary().getVisualBounds());
    var area = placement.area();
    var bounds = placement.bounds();
    normalBounds = bounds;
    // These are OUTER window dimensions, including the title bar. Screen bounds already
    // account for output scale and taskbars; applying DPI scaling again would overflow.
    stage.setMinWidth(Math.min(WindowPlacement.MIN_WIDTH, area.getWidth()));
    stage.setMinHeight(Math.min(WindowPlacement.MIN_HEIGHT, area.getHeight()));
    stage.setX(bounds.x());
    stage.setY(bounds.y());
    stage.setWidth(bounds.width());
    stage.setHeight(bounds.height());
    stage.setMaximized(bounds.maximized());
  }

  /** Dresses the window's frame; called after the first frame so that it does not delay it. */
  public void finishFrame() {
    stage.getIcons().setAll(AppIcon.images());
    paintFrame();
  }

  private void paintFrame() {
    if (stage.isShowing()) {
      WindowFrame.match(stage.getTitle(), stage.getScene().getRoot(), theme);
    }
  }

  /** Remembers where the window was, for the next start. */
  public void saveBounds() {
    // A minimised window has no place of its own; the one it had before is remembered.
    if (!stage.isMaximized() && !stage.isIconified()) {
      normalBounds = currentBounds();
    }
    context
        .preferences()
        .window(
            new Preferences.Bounds(
                normalBounds.x(),
                normalBounds.y(),
                normalBounds.width(),
                normalBounds.height(),
                stage.isMaximized()));
  }

  private Preferences.Bounds currentBounds() {
    return new Preferences.Bounds(
        stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight(), false);
  }

  private void rememberNormalBounds() {
    if (boundsQueued) {
      return;
    }
    boundsQueued = true;
    // Window managers report position, size and maximized state separately. Coalesce their
    // notifications before deciding whether the resulting rectangle is a normal window.
    Platform.runLater(
        () -> {
          boundsQueued = false;
          if (stage.isShowing() && !stage.isMaximized() && !stage.isIconified()) {
            normalBounds = currentBounds();
          }
        });
  }

  public void show() {
    stage.show();
  }

  /** A later start asked for this window: restore it if minimised and bring it to the front. */
  public void activate() {
    if (stage.isIconified()) {
      stage.setIconified(false);
    }
    if (!stage.isShowing()) {
      stage.show();
    }
    stage.toFront();
    stage.requestFocus();
  }

  public Navigator navigator() {
    return navigator;
  }
}
