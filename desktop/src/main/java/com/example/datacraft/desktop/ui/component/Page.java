package com.example.datacraft.desktop.ui.component;

import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.value.ObservableBooleanValue;
import javafx.beans.value.ObservableStringValue;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * The one layout of every page: a centred column of sections, each a plain heading over a sheet.
 * The views fill it in; none of them sets a width, a gap or a surface of its own.
 */
public final class Page {

  /** The column with its insets, which the top bar shares; wider windows keep it centred. */
  public static final double MAX_WIDTH = 1280;

  /** Between two sections. */
  public static final double GAP = 24;

  /** Between two sheets side by side. */
  public static final double GUTTER = 16;

  /** The column a row's picture stands in, so that all names of a page begin on one line. */
  public static final double LEAD = 20;

  /** Between the parts of a row. */
  public static final double ROW_GAP = 12;

  /** The names of rows whose figures stand in columns of their own. */
  public static final double NAME_WIDTH = 220;

  private Page() {}

  /** A page that scrolls as a whole. */
  public static ScrollPane scrolling(Node... sections) {
    VBox content = new VBox(GAP, sections);
    return scrolling(column(content), content);
  }

  /** The part of a page that scrolls beside a fixed list. */
  public static ScrollPane scrollingPart(String styleClass, VBox content) {
    StackPane part = new StackPane(content);
    part.setAlignment(Pos.TOP_CENTER);
    part.getStyleClass().add(styleClass);
    return scrolling(part, content);
  }

  /**
   * The scroll bar lies in the page's side inset: whether it is there or not, the content keeps its
   * width and its right edge stays under that of the top bar.
   */
  private static ScrollPane scrolling(StackPane page, VBox content) {
    ScrollPane scroll = new ScrollPane(page);
    scroll.setFitToWidth(true);
    scroll
        .viewportBoundsProperty()
        .addListener(
            (property, before, viewport) -> {
              double bar = Math.max(0, scroll.getWidth() - viewport.getWidth());
              StackPane.setMargin(content, bar == 0 ? null : new Insets(0, -bar, 0, 0));
            });
    return scroll;
  }

  /** A page that fills the window, with a list that scrolls by itself. */
  public static StackPane column(VBox content) {
    content.setMaxWidth(MAX_WIDTH - 2 * GAP);
    StackPane page = new StackPane(content);
    page.setAlignment(Pos.TOP_CENTER);
    page.getStyleClass().add("view-content");
    return page;
  }

  /** What a section is called, and beside it what belongs to the whole section. */
  public static HBox heading(String title, Node... more) {
    Label name = Controls.label(title, "section-title");
    name.setMinWidth(Region.USE_PREF_SIZE); // what stands beside it gives way, not these words
    return heading(name, more);
  }

  /** A heading whose title changes, such as the name of what is selected. */
  public static HBox heading(Label title, Node... more) {
    HBox heading = Controls.row(8, title);
    heading.getChildren().addAll(more);
    heading.getStyleClass().add("heading");
    return heading;
  }

  /** A heading over what it names; the title is also what a screen reader calls the section. */
  public static VBox section(HBox heading, Node... content) {
    VBox section = new VBox(4, heading);
    section.getChildren().addAll(content);
    if (heading.getChildren().getFirst() instanceof Label title) {
      section.accessibleTextProperty().bind(title.textProperty());
    }
    return section;
  }

  /** A sheet of rows: the rows bring their own side padding, so that their hover fill shows. */
  public static VBox sheet(Node... rows) {
    VBox sheet = new VBox(rows);
    sheet.getStyleClass().add("sheet");
    return sheet;
  }

  /** A sheet of figures or fields, which stand free of its edges. */
  public static VBox roomySheet(double spacing, Node... content) {
    VBox sheet = sheet(content);
    sheet.setSpacing(spacing);
    sheet.getStyleClass().add("roomy");
    return sheet;
  }

  /**
   * The place of a row's picture (a glyph, a ring, a mark), centred in a column of fixed width.
   * Whatever its size, what follows it lines up with every other row.
   */
  public static StackPane lead(Node... picture) {
    StackPane lead = new StackPane(picture);
    lead.setMinWidth(LEAD);
    lead.setPrefWidth(LEAD);
    lead.setMaxWidth(LEAD);
    return lead;
  }

  /** A row of a sheet: the picture, the name, what there is to know about it, what can be done. */
  public static HBox row(Node lead, Node... parts) {
    HBox row = Controls.row(ROW_GAP, lead);
    row.getChildren().addAll(parts);
    return row;
  }

  /** The few words in place of rows that are not there. */
  public static Label note(String text) {
    return Controls.label(text, "note");
  }

  /**
   * The words in place of rows: nothing there yet, still reading, or not readable (the heading says
   * why). A sheet is never left blank.
   */
  public static Label missing(
      String none,
      BooleanBinding empty,
      ObservableBooleanValue loaded,
      ObservableStringValue problem) {
    Label note = collapsing(note(""));
    note.textProperty()
        .bind(
            Bindings.when(Bindings.isNotEmpty(problem))
                .then("暂无数据")
                .otherwise(Bindings.when(loaded).then(none).otherwise("正在读取")));
    note.visibleProperty().bind(empty);
    return note;
  }

  /** Takes part in the layout only while it is visible. */
  public static <T extends Node> T collapsing(T node) {
    node.managedProperty().bind(node.visibleProperty());
    return node;
  }
}
