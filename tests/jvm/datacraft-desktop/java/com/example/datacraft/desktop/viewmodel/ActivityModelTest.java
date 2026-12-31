package com.example.datacraft.desktop.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.app.AppPaths;
import com.example.datacraft.desktop.service.ActivityLog;
import com.example.datacraft.desktop.store.ActivityRepository;
import com.example.datacraft.desktop.store.ActivityRepository.Entry;
import com.example.datacraft.desktop.store.ActivityRepository.Level;
import com.example.datacraft.desktop.store.ActivityRepository.Source;
import com.example.datacraft.desktop.store.LocalStore;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ActivityModelTest {

  @TempDir Path home;
  private final UiQueue ui = new UiQueue();
  private LocalStore store;
  private ActivityLog log;
  private ActivityModel model;

  @BeforeEach
  void open() {
    store = LocalStore.open(new AppPaths(home).ensureCreated().database());
    // Clocks are finer than the milliseconds the store keeps.
    Clock clock = Clock.fixed(Instant.parse("2026-12-31T08:00:00.123456789Z"), ZoneOffset.UTC);
    log = new ActivityLog(new ActivityRepository(store), clock);
    model = new ActivityModel(log, ui);
  }

  @AfterEach
  void close() {
    store.close();
  }

  private void rename(String from, String to) {
    store
        .submit(
            connection -> {
              try (var statement = connection.createStatement()) {
                statement.execute("ALTER TABLE " + from + " RENAME TO " + to);
              }
              return null;
            })
        .join();
  }

  private List<String> texts() {
    return model.entries().stream().map(Entry::text).toList();
  }

  @Test
  void anEntryWrittenWhileTheListIsReadIsShownOnce() throws Exception {
    log.record(Level.INFO, Source.APP, "first");
    log.recent(1).join();
    model.shown();
    log.record(Level.INFO, Source.APP, "second");
    ui.until("both entries are shown", () -> model.entries().size() >= 2);
    log.recent(1).join();
    ui.drain();
    assertEquals(List.of("second", "first"), texts());
  }

  @Test
  void aFailedReadIsNotAnEmptyRecordAndARefreshRecovers() throws Exception {
    log.record(Level.INFO, Source.APP, "kept");
    log.recent(1).join();
    rename("activity", "unavailable_activity");
    model.shown();
    ui.until("the failure is shown", () -> !model.problem().get().isEmpty());
    assertTrue(model.entries().isEmpty());
    rename("unavailable_activity", "activity");
    model.refresh();
    ui.until("the record is back", () -> !model.entries().isEmpty());
    assertEquals("", model.problem().get());
    assertEquals(List.of("kept"), texts());
  }

  @Test
  void aFailedClearKeepsTheListAndTellsTheCaller() throws Exception {
    log.record(Level.INFO, Source.APP, "kept");
    model.shown();
    ui.until("the entry is shown", () -> model.entries().size() == 1);
    rename("activity", "unavailable_activity");
    assertTrue(model.clear().handle((ignored, failure) -> failure != null).join());
    ui.drain();
    assertEquals(List.of("kept"), texts());
  }
}
