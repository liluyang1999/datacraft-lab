package com.example.datacraft.desktop.ui.shell;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.datacraft.desktop.ui.FxTesting;
import java.util.UUID;
import javafx.scene.Scene;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class WindowFrameTest {

  @Test
  void aColourReachesWindowsWithItsBytesReversed() {
    assertEquals(0x00F9F6F3, WindowFrame.colorRef(Color.web("#F3F6F9")));
    assertEquals(0x0021180F, WindowFrame.colorRef(Color.web("#0F1821")));
    assertEquals(0, WindowFrame.colorRef(Color.BLACK));
  }

  @Test
  void aTitleNoWindowHasPaintsNothing() {
    assertEquals(0, WindowFrame.paint(null, Color.WHITE, false));
    assertEquals(
        0, WindowFrame.paint("no window " + UUID.randomUUID(), Color.WHITE, false), "not ours");
  }

  @Test
  @Tag("windows-only")
  void onlyTheWindowWithThatTitleIsPaintedAndItsFrameCanBeGivenBack() {
    FxTesting.start();
    String title = "数艺工坊 " + UUID.randomUUID();
    Stage[] stages = new Stage[2];
    FxTesting.onFx(
        () -> {
          stages[0] = window(title);
          stages[1] = window("another " + UUID.randomUUID());
        });
    try {
      assertEquals(1, WindowFrame.paint(title, Color.web("#F3F6F9"), false));
      assertEquals(1, WindowFrame.paint(title, Color.web("#0F1821"), true));
      // High contrast hands the frame back to the system.
      assertEquals(1, WindowFrame.paint(title, null, true));
    } finally {
      FxTesting.onFx(
          () -> {
            for (Stage stage : stages) {
              stage.hide();
            }
          });
    }
    assertEquals(0, WindowFrame.paint(title, Color.WHITE, false), "a closed window has no frame");
  }

  private static Stage window(String title) {
    Stage stage = new Stage();
    stage.setTitle(title);
    stage.setScene(new Scene(new Region(), 240, 120));
    stage.show();
    return stage;
  }
}
