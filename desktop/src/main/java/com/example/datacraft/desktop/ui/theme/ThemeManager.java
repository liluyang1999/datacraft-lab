package com.example.datacraft.desktop.ui.theme;

import com.example.datacraft.desktop.app.Preferences;
import com.example.datacraft.desktop.app.Preferences.Theme;
import com.example.datacraft.desktop.ui.Motion;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.collections.MapChangeListener;
import javafx.collections.WeakMapChangeListener;
import javafx.css.PseudoClass;
import javafx.scene.Parent;
import javafx.scene.Scene;

/**
 * Applies the light or dark theme. Both theme files stay loaded; the dark tokens apply under the
 * root's "dark" pseudo-class. A state transition updates the palette without changing selector
 * membership and rematching every base style. "跟随系统" follows the platform's colour scheme as it
 * changes.
 */
public final class ThemeManager {

  static final String BASE = stylesheet("base.css");
  static final String LIGHT = stylesheet("light.css");
  static final String DARK = stylesheet("dark.css");
  private static final String PRESS_MOTION = stylesheet("press-motion.css");
  private static final PseudoClass DARK_STATE = PseudoClass.getPseudoClass("dark");
  private static final PseudoClass CONTRAST_STATE = PseudoClass.getPseudoClass("high-contrast");
  private static final String HIGH_CONTRAST = "Windows.SPI.HighContrast";

  private final Preferences preferences;
  // The platform outlives every stage. Only the window should keep this manager and its scenes
  // alive.
  private final ChangeListener<ColorScheme> schemeChanged = (property, before, scheme) -> apply();
  private final SimpleBooleanProperty dark = new SimpleBooleanProperty(false);
  private final Set<Parent> roots = Collections.newSetFromMap(new WeakHashMap<>());
  private final MapChangeListener<String, Object> contrastChanged =
      change -> {
        if (HIGH_CONTRAST.equals(change.getKey())) {
          markAll();
        }
      };
  private final String fontFamily;
  private Runnable beforeSwitch = () -> {};
  private Runnable afterSwitch = () -> {};

  public ThemeManager(Preferences preferences) {
    this.preferences = preferences;
    this.fontFamily = Fonts.load();
    Platform.getPreferences()
        .colorSchemeProperty()
        .addListener(new WeakChangeListener<>(schemeChanged));
    Platform.getPreferences().addListener(new WeakMapChangeListener<>(contrastChanged));
    dark.set(resolveDark());
  }

  private static String stylesheet(String name) {
    return Objects.requireNonNull(
            ThemeManager.class.getResource("/com/example/datacraft/desktop/theme/" + name), name)
        .toExternalForm();
  }

  /** Styles a scene (the main window, a dialog) and keeps it in step with later changes. */
  public void style(Scene scene) {
    scene.getStylesheets().setAll(stylesheets());
    style(scene.getRoot());
  }

  /** The root of a scene (or a dialog pane): the UI font and the current theme's state. */
  public void style(Parent root) {
    roots.add(root);
    root.setStyle("-fx-font-family: \"" + fontFamily + "\";");
    mark(root);
    Motion.style(root);
  }

  /** Stylesheets for a separately created scene, e.g. a dialog pane. */
  public List<String> stylesheets() {
    return List.of(BASE, LIGHT, DARK, PRESS_MOTION);
  }

  /** Runs just before the theme changes, e.g. to take hidden views out of the scene. */
  public void beforeSwitch(Runnable action) {
    this.beforeSwitch = action;
  }

  /** Runs after the theme or its contrast changed, e.g. to repaint the window's frame. */
  public void afterSwitch(Runnable action) {
    this.afterSwitch = action;
  }

  public boolean dark() {
    return dark.get();
  }

  /** Whether the system asks for high contrast, which replaces the theme's own surfaces. */
  public boolean highContrast() {
    return Platform.getPreferences().getBoolean(HIGH_CONTRAST).orElse(false);
  }

  /** Re-reads the preference and the platform scheme; switches every styled scene if it changed. */
  public void apply() {
    boolean wantDark = resolveDark();
    if (wantDark == dark.get()) {
      return;
    }
    beforeSwitch.run();
    dark.set(wantDark);
    markAll();
  }

  private void markAll() {
    roots.forEach(this::mark);
    afterSwitch.run();
  }

  private void mark(Parent root) {
    root.pseudoClassStateChanged(DARK_STATE, dark.get());
    root.pseudoClassStateChanged(CONTRAST_STATE, highContrast());
  }

  private boolean resolveDark() {
    Theme theme = preferences.theme();
    if (theme == Theme.SYSTEM) {
      return Platform.getPreferences().getColorScheme() == ColorScheme.DARK;
    }
    return theme == Theme.DARK;
  }
}
