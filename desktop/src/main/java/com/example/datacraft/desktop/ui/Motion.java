package com.example.datacraft.desktop.ui;

import javafx.animation.Animation;
import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.TranslateTransition;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.util.Duration;

/**
 * The few motions of the app, all short and all answering a user action or a state change. With
 * "减少动效" every one of them becomes an immediate change.
 */
public final class Motion {

  private static final BooleanProperty REQUESTED = new SimpleBooleanProperty(false);
  private static final BooleanProperty REDUCED = new SimpleBooleanProperty(false);
  private static final BooleanProperty SYSTEM = new SimpleBooleanProperty(false);
  private static final PseudoClass REDUCED_STATE = PseudoClass.getPseudoClass("reduced-motion");
  private static final Object MOTION_STYLE = new Object();
  private static final Object VIEW_FADE = new Object();
  private static final Object LOOP_POLICY = new Object();

  static {
    REDUCED.bind(REQUESTED.or(SYSTEM));
  }

  private record ViewFade(FadeTransition animation, boolean cached, javafx.scene.CacheHint hint) {}

  private Motion() {}

  public static boolean reduced() {
    return REDUCED.get();
  }

  public static void reduced(boolean value) {
    REQUESTED.set(value);
  }

  /** Bind once at application startup, without persisting the platform's temporary preference. */
  public static void followSystem(ReadOnlyBooleanProperty system) {
    SYSTEM.bind(system);
  }

  /** A looping control reevaluates its own running and visibility conditions on a change. */
  public static void watchLoop(Node owner, Runnable update) {
    ChangeListener<Boolean> listener = (property, before, now) -> update.run();
    owner.getProperties().put(LOOP_POLICY, listener);
    REDUCED.addListener(new WeakChangeListener<>(listener));
  }

  /** Let native CSS follow the preference for this scene or dialog without retaining its root. */
  public static void style(Node root) {
    if (!root.getProperties().containsKey(MOTION_STYLE)) {
      ChangeListener<Boolean> listener =
          (property, before, value) -> root.pseudoClassStateChanged(REDUCED_STATE, value);
      root.getProperties().put(MOTION_STYLE, listener);
      REDUCED.addListener(new WeakChangeListener<>(listener));
    }
    root.pseudoClassStateChanged(REDUCED_STATE, reduced());
  }

  /**
   * A view appearing: 120 ms fade. A whole view at partial opacity is drawn into an offscreen
   * texture on every frame; cached as a bitmap for the fade, it is drawn once and then only
   * blended.
   */
  public static void fadeIn(Node node) {
    finishFade(node);
    if (reduced()) {
      return;
    }
    FadeTransition fade = new FadeTransition(Duration.millis(120), node);
    ViewFade state = new ViewFade(fade, node.isCache(), node.getCacheHint());
    node.getProperties().put(VIEW_FADE, state);
    node.setCache(true);
    node.setCacheHint(javafx.scene.CacheHint.SPEED);
    fade.setFromValue(0.0);
    fade.setToValue(1.0);
    fade.setOnFinished(event -> finishFade(node));
    fade.play();
  }

  /** End a view fade before hiding or reusing it, restoring its original bitmap policy. */
  public static void finishFade(Node node) {
    if (node.getProperties().remove(VIEW_FADE) instanceof ViewFade state) {
      state.animation().stop();
      node.setCache(state.cached());
      node.setCacheHint(state.hint());
    }
    node.setOpacity(1);
  }

  /** A drawer sliding in: 160 ms ease-out. Returns its animation, or null with reduced motion. */
  public static Animation slideIn(Node node, double distance) {
    if (reduced()) {
      node.setTranslateX(0);
      return null;
    }
    TranslateTransition slide = new TranslateTransition(Duration.millis(160), node);
    slide.setFromX(distance);
    slide.setToX(0);
    slide.setInterpolator(Interpolator.EASE_OUT);
    slide.play();
    return slide;
  }

  /** A drawer leaving; returns its animation, or null when {@code done} runs immediately. */
  public static Animation slideOut(Node node, double distance, Runnable done) {
    if (reduced()) {
      done.run();
      return null;
    }
    TranslateTransition slide = new TranslateTransition(Duration.millis(120), node);
    slide.setToX(distance);
    slide.setInterpolator(Interpolator.EASE_IN);
    slide.setOnFinished(event -> done.run());
    slide.play();
    return slide;
  }

  /** A toast appearing: 160 ms fade and a small rise. */
  public static void rise(Node node) {
    if (reduced()) {
      return;
    }
    node.setOpacity(0);
    node.setTranslateY(8);
    FadeTransition fade = new FadeTransition(Duration.millis(160), node);
    fade.setToValue(1);
    TranslateTransition move = new TranslateTransition(Duration.millis(160), node);
    move.setToY(0);
    move.setInterpolator(Interpolator.EASE_OUT);
    fade.play();
    move.play();
  }

  /** A toast leaving: 160 ms fade; {@code done} removes it. */
  public static void fadeOut(Node node, Runnable done) {
    if (reduced()) {
      done.run();
      return;
    }
    FadeTransition fade = new FadeTransition(Duration.millis(160), node);
    fade.setToValue(0);
    fade.setOnFinished(event -> done.run());
    fade.play();
  }
}
