package com.example.datacraft.desktop.ui.shell;

import com.example.datacraft.desktop.ui.Motion;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.shell.Navigator.Destination;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.value.ObservableIntegerValue;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

/**
 * The six views side by side at the top of the window. One ink plate marks the current view and
 * slides to the next one, the app's single bold element. A click, the arrow keys and Ctrl+1 to
 * Ctrl+6 all switch at once.
 */
public final class ViewTabs extends HBox {

  static final double SLIDE_MS = 180;

  /** The count starts where the item's own padding does, so it never covers the word. */
  private static final double BADGE_INSET = 14;

  private static final double BADGE_RISE = 6;

  private final Consumer<Destination> navigate;
  private final Map<Destination, ToggleButton> items = new EnumMap<>(Destination.class);
  private final Map<Destination, Label> badges = new EnumMap<>(Destination.class);
  private final ToggleGroup group = new ToggleGroup();
  private final Region plate = new Region();
  private final DoubleProperty plateX = new SimpleDoubleProperty();
  private final DoubleProperty plateWidth = new SimpleDoubleProperty();
  private Timeline slide;
  private ToggleButton marked;
  private boolean selecting;

  public ViewTabs(Consumer<Destination> navigate) {
    this.navigate = navigate;
    getStyleClass().add("view-tabs");
    plate.getStyleClass().add("view-plate");
    plate.setManaged(false);
    plate.setMouseTransparent(true);
    plateX.addListener((property, before, now) -> placePlate());
    plateWidth.addListener((property, before, now) -> placePlate());
    getChildren().add(plate);
    for (Destination destination : Destination.values()) {
      getChildren().add(item(destination));
    }
    // The arrow keys select a toggle without firing its action, so the selection navigates.
    group
        .selectedToggleProperty()
        .addListener(
            (property, before, selected) -> {
              if (selected == null) {
                before.setSelected(true); // the current view stays marked
              } else if (!selecting) {
                navigate.accept((Destination) selected.getUserData());
              }
            });
    setMinWidth(USE_PREF_SIZE);
  }

  private ToggleButton item(Destination destination) {
    ToggleButton item = new ToggleButton(destination.title(), icon(destination));
    item.getStyleClass().setAll("nav-item");
    item.setToggleGroup(group);
    item.setUserData(destination);
    item.setMinWidth(USE_PREF_SIZE);
    item.setAccessibleText(destination.title());
    item.setTooltip(
        Controls.tip(destination.title() + "（Ctrl+" + (destination.ordinal() + 1) + "）"));
    items.put(destination, item);
    return item;
  }

  private static Node icon(Destination destination) {
    return switch (destination) {
      case OVERVIEW -> Icons.overview();
      case JOBS -> Icons.jobs();
      case PIPELINES -> Icons.pipelines();
      case MONITOR -> Icons.of(Icons.Glyph.GAUGE);
      case ACTIVITY -> Icons.activity();
      case SETTINGS -> Icons.settings();
    };
  }

  /** Marks the current view; the plate slides there unless motion is reduced. */
  public void select(Destination destination) {
    ToggleButton item = items.get(destination);
    if (!item.isSelected()) {
      selecting = true;
      try {
        item.setSelected(true);
      } finally {
        selecting = false;
      }
    }
    requestLayout();
  }

  /**
   * Shows {@code count} as a small pill at the item's corner, hidden while it is zero: how many
   * alerts the monitor has. The pill takes no space, so a new alert does not move the other views
   * away from the pointer. The count is also part of the item's accessible text.
   */
  public void badge(Destination destination, ObservableIntegerValue count) {
    ToggleButton item = items.get(destination);
    Label pill = Controls.label("", "nav-badge");
    pill.setManaged(false);
    pill.setMouseTransparent(true);
    badges.put(destination, pill);
    getChildren().add(pill);
    Runnable show =
        () -> {
          int value = count.get();
          pill.setText(value > 99 ? "99+" : Integer.toString(value));
          pill.setVisible(value > 0);
          item.setAccessibleText(destination.title() + (value > 0 ? "，" + value + " 项需要关注" : ""));
          requestLayout();
        };
    count.addListener((property, before, now) -> show.run());
    show.run();
  }

  @Override
  protected void layoutChildren() {
    super.layoutChildren();
    badges.forEach(
        (destination, pill) -> {
          ToggleButton item = items.get(destination);
          pill.resizeRelocate(
              item.getLayoutX() + item.getWidth() - BADGE_INSET,
              item.getLayoutY() - BADGE_RISE,
              pill.prefWidth(-1),
              pill.prefHeight(-1));
        });
    ToggleButton selected = (ToggleButton) group.getSelectedToggle();
    plate.setVisible(selected != null);
    if (selected != null) {
      movePlate(selected);
    }
  }

  private void movePlate(ToggleButton target) {
    boolean moved = target != marked;
    boolean first = marked == null;
    marked = target;
    if (!moved && slide != null) {
      return; // on its way there already
    }
    if (slide != null) {
      slide.stop();
      slide = null;
    }
    if (first || !moved || Motion.reduced()) {
      plateX.set(target.getLayoutX());
      plateWidth.set(target.getWidth());
      placePlate();
      return;
    }
    slide =
        new Timeline(
            new KeyFrame(
                javafx.util.Duration.millis(SLIDE_MS),
                new KeyValue(plateX, target.getLayoutX(), Interpolator.EASE_BOTH),
                new KeyValue(plateWidth, target.getWidth(), Interpolator.EASE_BOTH)));
    slide.setOnFinished(
        event -> {
          slide = null;
          requestLayout();
        });
    slide.play();
  }

  private void placePlate() {
    if (marked != null) {
      plate.resizeRelocate(plateX.get(), marked.getLayoutY(), plateWidth.get(), marked.getHeight());
    }
  }
}
