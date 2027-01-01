package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.ui.component.Controls;
import com.example.datacraft.desktop.ui.component.Icons;
import com.example.datacraft.desktop.ui.component.Icons.Glyph;
import com.example.datacraft.desktop.ui.component.Page;
import com.example.datacraft.desktop.ui.component.RunBars;
import com.example.datacraft.desktop.ui.component.StatusRing;
import com.example.datacraft.desktop.viewmodel.DagRow;
import com.example.datacraft.desktop.viewmodel.Labels;
import java.time.Instant;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;

/**
 * One pipeline as a row, the same wherever pipelines are listed: how it is scheduled, its name, its
 * newest runs as bars, what became of the last one, and a button that triggers it. A click on the
 * row opens the pipeline.
 */
class Lane extends HBox {

  private final StackPane schedule = Page.lead();
  private final Tooltip scheduleTip = new Tooltip();
  private final Label name = Controls.compactLabel("", "name", "latin");
  private final RunBars bars;
  private final StatusRing last = StatusRing.dot();
  private final Label ago = Controls.label("", "secondary");
  private final Button play;
  private DagRow dag;

  Lane(int runs, Consumer<DagRow> open, Consumer<DagRow> trigger) {
    super(Page.ROW_GAP);
    setAlignment(Pos.CENTER_LEFT);
    getStyleClass().add("lane");
    Tooltip.install(schedule, scheduleTip);
    name.setMinWidth(80);
    name.setPrefWidth(Page.NAME_WIDTH);
    name.setMaxWidth(Page.NAME_WIDTH);
    bars = RunBars.compact(runs);
    ago.setMinWidth(88);
    play =
        Controls.flush(Controls.iconButton(Icons.of(Glyph.PLAY), "触发运行", () -> ifShown(trigger)));
    play.addEventHandler(MouseEvent.MOUSE_CLICKED, MouseEvent::consume);
    getChildren().addAll(schedule, name, bars, last, ago, Controls.grow(), play);
    Controls.activatable(this, () -> ifShown(open));
  }

  /** Places what a view adds of its own before the trigger button. */
  final void addBeforeTrigger(Node node) {
    getChildren().add(getChildren().size() - 1, node);
  }

  final DagRow dag() {
    return dag;
  }

  private void ifShown(Consumer<DagRow> action) {
    if (dag != null) {
      action.accept(dag);
    }
  }

  void show(DagRow shown, Instant now) {
    dag = shown;
    String timetable = shown.dag().schedule();
    boolean manual = timetable == null || timetable.isBlank();
    schedule.getChildren().setAll(Icons.of(manual ? Glyph.MANUAL : Glyph.CLOCK, 18));
    scheduleTip.setText(Labels.schedule(timetable));
    name.setText(shown.dag().displayName());
    bars.set(Segments.ofDagRuns(shown.runs(), now));
    LastRun.show(shown, last, ago, now);
    setAccessibleText(LastRun.describe(shown, last, ago));
    // One button like it in every row: its name has to say which pipeline it starts.
    play.setAccessibleText("触发运行 " + shown.dag().displayName());
    Controls.styled(this, "paused", shown.dag().paused());
  }
}
