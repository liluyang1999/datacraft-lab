package com.example.datacraft.api;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the server has run since it started: the runs in progress now, and how many runs started,
 * succeeded, failed or were turned away because the limit was reached. {@code GET /status} reports
 * it. Only job names and times are kept, never parameters, which may hold paths or secrets.
 *
 * <p>Changes and sampling share one lock so started always equals succeeded + failed + active. Job
 * execution, sorting and response encoding are outside that lock.
 */
final class RunActivity {

  /** One run in progress. */
  record ActiveRun(String job, Instant startedAt) {}

  /** The counters and runs at one moment. */
  record Snapshot(
      Instant startedAt,
      Instant now,
      long started,
      long succeeded,
      long failed,
      long rejected,
      List<ActiveRun> active) {

    Snapshot {
      active = List.copyOf(active);
    }

    Duration uptime() {
      return Duration.between(startedAt, now);
    }
  }

  private final Clock clock;
  private final Instant startedAt;
  private final Map<Long, ActiveRun> active = new HashMap<>();
  private long started;
  private long succeeded;
  private long failed;
  private long rejected;

  RunActivity(Clock clock) {
    this.clock = clock;
    this.startedAt = clock.instant();
  }

  /** A run starts; the returned id ends it. */
  synchronized long begin(String job) {
    ActiveRun run = new ActiveRun(job, clock.instant());
    long id = ++started;
    active.put(id, run);
    return id;
  }

  /** The run {@code id} ended; {@code success} when its result was SUCCEEDED. */
  synchronized void end(long id, boolean success) {
    if (active.remove(id) == null) {
      return; // ended twice: count it once
    }
    if (success) {
      succeeded++;
    } else {
      failed++;
    }
  }

  /** A run request was refused with 503 because the limit was reached or the server closes. */
  synchronized void rejected() {
    rejected++;
  }

  Snapshot snapshot() {
    Instant now;
    List<ActiveRun> runs;
    long starts;
    long successes;
    long failures;
    long rejections;
    synchronized (this) {
      now = clock.instant();
      runs = new ArrayList<>(active.values());
      starts = started;
      successes = succeeded;
      failures = failed;
      rejections = rejected;
    }
    runs.sort(Comparator.comparing(ActiveRun::startedAt).thenComparing(ActiveRun::job));
    return new Snapshot(startedAt, now, starts, successes, failures, rejections, runs);
  }
}
