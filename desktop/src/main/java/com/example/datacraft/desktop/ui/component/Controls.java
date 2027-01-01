package com.example.datacraft.desktop.ui.component;

import com.example.datacraft.desktop.util.Formats;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javafx.beans.property.ObjectProperty;
import javafx.beans.value.ObservableStringValue;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;

/** Small building blocks shared by the views. */
public final class Controls {

  private Controls() {}

  public static Label label(String text, String... styleClasses) {
    Label label = new Label(text);
    label.getStyleClass().addAll(styleClasses);
    return label;
  }

  /** A single-line name that yields to its container while retaining its full value on hover. */
  public static Label compactLabel(String text, String... styleClasses) {
    Label label = label(text, styleClasses);
    label.setMinWidth(0);
    label.setMaxWidth(Double.MAX_VALUE);
    Tooltip tip = tip("");
    tip.textProperty().bind(label.textProperty());
    label.setTooltip(tip);
    return label;
  }

  /** A tooltip that wraps: a server's text or a long identifier never makes a line of its own. */
  public static Tooltip tip(String text) {
    Tooltip tip = new Tooltip(text);
    tip.setWrapText(true);
    tip.setMaxWidth(420);
    return tip;
  }

  /** Puts the text on the system clipboard exactly as it is. */
  public static void copy(String text) {
    ClipboardContent content = new ClipboardContent();
    content.putString(text);
    Clipboard.getSystemClipboard().setContent(content);
  }

  /**
   * Carries out the layout that waits for the next frame, so that positions read now are the ones
   * the user will see: new data often moves the node that is about to be scrolled to.
   */
  public static void settleLayout(Node node) {
    if (node.getScene() != null) {
      node.getScene().getRoot().applyCss();
      node.getScene().getRoot().layout();
    }
  }

  /** Adds or removes a style class; adding one twice changes nothing. */
  public static void styled(Node node, String styleClass, boolean on) {
    if (!on) {
      node.getStyleClass().remove(styleClass);
    } else if (!node.getStyleClass().contains(styleClass)) {
      node.getStyleClass().add(styleClass);
    }
  }

  /** Keeps variable-length diagnostics behind a concise, keyboard-accessible action. */
  public static Button details(
      String shortText,
      String title,
      ObservableStringValue detail,
      BiConsumer<String, String> show,
      String... styleClasses) {
    Button button = button(shortText, () -> show.accept(title, detail.get()), styleClasses);
    button.setGraphic(Icons.of(Icons.Glyph.INFO, 16));
    button.setMinWidth(0);
    button.setMaxWidth(Region.USE_PREF_SIZE);
    button.setTooltip(new Tooltip("查看详情"));
    button.visibleProperty().bind(detail.map(value -> value != null && !value.isBlank()));
    button.managedProperty().bind(button.visibleProperty());
    return button;
  }

  /** Like {@link #details}, as a glyph alone: for figures whose words are one click away. */
  public static Button detailsIcon(
      String action, String title, ObservableStringValue detail, BiConsumer<String, String> show) {
    Button button = details(action, title, detail, show, "quiet", "icon-button");
    button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
    button.setAccessibleText(action);
    return button;
  }

  /**
   * Like {@link #details}, for a reason the user can act on: the button itself says it, shortened
   * when a server had more to say.
   */
  public static Button reason(
      String title,
      ObservableStringValue detail,
      BiConsumer<String, String> show,
      String... styleClasses) {
    Button button = details("", title, detail, show, styleClasses);
    button.textProperty().bind(detail.map(text -> Formats.preview(text, 40)));
    button
        .accessibleTextProperty()
        .bind(detail.map(text -> title + "：" + Formats.preview(text, 40)));
    return button;
  }

  /** Associates a visible label with its field without replacing the field's accessible value. */
  public static Label labelFor(String text, Node field, String... styleClasses) {
    Label label = label(text, styleClasses);
    label.setLabelFor(field);
    return label;
  }

  /** A button that shows its text as it is: names and reasons may hold underscores. */
  public static Button button(String text, Runnable action, String... styleClasses) {
    Button button = new Button(text);
    button.setMnemonicParsing(false);
    button.getStyleClass().addAll(styleClasses);
    button.setOnAction(event -> action.run());
    return button;
  }

  /** A menu entry that shows its text as it is, like {@link #button}. */
  public static MenuItem menuItem(String text, Runnable action) {
    MenuItem item = new MenuItem(text);
    item.setMnemonicParsing(false);
    item.setOnAction(event -> action.run());
    return item;
  }

  /** A quiet icon button with a tooltip naming its action. */
  public static Button iconButton(Node icon, String action, Runnable run) {
    Button button = new Button();
    button.setGraphic(icon);
    button.getStyleClass().addAll("quiet", "icon-button");
    button.setTooltip(new Tooltip(action));
    button.setAccessibleText(action);
    button.setOnAction(event -> run.run());
    return button;
  }

  /** What a quiet button, and an icon alone, keep free around their words or glyph. */
  private static final double QUIET_INSET = 10;

  private static final double ICON_INSET = 8;

  /**
   * Lets a control without a fill of its own end where its row ends: its words or its glyph stand
   * on that edge, and only the fill of its hover reaches beyond.
   */
  public static <T extends Region> T flush(T control) {
    boolean icon = control.getStyleClass().contains("icon-button");
    Insets beyond = new Insets(0, icon ? -ICON_INSET : -QUIET_INSET, 0, 0);
    HBox.setMargin(control, beyond);
    GridPane.setMargin(control, beyond);
    return control;
  }

  /** Like {@link #flush}, for a quiet button that begins a line of a column. */
  public static <T extends Region> T flushLeft(T control) {
    VBox.setMargin(control, new Insets(0, 0, 0, -QUIET_INSET));
    return control;
  }

  public static Region grow() {
    Region spacer = new Region();
    HBox.setHgrow(spacer, Priority.ALWAYS);
    VBox.setVgrow(spacer, Priority.ALWAYS);
    return spacer;
  }

  public static HBox row(double spacing, Node... children) {
    HBox row = new HBox(spacing, children);
    row.setAlignment(Pos.CENTER_LEFT);
    return row;
  }

  /**
   * A small "i" that explains on hover or, reached with Tab, on focus: the place for what used to
   * be a sentence under a control.
   */
  public static Label info(String explanation) {
    Label info = new Label();
    info.setGraphic(Icons.of(Icons.Glyph.INFO, 16));
    info.getStyleClass().add("info");
    Tooltip tip = tip(explanation);
    tip.setMaxWidth(320);
    tip.setShowDelay(javafx.util.Duration.millis(150));
    info.setTooltip(tip);
    info.setAccessibleText(explanation);
    info.setFocusTraversable(true);
    info.focusVisibleProperty()
        .addListener(
            (property, before, focused) -> {
              var below = focused ? info.localToScreen(0, info.getHeight() + 4) : null;
              if (below == null) {
                tip.hide();
              } else {
                tip.show(info, below.getX(), below.getY());
              }
            });
    return info;
  }

  /**
   * Makes a graphic act like a button: a primary click or, once it has the focus (Tab), Enter or
   * Space runs {@code action}.
   */
  public static void activatable(Node node, Runnable action) {
    node.setFocusTraversable(true);
    node.setAccessibleRole(AccessibleRole.BUTTON);
    node.addEventHandler(
        javafx.scene.input.MouseEvent.MOUSE_CLICKED,
        event -> {
          if (event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
            node.requestFocus();
            action.run();
          }
        });
    node.addEventHandler(
        javafx.scene.input.KeyEvent.KEY_PRESSED,
        event -> {
          if (event.getCode() == javafx.scene.input.KeyCode.ENTER
              || event.getCode() == javafx.scene.input.KeyCode.SPACE) {
            action.run();
            event.consume();
          }
        });
  }

  /** A glyph with a word or two: how the views label a fact without a sentence. */
  public static Label chip(Icons.Glyph glyph, String text) {
    Label chip = new Label(text);
    chip.setGraphic(Icons.of(glyph, 16));
    chip.getStyleClass().add("chip");
    return chip;
  }

  /** A segmented choice with a glyph on each option. */
  public static <T> HBox segmented(
      List<T> options, List<String> labels, List<Icons.Glyph> glyphs, ObjectProperty<T> value) {
    HBox box = segmented(options, labels, value);
    for (int index = 0; index < glyphs.size(); index++) {
      ((ToggleButton) box.getChildren().get(index)).setGraphic(Icons.of(glyphs.get(index), 16));
    }
    return box;
  }

  /** A segmented choice bound to a property; one button per option. */
  public static <T> HBox segmented(List<T> options, List<String> labels, ObjectProperty<T> value) {
    HBox box = new HBox();
    box.getStyleClass().add("segmented");
    box.setMaxWidth(Region.USE_PREF_SIZE);
    ToggleGroup group = new ToggleGroup();
    for (int index = 0; index < options.size(); index++) {
      T option = options.get(index);
      ToggleButton button = new ToggleButton(labels.get(index));
      button.setToggleGroup(group);
      button.setUserData(option);
      button.setSelected(option.equals(value.get()));
      box.getChildren().add(button);
    }
    group
        .selectedToggleProperty()
        .addListener(
            (property, before, selected) -> {
              if (selected == null) {
                before.setSelected(true); // one option is always chosen
              } else {
                @SuppressWarnings("unchecked")
                T option = (T) selected.getUserData();
                value.set(option);
              }
            });
    value.addListener(
        (property, before, now) ->
            group
                .getToggles()
                .forEach(toggle -> toggle.setSelected(now.equals(toggle.getUserData()))));
    return box;
  }

  /** A small on/off switch; {@code changed} receives the new state from the user. */
  public static ToggleButton toggleSwitch(String accessibleText, Consumer<Boolean> changed) {
    ToggleButton toggle = new ToggleButton();
    toggle.getStyleClass().setAll("switch");
    toggle.setAccessibleText(accessibleText);
    Circle thumb = new Circle(7);
    thumb.getStyleClass().add("thumb");
    StackPane track = new StackPane(thumb);
    track.setMouseTransparent(true);
    track.setPrefSize(36, 20);
    StackPane.setAlignment(thumb, Pos.CENTER_LEFT);
    thumb.translateXProperty().bind(toggle.selectedProperty().map(on -> on ? 19.0 : 3.0));
    toggle.setGraphic(track);
    toggle.setOnAction(event -> changed.accept(toggle.isSelected()));
    return toggle;
  }
}
