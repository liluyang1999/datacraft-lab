package com.example.datacraft.desktop.ui.component;

import com.example.datacraft.desktop.util.Formats;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.value.ObservableIntegerValue;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Keeps native accessibility traversal bounded as well as visual scrolling. All retained source
 * lines remain reachable; appends follow the last page without disturbing a reader on an earlier
 * page. Owned and updated on the FX thread, like the source list.
 */
public final class LogPager extends VBox implements AutoCloseable {
  private static final int PAGE_SIZE = 100;

  /** What a cell draws of one line: shaping a megabyte of text holds the window up for a second. */
  private static final int CELL_CHARS = 2_000;

  private static final Pattern LEVEL_FAILED = Pattern.compile("\\S+  (ERROR|CRITICAL)  ");
  private static final Pattern LEVEL_WARNING = Pattern.compile("\\S+  WARN(ING)?  ");
  private static final PseudoClass FAILED = PseudoClass.getPseudoClass("failed");
  private static final PseudoClass WARNING = PseudoClass.getPseudoClass("warning");

  private final ObservableList<String> source;
  private final ObservableIntegerValue omitted;
  private final ListView<String> lines = new ListView<>(FXCollections.observableArrayList());
  private final Label position = Controls.label("", "caption");
  // Lines and pages count from the start of the log, so that a page keeps its lines when the
  // oldest ones are dropped: the lines from `from` up to `to` are kept.
  private int page;
  private int from;
  private int to;
  private final Button first = Controls.button("首页", () -> go(firstPage()));
  private final Button previous = Controls.button("上一页", () -> go(page - 1));
  private final Button next = Controls.button("下一页", () -> go(page + 1));
  private final Button last = Controls.button("末页", () -> go(lastPage()));
  private final ListChangeListener<String> changed = change -> refresh();

  public LogPager(ObservableList<String> source) {
    this(source, new SimpleIntegerProperty(), Controls::copy);
  }

  /**
   * Lines count from the start of the log, also when its {@code omitted} first ones are no longer
   * kept. Hands everything that is kept, not just the page shown, to {@code copy}.
   */
  public LogPager(
      ObservableList<String> source, ObservableIntegerValue omitted, Consumer<String> copy) {
    this.source = source;
    this.omitted = omitted;
    getStyleClass().add("log-pager");
    setSpacing(8);
    lines.getStyleClass().add("log-view");
    lines.setAccessibleText("本页日志");
    lines.setCellFactory(
        view ->
            new ListCell<>() {
              @Override
              protected void updateItem(String line, boolean empty) {
                super.updateItem(line, empty);
                setText(empty ? null : shown(line));
                // The level stands between the time and the message.
                pseudoClassStateChanged(FAILED, !empty && LEVEL_FAILED.matcher(line).lookingAt());
                pseudoClassStateChanged(WARNING, !empty && LEVEL_WARNING.matcher(line).lookingAt());
              }
            });
    position.setMaxWidth(Double.MAX_VALUE);
    position.setAlignment(Pos.CENTER);
    HBox.setHgrow(position, Priority.ALWAYS);
    Button copyAll =
        Controls.iconButton(
            Icons.of(Icons.Glyph.COPY, 16), "复制已读日志", () -> copy.accept(String.join("\n", source)));
    copyAll.disableProperty().bind(Bindings.isEmpty(source));
    for (Button step : List.of(first, previous, next, last)) {
      step.managedProperty().bind(step.visibleProperty());
    }
    getChildren()
        .addAll(
            lines, Controls.row(6, first, previous, position, next, last, Controls.flush(copyAll)));
    VBox.setVgrow(lines, Priority.ALWAYS);
    source.addListener(changed);
    refresh();
  }

  private static String shown(String line) {
    String text = Formats.logLine(line, ZoneId.systemDefault());
    if (text.length() <= CELL_CHARS) {
      return text;
    }
    boolean split = Character.isHighSurrogate(text.charAt(CELL_CHARS - 1));
    return text.substring(0, split ? CELL_CHARS - 1 : CELL_CHARS) + "…（复制可看全文）";
  }

  public ListView<String> lines() {
    return lines;
  }

  public int lineCount() {
    return to - from;
  }

  private int firstPage() {
    return from / PAGE_SIZE;
  }

  private int lastPage() {
    return Math.max(from, to - 1) / PAGE_SIZE;
  }

  private void refresh() {
    boolean following = page == lastPage();
    from = omitted.get();
    to = from + source.size();
    page = following ? lastPage() : Math.clamp(page, firstPage(), lastPage());
    render();
    if (following && to > from) {
      lines.scrollTo(lines.getItems().size() - 1);
    }
  }

  private void go(int target) {
    page = Math.clamp(target, firstPage(), lastPage());
    render();
    lines.scrollTo(page == lastPage() ? lines.getItems().size() - 1 : 0);
  }

  private void render() {
    int start = Math.max(from, page * PAGE_SIZE);
    int end = Math.min((page + 1) * PAGE_SIZE, to);
    var visible = source.subList(start - from, end - from);
    if (!lines.getItems().equals(visible)) {
      lines.getItems().setAll(visible);
    }
    boolean paged = lastPage() > firstPage();
    for (Button step : List.of(first, previous, next, last)) {
      step.setVisible(paged);
    }
    String range = (paged ? (start + 1) + "–" + end + " / " : "") + to + " 行";
    position.setText(from == 0 ? range : range + "，已省略前 " + from + " 行");
    first.setDisable(page == firstPage());
    previous.setDisable(page == firstPage());
    next.setDisable(page == lastPage());
    last.setDisable(page == lastPage());
  }

  @Override
  public void close() {
    source.removeListener(changed);
  }
}
