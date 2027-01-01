package com.example.datacraft.desktop.ui;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.Test;

class ThemeContrastTest {
  @Test
  void lightTextTokensRemainReadableOnTheirSurfaces() throws IOException {
    check("light");
  }

  @Test
  void darkTextTokensRemainReadableOnTheirSurfaces() throws IOException {
    check("dark");
  }

  private static void check(String theme) throws IOException {
    Map<String, Color> colors = new HashMap<>();
    try (var input =
        ThemeContrastTest.class.getResourceAsStream(
            "/com/example/datacraft/desktop/theme/" + theme + ".css")) {
      assertNotNull(input);
      var tokens =
          Pattern.compile("(-[\\w-]+):\\s*(#[0-9a-fA-F]{6});")
              .matcher(new String(input.readAllBytes(), StandardCharsets.UTF_8));
      while (tokens.find()) {
        colors.put(tokens.group(1), Color.web(tokens.group(2)));
      }
    }
    contrast(colors, "-fx-prompt-text-fill", "-fx-control-inner-background");
    contrast(colors, "-fx-selection-bar-text", "-fx-selection-bar");
    minimum(colors.get("-dc-prompt"), colors.get("-dc-surface"), 5.5, "placeholder");
    for (String surface :
        List.of(
            "paper",
            "surface",
            "surface-hover",
            "surface-selected",
            "fill",
            "fill-hover",
            "fill-pressed")) {
      contrast(colors, "-dc-text", "-dc-" + surface);
      contrast(colors, "-dc-text-secondary", "-dc-" + surface);
    }
    // The chosen part of a segmented control, and a tooltip, which is the page inverted.
    contrast(colors, "-dc-text", "-dc-thumb");
    contrast(colors, "-dc-surface", "-dc-text");
    for (String tone : List.of("success", "failed", "warning")) {
      contrast(colors, "-dc-" + tone + "-text", "-dc-" + tone + "-wash");
      contrast(colors, "-dc-" + tone + "-text", "-dc-surface");
      contrast(colors, "-dc-" + tone + "-text", "-dc-paper");
    }
    for (String state : List.of("ink", "ink-hover", "ink-pressed")) {
      contrast(colors, "-dc-on-ink", "-dc-" + state);
    }
    contrast(colors, "-dc-accent-text", "-dc-surface-selected");
    contrast(colors, "-dc-on-badge", "-dc-badge");
    for (String surface : List.of("paper", "surface", "fill")) {
      minimum(colors.get("-dc-focus"), colors.get("-dc-" + surface), 3, "focus on " + surface);
    }
  }

  private static void contrast(Map<String, Color> colors, String foreground, String background) {
    Color front = colors.get(foreground);
    Color back = colors.get(background);
    assertNotNull(front, foreground);
    assertNotNull(back, background);
    minimum(front, back, 4.5, foreground + " on " + background);
  }

  static void minimum(Color front, Color back, double threshold, String description) {
    double a = luminance(front);
    double b = luminance(back);
    double ratio = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    assertTrue(ratio >= threshold, description + " has contrast " + ratio);
  }

  private static double luminance(Color color) {
    return 0.2126 * linear(color.getRed())
        + 0.7152 * linear(color.getGreen())
        + 0.0722 * linear(color.getBlue());
  }

  private static double linear(double value) {
    return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
  }
}
