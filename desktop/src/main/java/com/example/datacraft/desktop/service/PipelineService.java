package com.example.datacraft.desktop.service;

import com.example.datacraft.desktop.api.AirflowModels.Dag;
import com.example.datacraft.desktop.api.AirflowModels.DagRun;
import com.example.datacraft.desktop.api.AirflowModels.LogChunk;
import com.example.datacraft.desktop.api.AirflowModels.MonitorPage;
import com.example.datacraft.desktop.api.AirflowModels.Task;
import com.example.datacraft.desktop.api.AirflowModels.TaskInstance;
import com.example.datacraft.desktop.store.ActivityRepository.Level;
import com.example.datacraft.desktop.store.ActivityRepository.Source;
import com.example.datacraft.desktop.store.TriggerRepository;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Airflow for the active profile: DAGs, their runs and tasks, triggering, pausing and task logs.
 * Actions the user takes (trigger, pause, resume) are written to the activity log; reads are not.
 */
public final class PipelineService {

  private final Session session;
  private final ActivityLog activity;

  private final TriggerService triggers;

  public PipelineService(Session session, ActivityLog activity, TriggerRepository repository) {
    this.triggers = new TriggerService(repository, activity, session);
    this.session = session;
    this.activity = activity;
  }

  public Optional<Session.Connection> connection() {
    return session.current();
  }

  public CompletableFuture<MonitorPage<Dag>> dags(Session.Connection connection) {
    return current(connection) ? connection.airflow().dags() : JobService.notConnected();
  }

  /** The runs of a DAG that this connection listed; not read once another one replaced it. */
  public CompletableFuture<List<DagRun>> runs(
      Session.Connection connection, String dagId, int limit) {
    return current(connection)
        ? connection.airflow().runs(dagId, limit)
        : JobService.notConnected();
  }

  public CompletableFuture<List<DagRun>> runs(String dagId, int limit) {
    return call(client -> client.runs(dagId, limit));
  }

  public CompletableFuture<DagRun> run(String dagId, String runId) {
    return call(client -> client.run(dagId, runId));
  }

  public CompletableFuture<List<Task>> tasks(String dagId) {
    return call(client -> client.tasks(dagId));
  }

  public CompletableFuture<MonitorPage<TaskInstance>> taskInstances(String dagId, String runId) {
    return call(client -> client.taskInstances(dagId, runId));
  }

  public boolean current(Session.Connection connection) {
    return connection != null && session.current().orElse(null) == connection;
  }

  public CompletableFuture<LogChunk> log(
      Session.Connection connection,
      String dagId,
      String runId,
      String taskId,
      int mapIndex,
      int tryNumber,
      String next) {
    return current(connection)
        ? connection.airflow().log(dagId, runId, taskId, mapIndex, tryNumber, next)
        : JobService.notConnected();
  }

  public TriggerService triggers() {
    return triggers;
  }

  public CompletableFuture<Void> setPaused(String dagId, boolean paused) {
    String action = paused ? "暂停调度" : "恢复调度";
    return logged(
        call(client -> client.setPaused(dagId, paused)),
        ignored -> "已" + action + " " + dagId,
        ignored -> "",
        action + " " + dagId + " 失败");
  }

  private <T> CompletableFuture<T> call(
      Function<com.example.datacraft.desktop.api.AirflowClient, CompletableFuture<T>> request) {
    return session
        .current()
        .map(connection -> request.apply(connection.airflow()))
        .orElseGet(JobService::notConnected);
  }

  private <T> CompletableFuture<T> logged(
      CompletableFuture<T> action,
      Function<T, String> success,
      Function<T, String> detail,
      String failureText) {
    return action.whenComplete(
        (value, failure) -> {
          if (failure == null) {
            activity.record(
                Level.SUCCESS, Source.AIRFLOW, success.apply(value), detail.apply(value));
          } else {
            activity.record(Level.ERROR, Source.AIRFLOW, failureText, describe(failure));
          }
        });
  }

  /** The sentence a failed Airflow request is shown with. */
  public static String describe(Throwable failure) {
    return Messages.of(ConnectionMonitor.AIRFLOW, failure);
  }
}
