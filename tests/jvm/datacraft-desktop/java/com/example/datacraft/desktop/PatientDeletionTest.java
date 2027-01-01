package com.example.datacraft.desktop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Only Windows refuses to delete a file that is open. */
class PatientDeletionTest {

  @TempDir Path home;

  @Test
  @Tag("windows-only")
  void waitsForAFileThatAnotherReaderCloses() throws IOException {
    Path folder = Files.createDirectory(home.resolve("folder"));
    Path file = Files.writeString(folder.resolve("datacraft.db"), "data");
    AtomicInteger pauses = new AtomicInteger();
    RandomAccessFile reader = new RandomAccessFile(file.toFile(), "r");
    Runnable closing =
        () -> {
          pauses.incrementAndGet();
          try {
            reader.close();
          } catch (IOException exception) {
            throw new UncheckedIOException(exception);
          }
        };
    var result = new PatientDeletion(Duration.ofMinutes(1), closing).delete(folder, null, null);
    assertTrue(result.isSuccessful(), () -> result.failures().toString());
    assertEquals(1, pauses.get());
    assertFalse(Files.exists(folder));
  }

  @Test
  @Tag("windows-only")
  void stillFailsForAFileThatStaysOpen() throws IOException {
    Path folder = Files.createDirectory(home.resolve("folder"));
    Path file = Files.writeString(folder.resolve("datacraft.db"), "data");
    try (RandomAccessFile reader = new RandomAccessFile(file.toFile(), "r")) {
      var result =
          new PatientDeletion(Duration.ofMillis(20), Thread::onSpinWait).delete(folder, null, null);
      assertFalse(result.isSuccessful());
      assertEquals(4, reader.length());
    }
  }
}
