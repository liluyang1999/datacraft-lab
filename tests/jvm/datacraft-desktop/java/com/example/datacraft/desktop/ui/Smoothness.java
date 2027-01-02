package com.example.datacraft.desktop.ui;

import static org.junit.jupiter.api.Assertions.fail;

import com.example.datacraft.desktop.ui.FxWatchdog.Stall;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Checks that the window stays responsive, without failing because the machine is busy. Load only
 * ever adds time, so the calmest of a few equal rounds comes closest to what the app itself needs:
 * pauses over the target are printed, and only a freeze that comes back in every round fails.
 */
final class Smoothness {

  /** So long that a person takes the window for hung. */
  static final long FREEZE_MS = 1_000;

  static final int ROUNDS = 3;

  private Smoothness() {}

  /** Runs the round, and again only after a freeze: one round without is enough. */
  static void check(String what, long targetMs, Runnable round) {
    check(what, targetMs, FREEZE_MS, round, Smoothness::print);
  }

  static void check(
      String what, long targetMs, long freezeMs, Runnable round, Consumer<String> report) {
    List<Stall> stalls = List.of();
    for (int attempt = 0; attempt < ROUNDS; attempt++) {
      stalls = observe(what, targetMs, round, report);
      if (longest(stalls) <= freezeMs) {
        return;
      }
    }
    fail(what + " froze the window in each of " + ROUNDS + " rounds, the last time: " + stalls);
  }

  /** Runs what happens only once per window: its pauses over the target are printed, no more. */
  static void observe(String what, long targetMs, Runnable action) {
    observe(what, targetMs, action, Smoothness::print);
  }

  static List<Stall> observe(String what, long targetMs, Runnable action, Consumer<String> report) {
    FxWatchdog watchdog = new FxWatchdog(targetMs);
    FxTesting.onFx(watchdog::start);
    try {
      action.run();
    } finally {
      watchdog.stop();
    }
    List<Stall> stalls = watchdog.stalls();
    if (!stalls.isEmpty()) {
      report.accept(
          "%s paused %d time(s) for more than %d ms, %d ms at most, in %s"
              .formatted(what, stalls.size(), targetMs, longest(stalls), where(stalls)));
    }
    return stalls;
  }

  /** On a hosted runner this becomes a warning on the run's page. */
  private static void print(String miss) {
    boolean hosted = System.getenv("GITHUB_ACTIONS") != null;
    System.out.println(
        (hosted ? "::warning title=Smoothness target missed::" : "Smoothness target missed: ")
            + miss);
  }

  /** The app's own code in the longest stall, or what JavaFX was doing by itself. */
  private static String where(List<Stall> stalls) {
    List<StackTraceElement> stack =
        stalls.stream().max(Comparator.comparingLong(Stall::millis)).orElseThrow().where();
    return stack.stream()
        .filter(frame -> frame.getClassName().startsWith("com.example.datacraft."))
        .findFirst()
        .or(() -> stack.stream().findFirst())
        .map(StackTraceElement::toString)
        .orElse("unknown code");
  }

  static long longest(List<Stall> stalls) {
    return stalls.stream().mapToLong(Stall::millis).max().orElse(0);
  }
}
