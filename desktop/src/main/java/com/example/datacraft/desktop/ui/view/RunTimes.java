package com.example.datacraft.desktop.ui.view;

import com.example.datacraft.desktop.api.AirflowModels.DagRun;
import com.example.datacraft.desktop.util.Formats;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/** Airflow run_after is a scheduling boundary, never a measurement of when execution started. */
final class RunTimes {
  private RunTimes() {}

  private static String missingStart(DagRun run) {
    return "queued".equals(run.state()) ? "未开始" : "开始未知";
  }

  static String compact(DagRun run, Instant now) {
    return run.startDate()
        .map(at -> "开始 " + Formats.when(at, now, ZoneId.systemDefault()))
        .orElseGet(() -> missingStart(run));
  }

  static String elapsed(DagRun run, Instant now) {
    return run.startDate()
        .filter(at -> !at.isAfter(now))
        .map(at -> Formats.ago(at, now))
        .orElseGet(() -> run.startDate().isPresent() ? "时钟偏差" : missingStart(run));
  }

  static String details(DagRun run, ZoneId zone) {
    return "本地时区  "
        + zone.getId()
        + "\n\n实际开始  "
        + exact(run.startDate(), zone, missingStart(run))
        + "\n\n最早调度  "
        + exact(run.runAfter(), zone, "未知")
        + "\n\n进入队列  "
        + exact(run.queuedAt(), zone, "未知")
        + "\n\n结束  "
        + exact(run.endDate(), zone, "暂无")
        + "\n\n运行 ID  "
        + run.runId();
  }

  private static String exact(Optional<Instant> at, ZoneId zone, String missing) {
    return at.map(
            instant ->
                DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(zone))
                    + "\nUTC  "
                    + instant)
        .orElse(missing);
  }
}
