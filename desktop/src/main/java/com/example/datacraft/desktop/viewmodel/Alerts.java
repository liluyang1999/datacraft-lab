package com.example.datacraft.desktop.viewmodel;

import com.example.datacraft.desktop.api.AirflowModels.ActiveTask;
import com.example.datacraft.desktop.api.AirflowModels.ImportError;
import com.example.datacraft.desktop.api.AirflowModels.MonitorPage;
import com.example.datacraft.desktop.api.AirflowModels.Pool;
import com.example.datacraft.desktop.api.EngineModels.Status;
import com.example.datacraft.desktop.service.BackendStatus;
import com.example.datacraft.desktop.service.ConnectionMonitor;
import com.example.datacraft.desktop.service.MonitorService.Live;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The things that need a person's attention now, derived from the backends' status and the last
 * live data: a backend that is down or refuses the credentials, DAG files that fail to parse, a
 * full pool with tasks waiting, tasks waiting for a retry, and engine runs turned away. A pure
 * function of its inputs; failures come before warnings, then the order of the rules.
 */
public final class Alerts {

  /** How serious an alert is. */
  public enum Level {
    FAILED,
    WARNING
  }

  /** Where an alert's action leads. */
  public enum Target {
    SETTINGS,
    PIPELINE,
    MONITOR
  }

  /**
   * One alert: a stable key (so the row stays while its numbers change), a short title, the full
   * detail for the tooltip and the details dialog, and where its action leads.
   */
  public record Alert(
      String key,
      Level level,
      String title,
      String detail,
      Target target,
      Optional<String> dagId) {}

  private Alerts() {}

  /**
   * @param rejectedRecently runs the engine turned away within the last minutes (the model tracks
   *     increases of its counter), 0 when none
   */
  public static List<Alert> of(
      BackendStatus engine, BackendStatus airflow, Optional<Live> live, long rejectedRecently) {
    List<Alert> alerts = new ArrayList<>();
    backend(alerts, "engine", ConnectionMonitor.ENGINE, engine);
    backend(alerts, "airflow", ConnectionMonitor.AIRFLOW, airflow);
    live.ifPresent(
        data -> {
          incomplete(alerts, data);
          data.importErrors().value().ifPresent(errors -> importErrors(alerts, errors));
          data.pools().value().ifPresent(pools -> pools(alerts, pools));
          data.tasks().value().ifPresent(tasks -> taskAlerts(alerts, tasks));
          data.engine().value().ifPresent(status -> rejected(alerts, status, rejectedRecently));
        });
    alerts.sort(Comparator.comparing(Alert::level));
    return List.copyOf(alerts);
  }

  private static void backend(List<Alert> alerts, String key, String name, BackendStatus status) {
    switch (status.state()) {
      case DOWN ->
          alerts.add(
              new Alert(
                  key + ":down",
                  Level.FAILED,
                  name + " 不可达",
                  status.summary(),
                  Target.SETTINGS,
                  Optional.empty()));
      case UNAUTHORIZED ->
          alerts.add(
              new Alert(
                  key + ":unauthorized",
                  Level.FAILED,
                  name + " 认证失败",
                  status.summary(),
                  Target.SETTINGS,
                  Optional.empty()));
      case DEGRADED ->
          alerts.add(
              new Alert(
                  key + ":degraded",
                  Level.WARNING,
                  name + " 状态异常",
                  status.summary(),
                  Target.MONITOR,
                  Optional.empty()));
      default -> {}
    }
  }

  private static void incomplete(List<Alert> alerts, Live data) {
    List<String> missing = new ArrayList<>();
    if (!data.engine().present() && !data.engine().unsupported()) {
      missing.add("引擎");
    }
    if (!data.tasks().present()) {
      missing.add("任务");
    }
    if (!data.pools().present()) {
      missing.add("资源池");
    }
    if (!data.importErrors().present()) {
      missing.add("DAG 导入");
    }
    if (!missing.isEmpty()) {
      alerts.add(
          new Alert(
              "incomplete",
              Level.WARNING,
              "部分数据未更新",
              String.join("、", missing) + "暂不可用，已有数据保留上次结果。",
              Target.MONITOR,
              Optional.empty()));
    }
  }

  private static void importErrors(List<Alert> alerts, MonitorPage<ImportError> page) {
    coverage(alerts, page, "import", "导入错误");
    List<ImportError> errors = page.rows();
    if (errors.isEmpty()) {
      return;
    }
    List<String> files = errors.stream().map(ImportError::filename).toList();
    alerts.add(
        new Alert(
            "import-errors",
            Level.FAILED,
            (page.complete() ? "" : "已显示 ") + errors.size() + " 个 DAG 文件无法解析",
            String.join("\n", files),
            Target.MONITOR,
            Optional.empty()));
  }

  private static void pools(List<Alert> alerts, MonitorPage<Pool> page) {
    coverage(alerts, page, "pool", "资源池");
    for (Pool pool : page.rows()) {
      if (pool.exhausted()) {
        alerts.add(
            new Alert(
                "pool:" + pool.name(),
                Level.WARNING,
                "资源池 " + pool.name() + " 已满",
                "共 "
                    + pool.slots()
                    + " 个槽位，运行 "
                    + pool.running()
                    + "，排队 "
                    + pool.waiting()
                    + "，空闲 0。",
                Target.MONITOR,
                Optional.empty()));
      }
    }
  }

  static String coverageDetail(MonitorPage<?> page) {
    if (page.complete()) {
      return "";
    }
    return page.totalEntries().isPresent()
        ? "显示 " + page.rows().size() + " / " + page.totalEntries().getAsLong() + " 条，未显示的条目可能还有异常。"
        : "已读取 " + page.rows().size() + " 条，Airflow 未提供有效总数。";
  }

  private static void coverage(List<Alert> alerts, MonitorPage<?> page, String key, String title) {
    if (!page.complete()) {
      alerts.add(
          new Alert(
              key + "-coverage",
              Level.WARNING,
              title + "覆盖不完整",
              coverageDetail(page),
              Target.MONITOR,
              Optional.empty()));
    }
  }

  private static void taskAlerts(List<Alert> alerts, MonitorPage<ActiveTask> page) {
    coverage(alerts, page, "task", "任务");
    waiting(alerts, page, "up_for_retry", "retries", "等待重试");
    waiting(alerts, page, "awaiting_input", "human-input", "等待人工输入");
  }

  private static void waiting(
      List<Alert> alerts, MonitorPage<ActiveTask> page, String state, String key, String title) {
    List<ActiveTask> matches =
        page.rows().stream().filter(task -> state.equals(task.state())).toList();
    if (matches.isEmpty()) {
      return;
    }
    List<String> names =
        matches.stream()
            .map(
                task ->
                    task.dagId()
                        + " · "
                        + task.taskId()
                        + (task.mapIndex() < 0 ? "" : "[" + task.mapIndex() + "]")
                        + " · "
                        + task.runId())
            .toList();
    String dagId = matches.getFirst().dagId();
    boolean oneDag = matches.stream().allMatch(task -> task.dagId().equals(dagId));
    alerts.add(
        new Alert(
            key,
            Level.WARNING,
            (page.complete() ? "" : "已显示 ") + matches.size() + " 个任务" + title,
            String.join("\n", names),
            oneDag ? Target.PIPELINE : Target.MONITOR,
            oneDag ? Optional.of(dagId) : Optional.empty()));
  }

  private static void rejected(List<Alert> alerts, Status status, long fresh) {
    if (fresh > 0) {
      alerts.add(
          new Alert(
              "engine:rejected",
              Level.WARNING,
              "引擎拒绝了 " + fresh + " 次运行",
              "同时运行数已达上限 " + status.maxConcurrentRuns() + "，新的运行请求被拒绝。稍后再试，或提高引擎的并发上限。",
              Target.MONITOR,
              Optional.empty()));
    }
  }
}
