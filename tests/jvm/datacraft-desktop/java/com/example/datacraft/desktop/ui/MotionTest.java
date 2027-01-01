package com.example.datacraft.desktop.ui;

import static com.example.datacraft.desktop.ui.FxTesting.onFx;
import static com.example.datacraft.desktop.ui.FxTesting.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.ui.component.BusyRing;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.css.TransitionEvent;
import javafx.scene.CacheHint;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MotionTest {
  @Test
  void theSystemCanRequestLessMotionWithoutOverwritingTheUsersChoice() {
    onFx(
        () -> {
          boolean before = Motion.reduced();
          var system = new SimpleBooleanProperty(false);
          try {
            Motion.followSystem(system);
            Motion.reduced(false);
            var root = new StackPane();
            Motion.style(root);
            var ring = new BusyRing(16);
            ring.spin(true);
            assertTrue(ring.spinning());
            var state = javafx.css.PseudoClass.getPseudoClass("reduced-motion");
            system.set(true);
            assertTrue(!ring.spinning());
            assertTrue(Motion.reduced() && root.getPseudoClassStates().contains(state));
            Motion.reduced(true);
            system.set(false);
            assertTrue(Motion.reduced());
            assertTrue(!ring.spinning());
            Motion.reduced(false);
            assertTrue(ring.spinning());
            ring.spin(false);
            system.set(true);
            system.set(false);
            assertTrue(!ring.spinning(), "a hidden view cannot restart its loop");
            assertTrue(!Motion.reduced() && !root.getPseudoClassStates().contains(state));
          } finally {
            system.set(false);
            Motion.reduced(before);
          }
        });
  }

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @Test
  void interruptingRepeatedFadesRestoresOpacityAndTheOriginalCachePolicy() {
    onFx(
        () -> {
          for (boolean cached : new boolean[] {false, true}) {
            Region view = new Region();
            view.setCache(cached);
            view.setCacheHint(CacheHint.QUALITY);
            Motion.reduced(false);
            Motion.fadeIn(view);
            Motion.fadeIn(view);
            Motion.reduced(true);
            Motion.fadeIn(view);
            assertEquals(1, view.getOpacity());
            assertEquals(cached, view.isCache());
            assertEquals(CacheHint.QUALITY, view.getCacheHint());
          }
        });
  }

  @Test
  void keyboardArmingDepressesWithoutMovingTheTargetAndReducedMotionUpdatesTheSameScene() {
    boolean original =
        onFx(
            () -> {
              return Motion.reduced();
            });
    Stage stage =
        onFx(
            () -> {
              return new Stage();
            });
    AtomicInteger start = new AtomicInteger();
    Button button = onFx(() -> new Button("Action"));
    CheckBox check = onFx(() -> new CheckBox("Choice"));
    ToggleButton nav = onFx(() -> new ToggleButton("Navigate"));
    ToggleButton toggle = onFx(() -> new ToggleButton("Pause"));
    try {
      onFx(
          () -> {
            Motion.reduced(false);
            nav.getStyleClass().setAll("nav-item");
            VBox navigation = new VBox(nav);
            navigation.getStyleClass().add("view-tabs");
            toggle.getStyleClass().setAll("switch");
            VBox controls = new VBox(button, check, navigation, toggle);
            StackPane root = new StackPane(controls);
            Motion.style(root);
            Scene scene = new Scene(root, 240, 270);
            addStyles(scene);
            stage.setScene(scene);
            stage.show();
            root.applyCss();
            button.addEventHandler(
                TransitionEvent.START,
                event -> {
                  if (event.getTarget() == button) {
                    start.incrementAndGet();
                  }
                });
            button.arm();
            root.applyCss();
          });
      waitUntil("native pressed style animates", () -> start.get() > 0);
      waitUntil("native pressed inset reaches one pixel", () -> topInset(button) == 1.0);
      onFx(
          () -> {
            int before = start.get();
            var bounds = button.getBoundsInParent();
            Motion.reduced(true);
            stage.getScene().getRoot().applyCss();
            button.disarm();
            stage.getScene().getRoot().applyCss();
            assertEquals(0.0, topInset(button));
            assertEquals(bounds, button.getBoundsInParent());
            assertEquals(before, start.get());
            check.arm();
            stage.getScene().getRoot().applyCss();
            assertEquals(1.0, topInset((Region) check.lookup(".box")));
            assertTrue(check.isArmed());
            nav.arm();
            toggle.arm();
            stage.getScene().getRoot().applyCss();
            assertEquals(1.0, topInset(nav));
            assertEquals(1.0, topInset(toggle));
            assertTrue(!toggle.isSelected(), "arming must not change application state");
            nav.disarm();
            toggle.disarm();
            stage.getScene().getRoot().applyCss();
            assertEquals(0.0, topInset(nav));
            assertEquals(0.0, topInset(toggle));
          });
      FxTesting.assertHealthy();
    } finally {
      onFx(
          () -> {
            stage.close();
            Motion.reduced(original);
          });
    }
  }

  private static double topInset(Region region) {
    return region.getBackground().getFills().getFirst().getInsets().getTop();
  }

  private static void addStyles(Scene scene) {
    for (String name : new String[] {"base.css", "light.css", "dark.css", "press-motion.css"}) {
      scene
          .getStylesheets()
          .add(
              Objects.requireNonNull(
                      MotionTest.class.getResource("/com/example/datacraft/desktop/theme/" + name))
                  .toExternalForm());
    }
  }
}
