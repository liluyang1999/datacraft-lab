package com.example.datacraft.desktop;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDirDeletionStrategy;

/**
 * Deletes the folder of a test and waits for a file that another process has open for a moment.
 * Windows refuses to delete such a file, and a virus scanner reads a database right after it was
 * closed. A file that the application itself forgot to close stays open, so it still fails the
 * test. The file {@code junit-platform.properties} makes this the strategy of every test.
 */
public final class PatientDeletion implements TempDirDeletionStrategy {

  private final Duration limit;
  private final Runnable pause;

  /** For JUnit. */
  public PatientDeletion() {
    this(Duration.ofSeconds(5), () -> LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50)));
  }

  PatientDeletion(Duration limit, Runnable pause) {
    this.limit = limit;
    this.pause = pause;
  }

  @Override
  public DeletionResult delete(
      Path directory, AnnotatedElementContext element, ExtensionContext context)
      throws IOException {
    long start = System.nanoTime();
    DeletionResult result = Standard.INSTANCE.delete(directory, element, context);
    while (!result.isSuccessful() && System.nanoTime() - start < limit.toNanos()) {
      pause.run();
      result = Standard.INSTANCE.delete(directory, element, context);
    }
    return result;
  }
}
