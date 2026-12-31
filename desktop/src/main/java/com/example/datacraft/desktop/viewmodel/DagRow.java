package com.example.datacraft.desktop.viewmodel;

import com.example.datacraft.desktop.api.AirflowModels.Dag;
import com.example.datacraft.desktop.api.AirflowModels.DagRun;
import com.example.datacraft.desktop.api.AirflowModels.MonitorPage;
import com.example.datacraft.desktop.service.PipelineService;
import com.example.datacraft.desktop.service.Session;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A DAG with its newest runs, newest first: one line of the overview and the pipeline table.
 *
 * @param runsKnown false when this DAG's runs could not be read; {@code runs} is empty then, which
 *     does not mean that it never ran
 */
public record DagRow(Dag dag, List<DagRun> runs, boolean runsKnown) {

  /** How many run lists are read at once: one poll must not take every worker of the server. */
  static final int CONCURRENT_READS = 8;

  public DagRow(Dag dag, List<DagRun> runs) {
    this(dag, runs, true);
  }

  public DagRow {
    runs = List.copyOf(runs);
  }

  public String dagId() {
    return dag.dagId();
  }

  public Optional<DagRun> latest() {
    return runs.stream().findFirst();
  }

  /**
   * The listed DAGs with their newest {@code limit} runs. A DAG whose runs cannot be read keeps its
   * row; only when that is so for every DAG does the whole read fail.
   */
  static CompletableFuture<MonitorPage<DagRow>> fetch(PipelineService pipelines, int limit) {
    Session.Connection connection = pipelines.connection().orElse(null);
    return pipelines
        .dags(connection)
        .thenCompose(
            dags -> {
              List<Dag> listed = dags.rows();
              DagRow[] rows = new DagRow[listed.size()];
              Queue<Throwable> failures = new ConcurrentLinkedQueue<>();
              AtomicInteger next = new AtomicInteger();
              CompletableFuture<?>[] readers =
                  new CompletableFuture<?>[Math.min(CONCURRENT_READS, rows.length)];
              for (int reader = 0; reader < readers.length; reader++) {
                readers[reader] =
                    readOn(pipelines, connection, limit, listed, rows, failures, next);
              }
              return CompletableFuture.allOf(readers)
                  .thenApply(
                      ignored -> {
                        if (rows.length > 0 && failures.size() == rows.length) {
                          throw new CompletionException(failures.peek());
                        }
                        return new MonitorPage<>(List.of(rows), dags.totalEntries());
                      });
            });
  }

  /** Takes the next DAG nobody reads yet, until there is none left. */
  private static CompletableFuture<Void> readOn(
      PipelineService pipelines,
      Session.Connection connection,
      int limit,
      List<Dag> dags,
      DagRow[] rows,
      Queue<Throwable> failures,
      AtomicInteger next) {
    int index = next.getAndIncrement();
    if (index >= rows.length) {
      return CompletableFuture.completedFuture(null);
    }
    Dag dag = dags.get(index);
    return pipelines
        .runs(connection, dag.dagId(), limit)
        .handle(
            (runs, failure) -> {
              if (failure != null) {
                failures.add(failure);
              }
              rows[index] =
                  failure == null ? new DagRow(dag, runs) : new DagRow(dag, List.of(), false);
              return null;
            })
        .thenCompose(ignored -> readOn(pipelines, connection, limit, dags, rows, failures, next));
  }
}
