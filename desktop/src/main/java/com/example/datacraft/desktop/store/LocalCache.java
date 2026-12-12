package com.example.datacraft.desktop.store;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/** The two disposable tables share one commit and one ordered notification boundary. */
public final class LocalCache {
  public record Counts(long runs, long activity) {}

  private static final System.Logger LOG = System.getLogger(LocalCache.class.getName());
  private final LocalStore store;
  private final List<Runnable> runsCleared = new CopyOnWriteArrayList<>();
  private final List<Runnable> activityCleared = new CopyOnWriteArrayList<>();

  LocalCache(LocalStore store) {
    this.store = store;
  }

  public CompletableFuture<Counts> counts() {
    return store.submit(
        connection -> {
          try (var statement =
                  connection.prepareStatement(
                      "SELECT (SELECT count(*) FROM recent_runs), (SELECT count(*) FROM activity)");
              var rows = statement.executeQuery()) {
            rows.next();
            return new Counts(rows.getLong(1), rows.getLong(2));
          }
        });
  }

  public CompletableFuture<Void> clear() {
    return clear(true, true);
  }

  CompletableFuture<Void> clearRuns() {
    return clear(true, false);
  }

  CompletableFuture<Void> clearActivity() {
    return clear(false, true);
  }

  void onRunsCleared(Runnable listener) {
    runsCleared.add(listener);
  }

  void onActivityCleared(Runnable listener) {
    activityCleared.add(listener);
  }

  private CompletableFuture<Void> clear(boolean runs, boolean activity) {
    return store.transaction(
        connection -> {
          try (var statement = connection.createStatement()) {
            if (runs) {
              statement.executeUpdate("DELETE FROM recent_runs");
            }
            if (activity) {
              statement.executeUpdate("DELETE FROM activity");
            }
          }
          return null;
        },
        () -> {
          if (runs) {
            publish(runsCleared);
          }
          if (activity) {
            publish(activityCleared);
          }
        });
  }

  private static void publish(List<Runnable> listeners) {
    for (Runnable listener : listeners) {
      try {
        listener.run();
      } catch (RuntimeException failure) {
        LOG.log(System.Logger.Level.WARNING, "Cache listener failed after commit", failure);
      }
    }
  }
}
