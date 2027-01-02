package com.example.datacraft.desktop.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import javafx.application.Platform;

/**
 * Watches the FX thread for stalls: a background thread posts a ping every 100 ms; when one is not
 * answered within the threshold it samples the FX thread's stack, so the log names the code that
 * blocked the UI. {@link #stalls()} adds how long each one lasted.
 */
public final class FxWatchdog {

  /** A stall: how long the FX thread did not answer, and where it was at the threshold. */
  public record Stall(long millis, List<StackTraceElement> where) {}

  private static final System.Logger LOG = System.getLogger(FxWatchdog.class.getName());
  static final long PERIOD_MS = 100;
  private static final long STOP_MS = 1_000;

  private final long thresholdMs;
  private final List<Stall> stalls = new ArrayList<>();
  private final AtomicLong answered = new AtomicLong();
  private volatile Thread fxThread;
  private volatile boolean running;
  private Thread watcher;

  public FxWatchdog(long thresholdMs) {
    this.thresholdMs = thresholdMs;
  }

  /** Starts watching; call on the FX thread. */
  public void start() {
    fxThread = Thread.currentThread();
    running = true;
    watcher = Thread.ofPlatform().daemon().name("datacraft-fx-watchdog").start(this::watch);
  }

  /** Stops watching; a stall the FX thread had not finished is then counted up to now. */
  public void stop() {
    running = false;
    if (watcher != null) {
      watcher.interrupt();
      try {
        watcher.join(STOP_MS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private void watch() {
    long sequence = 0;
    while (running) {
      long ping = ++sequence;
      long sent = System.nanoTime();
      Platform.runLater(() -> answered.set(ping));
      List<StackTraceElement> where = null;
      try {
        while (answered.get() < ping && running) {
          Thread.sleep(5);
          // The watcher itself can be descheduled while sleeping. Recheck the answer before
          // blaming the FX thread for that delay (and sampling an unrelated later frame).
          if (where == null
              && running
              && answered.get() < ping
              && millisSince(sent) > thresholdMs) {
            where = sample();
          }
        }
      } catch (InterruptedException stopped) {
        return;
      } finally {
        if (where != null) {
          synchronized (stalls) {
            stalls.add(new Stall(millisSince(sent), where));
          }
        }
      }
      try {
        Thread.sleep(PERIOD_MS);
      } catch (InterruptedException stopped) {
        return;
      }
    }
  }

  private static long millisSince(long sent) {
    return (System.nanoTime() - sent) / 1_000_000;
  }

  /** Where the FX thread is now; logged at once, because it may never answer again. */
  private List<StackTraceElement> sample() {
    StackTraceElement[] stack = fxThread.getStackTrace();
    // CSS and skin frames can hide the native accessibility caller in a short stack.
    List<StackTraceElement> where = List.of(stack).subList(0, Math.min(48, stack.length));
    StringBuilder trace = new StringBuilder();
    where.forEach(frame -> trace.append("\n    at ").append(frame));
    LOG.log(
        System.Logger.Level.WARNING,
        "The FX thread did not answer for more than " + thresholdMs + " ms" + trace);
    return where;
  }

  public List<Stall> stalls() {
    synchronized (stalls) {
      return List.copyOf(stalls);
    }
  }
}
