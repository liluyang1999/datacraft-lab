package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.service.Messages;
import com.example.datacraft.desktop.store.ActivityRepository.Entry;
import com.example.datacraft.desktop.store.ActivityRepository.Level;
import com.example.datacraft.desktop.store.ActivityRepository.Source;
import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.Icons.Glyph;
import com.example.datacraft.desktop.ui.component.Page;
import com.example.datacraft.desktop.ui.component.Tones;
import com.example.datacraft.desktop.ui.shell.Dialogs;
import com.example.datacraft.desktop.ui.shell.Toasts;
import com.example.datacraft.desktop.util.Formats;
import com.example.datacraft.desktop.util.Fx;
import com.example.datacraft.desktop.viewmodel.ActivityModel;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/** 活动: what happened, newest first, one line each; the selected entry shows its details. */
public final class ActivityView implements View {

  /** The filter choices; ALL stands for "every source". */
  private enum Filter {
    ALL(null, "全部"),
    ENGINE(Source.ENGINE, "引擎"),
    AIRFLOW(Source.AIRFLOW, "Airflow"),
    APP(Source.APP, "应用");

    final Source source;
    final String label;

    Filter(Source source, String label) {
      this.source = source;
      this.label = label;
    }
  }

  private final ActivityModel model;
  private final Node root;

  public ActivityView(ActivityModel model, Clock clock, Dialogs dialogs, Toasts toasts) {
    this.model = model;
    ObjectProperty<Filter> filter = new SimpleObjectProperty<>(Filter.ALL);
    filter.addListener((property, before, now) -> model.filter().set(now.source));
    HBox filters =
        Controls.segmented(
            List.of(Filter.values()),
            Arrays.stream(Filter.values()).map(choice -> choice.label).toList(),
            List.of(Glyph.ALL, Glyph.ENGINE, Glyph.AIRFLOW, Glyph.APP),
            filter);

    var clear =
        Controls.button(
            "清除",
            () -> {
              if (dialogs.confirm("清除活动记录", "删除本机保存的全部活动记录？连接配置与设置不受影响。", "清除")) {
                model
                    .clear()
                    .exceptionally(
                        failure -> {
                          Fx.UI.execute(() -> toasts.failure(Messages.of("清除活动", failure)));
                          return null;
                        });
              }
            },
            "danger");
    clear.setGraphic(Icons.of(Glyph.TRASH, 16));
    clear.disableProperty().bind(Bindings.isEmpty(model.entries()));
    HBox header = Controls.row(8, filters, Controls.grow(), Controls.flush(clear));

    ListView<Entry> list = new ListView<>(model.visibleEntries());
    list.getStyleClass().add("activity-list");
    list.setCellFactory(view -> new EntryCell(clock));
    Label empty = new Label();
    empty
        .textProperty()
        .bind(
            Bindings.when(model.problem().isNotEmpty())
                .then("活动读取失败")
                .otherwise(
                    Bindings.when(Bindings.isEmpty(model.entries()))
                        .then("还没有活动")
                        .otherwise("没有匹配的活动")));
    VBox placeholder = new VBox(12, Icons.of(Glyph.ACTIVITY, 36), empty);
    placeholder.setAlignment(javafx.geometry.Pos.CENTER);
    placeholder.getStyleClass().add("placeholder-art");
    list.setPlaceholder(placeholder);
    VBox.setVgrow(list, Priority.ALWAYS);

    var detail = new SimpleStringProperty("");
    Label selectedText = Controls.compactLabel("", "secondary");
    HBox.setHgrow(selectedText, Priority.ALWAYS);
    var showDetail = Controls.details("查看详情", "活动详情", detail, dialogs::details);
    HBox detailBox = Controls.row(12, selectedText, showDetail);
    detailBox.getStyleClass().add("detail-bar");
    list.getSelectionModel()
        .selectedItemProperty()
        .addListener(
            (property, before, entry) -> {
              boolean show = entry != null;
              selectedText.setText(show ? entry.text() : "");
              detail.set(
                  show
                      ? source(entry.source())
                          + " · "
                          + Formats.when(entry.at(), clock.instant(), ZoneId.systemDefault())
                          + "\n\n"
                          + entry.text()
                          + (entry.detail().isBlank() ? "" : "\n\n" + entry.detail())
                      : "");
              detailBox.setVisible(show);
              detailBox.setManaged(show);
            });
    detailBox.setVisible(false);
    detailBox.setManaged(false);

    VBox sheet = Page.sheet(list, detailBox);
    VBox.setVgrow(sheet, Priority.ALWAYS);
    root = Page.column(new VBox(12, header, sheet));
  }

  static String tone(Level level) {
    return switch (level) {
      case INFO -> "running";
      case SUCCESS -> "success";
      case WARNING -> "warning";
      case ERROR -> "failed";
    };
  }

  static Glyph glyph(Source source) {
    return switch (source) {
      case ENGINE -> Glyph.ENGINE;
      case AIRFLOW -> Glyph.AIRFLOW;
      case APP -> Glyph.APP;
    };
  }

  static String source(Source source) {
    return switch (source) {
      case ENGINE -> "引擎";
      case AIRFLOW -> "Airflow";
      case APP -> "应用";
    };
  }

  /** As a log is read: the source's glyph in the entry's tone, when it was, what happened. */
  private static final class EntryCell extends ListCell<Entry> {
    /** Wide enough for the time of another day, {@code 10-26 18:05}. */
    private static final double TIME_WIDTH = 80;

    private final Clock clock;
    private final StackPane glyph = Page.lead();
    private final Label time = Controls.label("", "secondary", "latin");
    private final Label text = Controls.compactLabel("", "");
    private final HBox row = Page.row(glyph, time, text);
    private final Tooltip tip = Controls.tip("");

    EntryCell(Clock clock) {
      this.clock = clock;
      setPrefWidth(0);
      glyph.getStyleClass().add("activity-glyph");
      time.setMinWidth(TIME_WIDTH);
      text.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
      text.setMinWidth(0);
      HBox.setHgrow(text, Priority.ALWAYS);
    }

    @Override
    protected void updateItem(Entry entry, boolean empty) {
      super.updateItem(entry, empty);
      if (empty || entry == null) {
        setGraphic(null);
        setTooltip(null);
        return;
      }
      time.setText(Formats.when(entry.at(), clock.instant(), ZoneId.systemDefault()));
      glyph.getChildren().setAll(Icons.of(glyph(entry.source()), 18));
      glyph.getStyleClass().removeAll(Tones.ALL);
      glyph.getStyleClass().add(tone(entry.level()));
      tip.setText(source(entry.source()) + " · " + Formats.preview(entry.text(), 80));
      setTooltip(tip);
      text.setText(entry.text());
      text.getStyleClass().removeAll("text-failed", "text-warning");
      if (entry.level() == Level.ERROR) {
        text.getStyleClass().add("text-failed");
      } else if (entry.level() == Level.WARNING) {
        text.getStyleClass().add("text-warning");
      }
      setGraphic(row);
    }
  }

  @Override
  public Node node() {
    return root;
  }

  @Override
  public void shown() {
    model.shown();
  }

  @Override
  public void refresh() {
    model.refresh();
  }
}
