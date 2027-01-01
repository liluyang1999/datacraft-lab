package com.example.datacraft.desktop.ui.component;

import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.layout.Region;

/**
 * A figure with its few words: beside it while both fit in one line, otherwise below it as a whole,
 * so that no single word is left alone in a second line.
 */
public final class Beside extends Region {

  private static final double ACROSS = 24;
  private static final double BELOW = 12;

  private final Region figure;
  private final Region words;

  /** The figure keeps its size; {@code words} may wrap once they stand below it. */
  public Beside(Region figure, Region words) {
    this.figure = figure;
    this.words = words;
    getChildren().addAll(figure, words);
  }

  @Override
  public Orientation getContentBias() {
    return Orientation.HORIZONTAL;
  }

  /** What the words need in one line; a flow pane itself only answers with its wrapping length. */
  private double lineWidth() {
    double width = 0;
    int count = 0;
    for (Node word : words.getChildrenUnmodifiable()) {
      if (word.isManaged()) {
        width += word.prefWidth(-1);
        count++;
      }
    }
    double gap = words instanceof javafx.scene.layout.FlowPane flow ? flow.getHgap() : 0;
    return Math.ceil(width + Math.max(0, count - 1) * gap);
  }

  private boolean inOneLine(double width) {
    return figure.prefWidth(-1) + ACROSS + lineWidth() <= width;
  }

  @Override
  protected double computeMinWidth(double height) {
    return getInsets().getLeft() + figure.minWidth(-1) + getInsets().getRight();
  }

  @Override
  protected double computePrefWidth(double height) {
    Insets insets = getInsets();
    return insets.getLeft() + figure.prefWidth(-1) + ACROSS + lineWidth() + insets.getRight();
  }

  @Override
  protected double computeMinHeight(double width) {
    return computePrefHeight(width);
  }

  @Override
  protected double computePrefHeight(double width) {
    Insets insets = getInsets();
    double inner = width < 0 ? Double.MAX_VALUE : width - insets.getLeft() - insets.getRight();
    double high = figure.prefHeight(-1);
    double content =
        words.getChildrenUnmodifiable().isEmpty()
            ? high
            : inOneLine(inner)
                ? Math.max(high, words.prefHeight(lineWidth()))
                : high + BELOW + words.prefHeight(inner);
    return insets.getTop() + content + insets.getBottom();
  }

  @Override
  protected void layoutChildren() {
    Insets insets = getInsets();
    double left = insets.getLeft();
    double top = insets.getTop();
    double width = getWidth() - left - insets.getRight();
    double high = figure.prefHeight(-1);
    double wide = figure.prefWidth(-1);
    figure.resizeRelocate(left, top, wide, high);
    if (inOneLine(width)) {
      double line = lineWidth();
      double wordsHigh = words.prefHeight(line);
      // Level with the middle of the figure: the sheet then has the same room above and below both.
      words.resizeRelocate(
          snapPositionX(left + wide + ACROSS),
          snapPositionY(top + Math.max(0, high - wordsHigh) / 2),
          line,
          wordsHigh);
    } else {
      words.resizeRelocate(left, snapPositionY(top + high + BELOW), width, words.prefHeight(width));
    }
  }
}
