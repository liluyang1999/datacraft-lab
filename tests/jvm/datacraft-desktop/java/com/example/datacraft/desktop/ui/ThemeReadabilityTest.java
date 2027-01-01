package com.example.datacraft.desktop.ui;

import static com.example.datacraft.desktop.ui.FxTesting.onFx;
import static com.example.datacraft.desktop.ui.ThemeContrastTest.minimum;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.ui.theme.Fonts;
import java.util.List;
import java.util.Objects;
import javafx.css.PseudoClass;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Paint;
import javafx.scene.paint.Stop;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ThemeReadabilityTest {
  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @Test
  void focusSurvivesQuietAndPressedStylesWithoutChangingLayout() {
    onFx(
        () -> {
          Button button = new Button("详情");
          button.getStyleClass().add("quiet");
          VBox root = new VBox(button);
          Scene scene = new Scene(root, 320, 180);
          for (String file : List.of("base.css", "light.css", "dark.css")) {
            scene
                .getStylesheets()
                .add(
                    Objects.requireNonNull(
                            ThemeReadabilityTest.class.getResource(
                                "/com/example/datacraft/desktop/theme/" + file))
                        .toExternalForm());
          }
          for (boolean dark : new boolean[] {false, true}) {
            root.pseudoClassStateChanged(PseudoClass.getPseudoClass("dark"), dark);
            root.applyCss();
            root.layout();
            var bounds = button.getLayoutBounds();
            button.pseudoClassStateChanged(PseudoClass.getPseudoClass("focus-visible"), true);
            button.pseudoClassStateChanged(PseudoClass.getPseudoClass("hover"), true);
            root.applyCss();
            var hovered = button.getBackground().getFills().getFirst().getFill();
            button.arm();
            root.applyCss();
            root.layout();
            var armed = button.getBackground().getFills().getFirst().getFill();
            assertNotEquals(hovered, armed, "keyboard press must remain visible under hover");
            assertEquals(bounds, button.getLayoutBounds());
            var stroke = button.getBorder().getStrokes().getFirst();
            assertTrue(stroke.getWidths().getTop() >= 2);
            assertEquals(1.0, assertInstanceOf(Color.class, stroke.getTopStroke()).getOpacity());
            root.pseudoClassStateChanged(PseudoClass.getPseudoClass("high-contrast"), true);
            root.applyCss();
            Color pressed =
                assertInstanceOf(
                    Color.class, button.getBackground().getFills().getFirst().getFill());
            button.disarm();
            root.applyCss();
            assertNotEquals(
                pressed,
                button.getBackground().getFills().getFirst().getFill(),
                "solid high contrast actions also need distinct press feedback");
            button.pseudoClassStateChanged(PseudoClass.getPseudoClass("hover"), false);
            button.pseudoClassStateChanged(PseudoClass.getPseudoClass("focus-visible"), false);
            root.pseudoClassStateChanged(PseudoClass.getPseudoClass("high-contrast"), false);
          }
        });
    FxTesting.assertHealthy();
  }

  @Test
  void figuresAndLatinNamesUseTheBundledFontInsteadOfAFallback() {
    onFx(
        () -> {
          Fonts.load();
          Label name = new Label("csv-profile");
          name.getStyleClass().add("latin");
          Label figure = new Label("82%");
          figure.getStyleClass().add("figure");
          Label small = new Label("48 s");
          small.getStyleClass().add("figure-small");
          Label badge = new Label("3");
          badge.getStyleClass().add("nav-badge");
          VBox root = new VBox(name, figure, small, badge);
          Scene scene = new Scene(root);
          for (String file : List.of("base.css", "light.css")) {
            scene
                .getStylesheets()
                .add(
                    Objects.requireNonNull(
                            ThemeReadabilityTest.class.getResource(
                                "/com/example/datacraft/desktop/theme/" + file))
                        .toExternalForm());
          }
          root.applyCss();
          assertEquals("Barlow Medium", name.getFont().getFamily());
          for (Label each : List.of(figure, small, badge)) {
            assertEquals("Barlow SemiBold", each.getFont().getFamily(), each.getText());
          }
        });
    FxTesting.assertHealthy();
  }

  @Test
  void resolvedTextRemainsReadableWithoutFadingInEitherTheme() {
    onFx(
        () -> {
          Button primary = new Button("触发运行");
          primary.getStyleClass().add("primary");
          Button unavailable = new Button("保存设置");
          unavailable.getStyleClass().add("primary");
          unavailable.setDisable(true);
          Button danger = new Button("清理缓存");
          danger.getStyleClass().add("danger");
          danger.setDisable(true);
          CheckBox choice = new CheckBox("使用 JSON");
          choice.setSelected(true);
          choice.setDisable(true);
          ToggleButton toggle = new ToggleButton("实时模式");
          toggle.setSelected(true);
          VBox segmented = new VBox(toggle);
          segmented.getStyleClass().add("segmented");
          TextField input = new TextField();
          input.setPromptText("请输入名称");
          Label caption = new Label("连接状态");
          caption.getStyleClass().add("caption");
          Label scope = new Label("可见实例  101");
          scope.getStyleClass().add("task-scope");
          VBox root =
              new VBox(8, caption, input, segmented, choice, primary, unavailable, danger, scope);
          root.setStyle("-fx-font-family: '%s';".formatted(Fonts.load()));
          Scene scene = new Scene(root, 360, 310);
          for (String file : List.of("base.css", "light.css", "dark.css")) {
            scene
                .getStylesheets()
                .add(
                    Objects.requireNonNull(
                            ThemeReadabilityTest.class.getResource(
                                "/com/example/datacraft/desktop/theme/" + file))
                        .toExternalForm());
          }
          Stage stage = new Stage();
          stage.setScene(scene);
          stage.show();
          try {
            for (boolean dark : new boolean[] {false, true}) {
              root.pseudoClassStateChanged(PseudoClass.getPseudoClass("dark"), dark);
              root.applyCss();
              root.layout();
              assertEquals(12, caption.getFont().getSize());
              assertEquals(Fonts.load(), caption.getFont().getFamily());
              Text prompt =
                  input.lookupAll(".text").stream()
                      .filter(Text.class::isInstance)
                      .map(Text.class::cast)
                      .filter(text -> input.getPromptText().equals(text.getText()))
                      .findFirst()
                      .orElseThrow();
              readable(prompt.getFill(), input, 5.5, "placeholder");
              readable(scope.getTextFill(), scope, 4.5, "current coverage");
              scope.pseudoClassStateChanged(PseudoClass.getPseudoClass("incomplete"), true);
              root.applyCss();
              readable(scope.getTextFill(), scope, 4.5, "partial or stale coverage");
              scope.pseudoClassStateChanged(PseudoClass.getPseudoClass("incomplete"), false);
              root.applyCss();
              readable(caption.getTextFill(), root, 5.5, "caption");
              readable(toggle.getTextFill(), toggle, 4.5, "selected segment");
              readable(choice.getTextFill(), root, 4.5, "disabled checkbox");
              for (Button disabled : List.of(unavailable, danger)) {
                assertTrue(disabled.isDisabled());
                assertEquals(1, disabled.getOpacity(), "control text is not faded");
                readable(disabled.getTextFill(), disabled, 5.5, "disabled action");
              }
              readable(primary.getTextFill(), primary, 4.5, "primary action");
              primary.pseudoClassStateChanged(PseudoClass.getPseudoClass("hover"), true);
              root.applyCss();
              readable(primary.getTextFill(), primary, 4.5, "hovered primary action");
              primary.arm();
              root.applyCss();
              readable(primary.getTextFill(), primary, 4.5, "pressed primary action");
              primary.disarm();
              primary.pseudoClassStateChanged(PseudoClass.getPseudoClass("hover"), false);
            }
          } finally {
            stage.close();
          }
        });
    FxTesting.assertHealthy();
  }

  private static void readable(Paint text, Region parent, double threshold, String description) {
    var color = assertInstanceOf(Color.class, text);
    var fill = parent.getBackground().getFills().getFirst().getFill();
    if (fill instanceof LinearGradient gradient) {
      for (Stop stop : gradient.getStops()) {
        minimum(color, stop.getColor(), threshold, description);
      }
    } else {
      minimum(color, assertInstanceOf(Color.class, fill), threshold, description);
    }
  }
}
