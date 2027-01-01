package com.example.datacraft.desktop.ui.shell;

import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.theme.ThemeManager;
import java.util.Optional;
import javafx.event.ActionEvent;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.StackPane;
import javafx.scene.text.Text;
import javafx.stage.Window;

/** Confirmations and short text prompts, styled like the rest of the app. */
public final class Dialogs {

  /** A text longer than this fills the dialog in any case; it need not be measured. */
  private static final int SHORT = 4_000;

  // The space between the edge of a text area and its text: the theme's padding and a little air.
  private static final double TEXT_SIDE = 14;
  private static final double TEXT_TOP = 12;

  private final ThemeManager theme;
  private Window owner;

  public Dialogs(ThemeManager theme) {
    this.theme = theme;
  }

  public void owner(Window window) {
    this.owner = window;
  }

  /** Shows complete diagnostic content on demand, with scrolling, selection and exact copying. */
  public void details(String title, String text) {
    String content = text == null ? "" : text;
    Dialog<Void> dialog = new Dialog<>();
    dialog.setTitle(title);
    dialog.setHeaderText(null);
    dialog.setResizable(true);
    TextArea area = new TextArea(content);
    area.setEditable(false);
    area.setWrapText(true);
    area.setAccessibleHelp(title);
    double width = owner == null ? 560 : Math.max(280, Math.min(560, owner.getWidth() - 96));
    double room = owner == null ? 320 : Math.max(160, Math.min(420, owner.getHeight() - 180));
    area.setPrefWidth(width);
    dialog.getDialogPane().setContent(new StackPane(area));
    ButtonType copy = new ButtonType("复制全文", ButtonBar.ButtonData.LEFT);
    dialog
        .getDialogPane()
        .getButtonTypes()
        .setAll(copy, new ButtonType("关闭", ButtonBar.ButtonData.CANCEL_CLOSE));
    dialog
        .getDialogPane()
        .lookupButton(copy)
        .addEventFilter(
            ActionEvent.ACTION,
            event -> {
              Controls.copy(content);
              event.consume();
            });
    style(dialog);
    area.setPrefHeight(Math.min(room, heightOf(content, area, width)));
    dialog.show();
  }

  /** What the text takes at this width, so that two lines do not open an empty page. */
  private static double heightOf(String content, TextArea area, double width) {
    if (content.length() > SHORT) {
      return Double.MAX_VALUE;
    }
    area.applyCss();
    Text words = new Text(content);
    words.setFont(area.getFont());
    words.setWrappingWidth(width - 2 * TEXT_SIDE);
    return Math.ceil(words.getLayoutBounds().getHeight()) + 2 * TEXT_TOP;
  }

  /** Asks before an action that cannot be undone; the action button names the action. */
  public boolean confirm(String title, String text, String action) {
    return confirm(title, text, action, false);
  }

  /** A new intent after an ambiguous write must require explicit selection of the action. */
  public boolean confirmWithCancelDefault(String title, String text, String action) {
    return confirm(title, text, action, true);
  }

  private boolean confirm(String title, String text, String action, boolean cancelDefault) {
    Alert alert = new Alert(Alert.AlertType.NONE);
    ButtonType confirm = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
    ButtonType cancel = new ButtonType("取消", ButtonBar.ButtonData.CANCEL_CLOSE);
    alert.getButtonTypes().setAll(cancel, confirm);
    alert.setTitle(title);
    alert.setHeaderText(null);
    alert.setContentText(text);
    if (cancelDefault) {
      var accept = (javafx.scene.control.Button) alert.getDialogPane().lookupButton(confirm);
      var dismiss = (javafx.scene.control.Button) alert.getDialogPane().lookupButton(cancel);
      accept.setDefaultButton(false);
      dismiss.setDefaultButton(true);
      alert.setOnShown(event -> dismiss.requestFocus());
    }
    style(alert);
    // Every question asked here is about something that is gone afterwards.
    alert.getDialogPane().lookupButton(confirm).getStyleClass().add("danger");
    return alert.showAndWait().filter(confirm::equals).isPresent();
  }

  /** Asks for one line of text, e.g. a preset name. */
  public Optional<String> text(String title, String label, String initial) {
    TextInputDialog dialog = new TextInputDialog(initial);
    dialog.setTitle(title);
    dialog.setHeaderText(null);
    dialog.setGraphic(null);
    dialog.setContentText(label);
    dialog.getDialogPane().lookupButton(ButtonType.OK).setAccessibleText("保存");
    ((javafx.scene.control.Button) dialog.getDialogPane().lookupButton(ButtonType.OK))
        .setText("保存");
    ((javafx.scene.control.Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL))
        .setText("取消");
    style(dialog);
    dialog.getDialogPane().lookupButton(ButtonType.OK).getStyleClass().add("primary");
    return dialog.showAndWait().map(String::strip).filter(value -> !value.isEmpty());
  }

  private void style(Dialog<?> dialog) {
    if (owner != null) {
      dialog.initOwner(owner);
    }
    dialog.getDialogPane().getStylesheets().setAll(theme.stylesheets());
    theme.style(dialog.getDialogPane());
    dialog
        .showingProperty()
        .addListener(
            (property, before, showing) -> {
              if (showing) {
                WindowFrame.match(dialog.getTitle(), dialog.getDialogPane(), theme);
              }
            });
  }
}
