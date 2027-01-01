package com.example.datacraft.desktop.ui.shell;

import com.example.datacraft.desktop.ui.Motion;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.util.Formats;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import javafx.animation.PauseTransition;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * Notifications in the bottom right corner: at most three at a time, gone after 4 s, except
 * failures, which stay until closed. The layer lets clicks through where there is no toast.
 */
public final class Toasts extends VBox {

  static final int MAX = 3;
  static final Duration LIFETIME = Duration.seconds(4);
  private final BiConsumer<String, String> details;

  public Toasts(BiConsumer<String, String> details) {
    this.details = Objects.requireNonNull(details);
    setSpacing(8);
    setAlignment(Pos.BOTTOM_RIGHT);
    setPadding(new Insets(0, 24, 24, 0));
    setPickOnBounds(false);
    setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
  }

  public void success(String text) {
    show("success", text, false);
  }

  public void info(String text) {
    show("running", text, false);
  }

  public void warning(String text) {
    show("warning", text, false);
  }

  public void failure(String text) {
    show("failed", text, true);
  }

  private void show(String tone, String text, boolean sticky) {
    javafx.scene.layout.StackPane glyph =
        new javafx.scene.layout.StackPane(
            Icons.of(
                switch (tone) {
                  case "success" -> Icons.Glyph.CHECK;
                  case "failed" -> Icons.Glyph.CROSS;
                  default -> Icons.Glyph.INFO;
                },
                18));
    glyph.getStyleClass().addAll("toast-glyph", tone);
    String preview = Formats.preview(text, 80);
    Label message = Controls.label(preview, "text");
    message.setWrapText(true);
    message.setMinWidth(0);
    message.setMaxWidth(300);
    VBox content = new VBox(message);
    content.setAlignment(Pos.CENTER_LEFT);
    content.setMinWidth(0);
    content.setMaxWidth(300);
    if (text != null && !preview.equals(text)) {
      content
          .getChildren()
          .add(Controls.details("查看详情", "通知详情", new SimpleStringProperty(text), details, "quiet"));
    }
    HBox.setHgrow(content, Priority.ALWAYS);
    HBox toast = new HBox(glyph, content);
    toast.getStyleClass().add("toast");
    toast.setAccessibleText(preview);
    Button close = Controls.iconButton(Icons.close(), "关闭通知", () -> dismiss(toast));
    toast.getChildren().add(close);
    toast.setUserData(sticky);
    while (getChildren().size() >= MAX && makeRoom(sticky)) {
      // one fewer
    }
    getChildren().add(toast);
    Motion.rise(toast);
    if (!sticky) {
      PauseTransition life = new PauseTransition(LIFETIME);
      life.setOnFinished(event -> dismiss(toast));
      // Keep a toast while the pointer is on it.
      toast
          .hoverProperty()
          .addListener(
              (property, before, hover) -> {
                if (hover) {
                  life.stop();
                } else {
                  life.playFromStart();
                }
              });
      life.play();
    }
  }

  /**
   * Removes the oldest toast that would go by itself, or when all are failures the oldest of those,
   * but only for another failure: a passing message then takes one place more for its short life.
   */
  private boolean makeRoom(boolean forFailure) {
    Optional<Node> passing =
        getChildren().stream()
            .filter(toast -> Boolean.FALSE.equals(toast.getUserData()))
            .findFirst();
    if (passing.isEmpty() && !forFailure) {
      return false;
    }
    return getChildren().remove(passing.orElseGet(getChildren()::getFirst));
  }

  private void dismiss(HBox toast) {
    if (getChildren().contains(toast)) {
      Motion.fadeOut(toast, () -> getChildren().remove(toast));
    }
  }
}
