package com.example.datacraft.desktop.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.ui.FxWatchdog.Stall;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The rule that tells a window that freezes from a machine that was busy for a moment. */
class SmoothnessTest {

  private static final long TARGET_MS = 50;
  private static final long FREEZE_MS = 150;
  // Well over the limit and the watchdog's period together, so that no ping can miss it.
  private static final long PAUSE_MS = 800;

  private final List<String> reported = new ArrayList<>();

  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @Test
  void aFreezeThatComesBackInEveryRoundFails() {
    AtomicInteger rounds = new AtomicInteger();
    AssertionError failure =
        assertThrows(
            AssertionError.class,
            () ->
                Smoothness.check(
                    "the test",
                    TARGET_MS,
                    FREEZE_MS,
                    () -> {
                      rounds.incrementAndGet();
                      pauseTheWindow();
                    },
                    reported::add));
    assertEquals(Smoothness.ROUNDS, rounds.get());
    assertEquals(Smoothness.ROUNDS, reported.size());
    assertTrue(failure.getMessage().startsWith("the test froze the window"), failure.getMessage());
  }

  @Test
  void aPauseThatDoesNotComeBackFailsNothing() {
    AtomicInteger rounds = new AtomicInteger();
    Smoothness.check(
        "the test",
        TARGET_MS,
        FREEZE_MS,
        () -> {
          if (rounds.incrementAndGet() == 1) {
            pauseTheWindow();
          }
        },
        reported::add);
    assertTrue(rounds.get() > 1, "the slow round must be repeated");
    assertTrue(
        reported.getFirst().startsWith("the test paused 1 time(s) for more than 50 ms, "),
        "the pause must be reported all the same: " + reported);
  }

  @Test
  void aPauseIsMeasuredToItsEndAndNamesTheCodeThatCausedIt() {
    List<Stall> stalls =
        Smoothness.observe("the test", TARGET_MS, SmoothnessTest::pauseTheWindow, reported::add);
    assertTrue(Smoothness.longest(stalls) > FREEZE_MS, "only the threshold was noted: " + stalls);
    assertTrue(
        reported.getFirst().contains(" ms at most, in " + SmoothnessTest.class.getName()),
        "the report does not name this test: " + reported);
  }

  private static void pauseTheWindow() {
    FxTesting.onFx(
        () -> {
          Thread.sleep(PAUSE_MS);
          return null;
        });
  }
}
