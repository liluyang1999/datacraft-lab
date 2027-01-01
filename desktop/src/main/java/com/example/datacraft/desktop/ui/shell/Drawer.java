package com.example.datacraft.desktop.ui.shell;

import com.example.datacraft.desktop.ui.Motion;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import java.util.ArrayList;
import java.util.List;
import javafx.animation.Animation;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * The side panel for triggering a run and reading a log: slides in from the right in 160 ms, closes
 * with Esc, the close button or a click beside it, and releases its content when closed.
 */
public final class Drawer extends StackPane {

  static final double WIDTH = 520;

  private final Region scrim = new Region();
  private final VBox panel = new VBox();
  private final Label title = Controls.compactLabel("", "section-title");
  private Runnable onClose = () -> {};
  private Node shownContent;
  private Node opener;
  private Node heldFocus;
  private Animation motion;

  public Drawer() {
    scrim.getStyleClass().add("drawer-scrim");
    scrim.setOnMouseClicked(event -> close());
    // Blur only the stable surface, not its scrolling log or changing form on every frame.
    Region shadow = new Region();
    shadow.getStyleClass().add("drawer-shadow");
    // Reuse the already blurred surface across log repaints, also on software D3D.
    // JavaFX invalidates this bitmap when the size or theme changes.
    shadow.setCache(true);
    shadow.setCacheHint(javafx.scene.CacheHint.SPEED);
    shadow.setMouseTransparent(true);
    shadow.setMaxWidth(WIDTH);
    shadow.setPrefWidth(WIDTH);
    shadow.translateXProperty().bind(panel.translateXProperty());
    StackPane.setAlignment(shadow, Pos.CENTER_RIGHT);
    panel.getStyleClass().add("drawer");
    panel.setMaxWidth(WIDTH);
    panel.setPrefWidth(WIDTH);
    HBox header =
        Controls.row(
            8,
            title,
            Controls.grow(),
            Controls.flush(Controls.iconButton(Icons.close(), "关闭", this::close)));
    header.setAlignment(Pos.CENTER_LEFT);
    panel.getChildren().add(header);
    StackPane.setAlignment(panel, Pos.CENTER_RIGHT);
    getChildren().addAll(scrim, shadow, panel);
    setVisible(false);
    setOnKeyPressed(
        event -> {
          if (event.getCode() == KeyCode.ESCAPE) {
            close();
            event.consume();
          }
        });
    addEventFilter(KeyEvent.KEY_PRESSED, this::keepFocus);
    ChangeListener<Node> focus = (property, before, now) -> focusMoved(before);
    sceneProperty()
        .addListener(
            (property, before, now) -> {
              if (before != null) {
                before.focusOwnerProperty().removeListener(focus);
              }
              if (now != null) {
                now.focusOwnerProperty().addListener(focus);
              }
            });
  }

  /**
   * A focused control that is disabled, hidden or removed passes its focus on to any other node of
   * the window: keep it in the open panel. A click elsewhere moves the focus as usual.
   */
  private void focusMoved(Node before) {
    boolean inside = holdsFocus();
    boolean lost = before != null && before == heldFocus && !usable(before);
    heldFocus = inside ? getScene().getFocusOwner() : null;
    if (lost && !inside && shownContent != null) {
      Platform.runLater(
          () -> {
            if (shownContent != null && !holdsFocus()) {
              requestFocus();
            }
          });
    }
  }

  private static boolean usable(Node node) {
    if (node.getScene() == null || node.isDisabled()) {
      return false;
    }
    for (Node each = node; each != null; each = each.getParent()) {
      if (!each.isVisible()) {
        return false;
      }
    }
    return true;
  }

  /** Tab goes round inside the open panel, not on to the view that it covers. */
  private void keepFocus(KeyEvent event) {
    if (event.getCode() != KeyCode.TAB || event.isControlDown() || event.isAltDown()) {
      return;
    }
    List<Node> stops = new ArrayList<>();
    collectStops(panel, stops);
    if (stops.isEmpty()) {
      return;
    }
    Node edge = event.isShiftDown() ? stops.getFirst() : stops.getLast();
    Node owner = getScene().getFocusOwner();
    if (owner == edge || (owner == this && event.isShiftDown())) {
      if (owner instanceof TextArea area && area.isEditable()) {
        return; // Tab writes there
      }
      (event.isShiftDown() ? stops.getLast() : stops.getFirst()).requestFocus();
      event.consume();
    }
  }

  private static void collectStops(Node node, List<Node> stops) {
    if (!node.isVisible() || node.isDisabled()) {
      return;
    }
    if (node.isFocusTraversable()) {
      stops.add(node);
    }
    if (node instanceof Parent parent) {
      parent.getChildrenUnmodifiable().forEach(child -> collectStops(child, stops));
    }
  }

  private boolean holdsFocus() {
    Node owner = getScene() == null ? null : getScene().getFocusOwner();
    for (Node node = owner; node != null; node = node.getParent()) {
      if (node == this) {
        return true;
      }
    }
    return false;
  }

  /** Back to where the panel was opened from, unless the user has moved on already. */
  private void returnFocus() {
    Node target = opener;
    opener = null;
    if (target != null
        && target.getScene() != null
        && target.getScene() == getScene()
        && holdsFocus()) {
      target.requestFocus();
    }
  }

  /** Opens with this title and content; {@code closed} runs after it closes. */
  public void open(String heading, Node content, Runnable closed) {
    if (!holdsFocus() && getScene() != null) {
      opener = getScene().getFocusOwner();
    }
    stopMotion();
    release();
    title.setText(heading);
    if (panel.getChildren().size() > 1) {
      panel.getChildren().remove(1, panel.getChildren().size());
    }
    VBox.setVgrow(content, Priority.ALWAYS);
    panel.getChildren().add(content);
    onClose = closed;
    shownContent = content;
    setVisible(true);
    panel.setTranslateX(0);
    motion = Motion.slideIn(panel, WIDTH);
    requestFocus();
  }

  public boolean isOpen() {
    return isVisible();
  }

  /** Whether this content still owns the panel, including while it slides in but not out. */
  public boolean isShowing(Node content) {
    return content != null && shownContent == content && isVisible();
  }

  private void stopMotion() {
    if (motion != null) {
      motion.stop();
      motion = null;
    }
  }

  /**
   * Runs the close callback of the content shown now, if any, without closing the panel: call it
   * before the panel is filled again, so that the content it replaces lets go of what it held.
   */
  public void release() {
    shownContent = null;
    Runnable closed = onClose;
    onClose = () -> {};
    closed.run();
  }

  public void close() {
    if (!isVisible()) {
      return;
    }
    stopMotion();
    shownContent = null;
    returnFocus();
    motion =
        Motion.slideOut(
            panel,
            WIDTH,
            () -> {
              setVisible(false);
              if (panel.getChildren().size() > 1) {
                panel.getChildren().remove(1, panel.getChildren().size());
              }
              release();
            });
  }
}
