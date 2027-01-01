package com.example.datacraft.desktop.ui.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javafx.scene.Node;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Region;
import org.junit.jupiter.api.Test;

class BesideTest {

  /** Three words of 60 x 24 beside a figure of 200 x 48 need 200 + 24 + 196. */
  private final Region figure = box(200, 48);

  private final FlowPane words = new FlowPane(8, 8, box(60, 24), box(60, 24), box(60, 24));
  private final Beside both = new Beside(figure, words);

  @Test
  void theWordsStandBesideTheFigureWhileAllOfThemFit() {
    assertEquals(420, both.prefWidth(-1));
    assertEquals(48, both.prefHeight(420));
    layout(420);
    assertEquals(224, words.getLayoutX());
    assertEquals(12, words.getLayoutY(), "they stand level with the middle of the figure");
    assertEquals(1, rows());
  }

  @Test
  void oneWordTooManyMovesAllOfThemBelow() {
    assertEquals(48 + 12 + 24, both.prefHeight(419));
    layout(419);
    assertEquals(0, words.getLayoutX());
    assertEquals(60, words.getLayoutY());
    assertEquals(1, rows());
  }

  @Test
  void belowTheFigureTheyMayWrapAndNothingIsCutOff() {
    assertEquals(48 + 12 + 24 + 8 + 24, both.prefHeight(150));
    layout(150);
    assertEquals(2, rows());
    assertTrue(words.getBoundsInParent().getMaxY() <= both.getHeight());
  }

  @Test
  void withoutWordsOnlyTheFigureTakesRoom() {
    words.getChildren().clear();
    assertEquals(48, both.prefHeight(100));
    assertEquals(48, both.prefHeight(1000));
  }

  private void layout(double width) {
    both.resize(width, both.prefHeight(width));
    both.layout();
  }

  private long rows() {
    return words.getChildren().stream().mapToDouble(Node::getLayoutY).distinct().count();
  }

  private static Region box(double width, double height) {
    Region box = new Region();
    box.setMinSize(width, height);
    box.setPrefSize(width, height);
    box.setMaxSize(width, height);
    return box;
  }
}
