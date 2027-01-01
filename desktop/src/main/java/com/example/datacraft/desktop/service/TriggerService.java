package com.example.datacraft.desktop.service;

import com.example.datacraft.desktop.api.AirflowClient;
import com.example.datacraft.desktop.api.AirflowModels.DagRun;
import com.example.datacraft.desktop.api.ApiError;
import com.example.datacraft.desktop.api.ApiException;
import com.example.datacraft.desktop.service.Session.Connection;
import com.example.datacraft.desktop.store.ActivityRepository.Level;
import com.example.datacraft.desktop.store.ActivityRepository.Source;
import com.example.datacraft.desktop.store.Profile;
import com.example.datacraft.desktop.store.TriggerRepository;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * A lost POST response is a pending receipt. Only an explicit new intent can issue another POST.
 */
public final class TriggerService {
  public sealed interface Result permits Confirmed, Pending, Rejected {}

  public record Confirmed(DagRun run) implements Result {}

  public record Pending(String runId, String reason) implements Result {}

  public record Rejected(String reason) implements Result {}

  private record Scope(long profile, String dagId) {}

  private final TriggerRepository repository;
  private final ActivityLog activity;
  private final Session session;
  private final Set<Scope> busy = new HashSet<>();

  TriggerService(TriggerRepository repository, ActivityLog activity, Session session) {
    this.repository = repository;
    this.activity = activity;
    this.session = session;
  }

  public CompletableFuture<Optional<String>> pending(Connection connection, String dagId) {
    return repository.find(connection.profile(), dagId);
  }

  public CompletableFuture<Result> submit(
      Connection connection, String dagId, Map<String, Object> conf, String note) {
    return exclusive(
        connection,
        dagId,
        () -> {
          String id = AirflowClient.newRunId();
          return repository
              .reserve(connection.profile(), dagId, id)
              .thenCompose(
                  reserved -> {
                    if (!id.equals(reserved)) {
                      return CompletableFuture.completedFuture(new Pending(reserved, "已有待确认的运行。"));
                    }
                    if (!active(connection)) {
                      return finish(connection, dagId, id, new Rejected("连接已切换，未发送请求。"));
                    }
                    return connection
                        .airflow()
                        .trigger(dagId, id, conf, note, () -> active(connection))
                        .handle((run, failure) -> submissionResult(id, run, failure))
                        .thenCompose(
                            result ->
                                result instanceof Pending
                                    ? lookup(connection, dagId, id)
                                    : CompletableFuture.completedFuture(result))
                        .thenCompose(result -> finish(connection, dagId, id, result));
                  });
        });
  }

  private static Result submissionResult(String id, DagRun run, Throwable failure) {
    if (failure == null) {
      return new Confirmed(run);
    }
    if (failure instanceof AirflowClient.TriggerNotSent
        || failure.getCause() instanceof AirflowClient.TriggerNotSent) {
      return new Rejected("登录失败或连接已切换。刷新后再试。");
    }
    ApiError error = ApiException.of(failure).map(ApiException::error).orElse(null);
    if (error == ApiError.UNREACHABLE) {
      return new Rejected("没有连上 Airflow，未触发。确认服务已启动后再试。");
    }
    if (error == ApiError.THROTTLED) {
      return new Rejected("Airflow 暂时限制了请求次数，未触发。稍后再试。");
    }
    // Server validation details can echo the supplied configuration or note.
    return switch (status(failure)) {
      case 400, 422 -> new Rejected("Airflow 拒绝了请求。检查配置和参数。");
      case 401, 403 -> new Rejected("核对 Airflow 登录信息和触发权限。");
      case 404 -> new Rejected("没有这条流水线。刷新列表后再试。");
      default -> new Pending(id, "没有收到有效回执。");
    };
  }

  public CompletableFuture<Result> confirm(Connection connection, String dagId, String id) {
    return exclusive(
        connection,
        dagId,
        () ->
            pending(connection, dagId)
                .thenCompose(
                    found -> {
                      if (found.filter(id::equals).isEmpty()) {
                        return CompletableFuture.failedFuture(new Declined("提交记录已变更。重新打开后再试。"));
                      }
                      return lookup(connection, dagId, id)
                          .thenCompose(result -> finish(connection, dagId, id, result));
                    }));
  }

  /** Stop tracking only the referenced receipt. This neither cancels nor starts remote work. */
  public CompletableFuture<Boolean> abandon(Connection connection, String dagId, String id) {
    return exclusive(
        connection,
        dagId,
        () ->
            repository
                .forget(connection.profile(), dagId, id)
                .thenApply(
                    removed -> {
                      if (removed) {
                        activity.record(
                            Level.WARNING,
                            Source.AIRFLOW,
                            "已停止核对 " + dagId,
                            detail(connection, id));
                      }
                      return removed;
                    }));
  }

  private CompletableFuture<Result> lookup(Connection connection, String dagId, String id) {
    if (!active(connection)) {
      return CompletableFuture.completedFuture(new Pending(id, "回到原连接再核对。"));
    }
    return connection
        .airflow()
        .triggeredRun(dagId, id)
        .handle(
            (run, failure) -> {
              if (failure == null) {
                return new Confirmed(run);
              }
              return new Pending(
                  id,
                  switch (status(failure)) {
                    case 401, 403 -> "当前账号无法读取这次运行。核对权限。";
                    case 404 -> "还没有查到这次运行。稍后再核对。";
                    default -> "没有取得匹配的运行信息。稍后再核对。";
                  });
            });
  }

  private CompletableFuture<Result> finish(
      Connection connection, String dagId, String id, Result result) {
    String detail = detail(connection, id);
    switch (result) {
      case Pending pending -> {
        activity.record(
            Level.WARNING, Source.AIRFLOW, "触发待确认 " + dagId, detail + "\n" + pending.reason());
        return CompletableFuture.completedFuture(result);
      }
      case Confirmed ignored ->
          activity.record(Level.SUCCESS, Source.AIRFLOW, "已确认触发 " + dagId, detail);
      case Rejected rejected ->
          activity.record(
              Level.ERROR, Source.AIRFLOW, "未触发 " + dagId, detail + "\n" + rejected.reason());
    }
    return repository.forget(connection.profile(), dagId, id).thenApply(ignored -> result);
  }

  private static int status(Throwable failure) {
    return ApiException.of(failure)
        .map(error -> error.error() == ApiError.UNAUTHORIZED ? 401 : error.status())
        .orElse(0);
  }

  /** Names the connection as it is called now; a connection itself keeps its first name. */
  private String detail(Connection connection, String id) {
    Profile first = connection.profile();
    String name =
        session
            .profile()
            .filter(now -> now.id() == first.id())
            .map(Profile::name)
            .orElse(first.name());
    return "连接 " + name + "\n运行 ID " + id;
  }

  private boolean active(Connection connection) {
    return session.current().orElse(null) == connection;
  }

  private synchronized <T> CompletableFuture<T> exclusive(
      Connection connection, String dagId, Supplier<CompletableFuture<T>> work) {
    Scope scope = new Scope(connection.profile().id(), dagId);
    if (!active(connection) || !busy.add(scope)) {
      return CompletableFuture.failedFuture(new Declined("连接已切换或操作正在进行。"));
    }
    try {
      return work.get()
          .whenComplete(
              (value, failure) -> {
                synchronized (this) {
                  busy.remove(scope);
                }
              })
          .copy();
    } catch (RuntimeException failure) {
      busy.remove(scope);
      return CompletableFuture.failedFuture(failure);
    }
  }
}
