package com.example.datacraft.desktop.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.service.JobCatalog;
import com.example.datacraft.desktop.ui.component.ParamEditor;
import com.example.datacraft.desktop.viewmodel.ParamRow;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URL;
import java.util.stream.Stream;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.css.PseudoClass;
import javafx.scene.AccessibleAction;
import javafx.scene.AccessibleAttribute;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ParamEditorTest {

  private final JobCatalog catalog = JobCatalog.bundled(new ObjectMapper());

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @Test
  void textParametersExposeTheirEditedValueAndASeparateLabel() {
    FxTesting.onFx(
        () -> {
          ParamRow row =
              ParamRow.known(catalog.job("echo").orElseThrow().param("message").orElseThrow());
          ParamEditor editor = editor(row);
          TextField field = FxTesting.find(editor, TextField.class).getFirst();
          field.setText("原生中文 input");
          assertEquals("原生中文 input", field.queryAccessibleAttribute(AccessibleAttribute.TEXT));
          assertEquals(
              "message", label(field.queryAccessibleAttribute(AccessibleAttribute.LABELED_BY)));
          field.executeAccessibleAction(AccessibleAction.SET_TEXT, "另一个值");
          assertEquals("另一个值", row.value().get());
          assertEquals("另一个值", field.queryAccessibleAttribute(AccessibleAttribute.TEXT));
        });
    FxTesting.assertHealthy();
  }

  @Test
  void choiceParametersExposeTheirSelectionAndASeparateLabel() {
    FxTesting.onFx(
        () -> {
          ParamRow row =
              ParamRow.known(
                  catalog.job("csv-to-parquet").orElseThrow().param("mode").orElseThrow());
          ParamEditor editor = editor(row);
          ComboBox<?> field = FxTesting.find(editor, ComboBox.class).getFirst();
          row.value().set("append");
          assertEquals("append", field.queryAccessibleAttribute(AccessibleAttribute.TEXT));
          assertEquals(
              "mode", label(field.queryAccessibleAttribute(AccessibleAttribute.LABELED_BY)));
          row.value().set("");
          assertEquals("默认 overwrite", field.queryAccessibleAttribute(AccessibleAttribute.TEXT));
        });
    FxTesting.assertHealthy();
  }

  @Test
  void aChoiceLeftAtItsDefaultIsToldApartFromTheSameValueChosen() {
    FxTesting.onFx(
        () -> {
          ParamRow row =
              ParamRow.known(
                  catalog.job("csv-to-parquet").orElseThrow().param("mode").orElseThrow());
          ComboBox<?> field = FxTesting.find(editor(row), ComboBox.class).getFirst();
          PseudoClass unset = PseudoClass.getPseudoClass("unset");
          assertTrue(field.getPseudoClassStates().contains(unset));
          row.value().set("overwrite");
          assertFalse(field.getPseudoClassStates().contains(unset));
          row.value().set("");
          assertTrue(field.getPseudoClassStates().contains(unset));
        });
    FxTesting.assertHealthy();
  }

  @Test
  void anAddedParameterLeavesTheOtherFieldsAsWideAsTheForm() {
    FxTesting.onFx(
        () -> {
          ObservableList<ParamRow> rows =
              FXCollections.observableArrayList(
                  ParamRow.known(catalog.job("echo").orElseThrow().param("message").orElseThrow()));
          ParamEditor editor = editor(rows);
          assertEquals(600, rightEdge(editor, field(editor, 0)), 0.5);
          rows.add(ParamRow.custom());
          editor.applyCss();
          editor.layout();
          assertEquals(600, rightEdge(editor, field(editor, 0)), 0.5, "the known field");
          Button remove =
              FxTesting.find(editor, Button.class).stream()
                  .filter(button -> "移除参数".equals(button.getAccessibleText()))
                  .findFirst()
                  .orElseThrow();
          assertEquals(
              600, rightEdge(editor, remove.getGraphic()), 1, "the cross ends where the form ends");
        });
    FxTesting.assertHealthy();
  }

  private static TextField field(ParamEditor editor, int index) {
    return FxTesting.find(editor, TextField.class).get(index);
  }

  private static double rightEdge(ParamEditor editor, Node node) {
    return editor.sceneToLocal(node.localToScene(node.getLayoutBounds())).getMaxX();
  }

  private static ParamEditor editor(ParamRow row) {
    return editor(FXCollections.observableArrayList(row));
  }

  private static ParamEditor editor(ObservableList<ParamRow> rows) {
    ParamEditor editor = new ParamEditor(rows, () -> {}, ignored -> {});
    Scene scene = new Scene(editor, 600, 400);
    scene
        .getStylesheets()
        .addAll(
            Stream.of("light", "base")
                .map(name -> "/com/example/datacraft/desktop/theme/" + name + ".css")
                .map(ParamEditor.class::getResource)
                .map(URL::toExternalForm)
                .toList());
    editor.applyCss();
    editor.layout();
    return editor;
  }

  private static String label(Object value) {
    return assertInstanceOf(Label.class, value).getText();
  }
}
