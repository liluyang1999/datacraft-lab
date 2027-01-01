package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.ui.component.StatusRing;
import com.example.datacraft.desktop.ui.component.Tones;
import com.example.datacraft.desktop.viewmodel.DagRow;
import com.example.datacraft.desktop.viewmodel.Labels;
import java.time.Instant;
import javafx.scene.control.Label;

/** How a lane says what became of its DAG's newest run, the same in both views that have lanes. */
final class LastRun {

  private LastRun() {}

  static void show(DagRow dag, StatusRing ring, Label ago, Instant now) {
    dag.latest()
        .ifPresentOrElse(
            run -> {
              ring.set(Tones.of(run.tone()), "上次" + Labels.state(run.state()));
              ago.setText(RunTimes.elapsed(run, now));
            },
            () -> {
              String none = dag.runsKnown() ? "还没有运行" : "运行未知";
              ring.set("none", none);
              ago.setText(none);
            });
  }

  /** The lane in words, for a screen reader: its name, the last outcome and when. */
  static String describe(DagRow dag, StatusRing ring, Label ago) {
    String state = ring.getAccessibleText();
    return dag.dag().displayName()
        + "，"
        + (state == null || state.equals(ago.getText()) ? "" : state + " ")
        + ago.getText()
        + (dag.dag().paused() ? "，已暂停" : "");
  }
}
