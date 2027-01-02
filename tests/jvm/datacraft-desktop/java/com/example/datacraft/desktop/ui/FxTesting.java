package com.example.datacraft.desktop.ui;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Region;
import javax.imageio.ImageIO;

/** Starting the toolkit once, running code on the FX thread, waiting for the UI, snapshots. */
public final class FxTesting {

  private static boolean started;
  private static final List<LogRecord> WARNINGS = new ArrayList<>();
  private static final List<Throwable> FAILURES = new ArrayList<>();

  private FxTesting() {}

  /** Starts JavaFX once per JVM and starts collecting its warnings (CSS, layout, threading). */
  public static synchronized void start() {
    if (started) {
      return;
    }
    Logger.getLogger("")
        .addHandler(
            new Handler() {
              @Override
              public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()
                    && record.getLoggerName() != null
                    && record.getLoggerName().startsWith("javafx")) {
                  synchronized (WARNINGS) {
                    WARNINGS.add(record);
                  }
                }
              }

              @Override
              public void flush() {}

              @Override
              public void close() {}
            });
    CompletableFuture<Void> ready = new CompletableFuture<>();
    Platform.startup(
        () -> {
          Thread fx = Thread.currentThread();
          Thread.UncaughtExceptionHandler previous = fx.getUncaughtExceptionHandler();
          fx.setUncaughtExceptionHandler(
              (thread, failure) -> {
                synchronized (FAILURES) {
                  FAILURES.add(failure);
                }
                previous.uncaughtException(thread, failure);
              });
          ready.complete(null);
        });
    Platform.setImplicitExit(false);
    ready.join();
    started = true;
  }

  /** JavaFX's own warnings since the toolkit started, as "logger: message" lines. */
  static List<String> javafxWarnings() {
    synchronized (WARNINGS) {
      return WARNINGS.stream()
          .map(record -> record.getLoggerName() + ": " + record.getMessage())
          .toList();
    }
  }

  /** Uncaught event or native callback errors must fail the test, not merely print on stderr. */
  static void assertHealthy() {
    onFx(
        () -> {
          synchronized (FAILURES) {
            if (!FAILURES.isEmpty()) {
              AssertionError error =
                  new AssertionError("Uncaught JavaFX failure", FAILURES.getFirst());
              FAILURES.stream().skip(1).forEach(error::addSuppressed);
              FAILURES.clear();
              throw error;
            }
          }
          if (!javafxWarnings().isEmpty()) {
            throw new AssertionError("JavaFX warnings: " + javafxWarnings());
          }
        });
  }

  public static <T> T onFx(Callable<T> work) {
    CompletableFuture<T> result = new CompletableFuture<>();
    Platform.runLater(
        () -> {
          try {
            result.complete(work.call());
          } catch (Throwable failure) {
            result.completeExceptionally(failure);
          }
        });
    try {
      return result.get(30, TimeUnit.SECONDS);
    } catch (Exception failure) {
      throw new AssertionError("FX work failed", failure);
    }
  }

  public static void onFx(Runnable work) {
    onFx(
        () -> {
          work.run();
          return null;
        });
  }

  /** Waits until the condition, checked on the FX thread, holds; fails after thirty seconds. */
  static void waitUntil(String what, Callable<Boolean> condition) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (System.nanoTime() < deadline) {
      if (Boolean.TRUE.equals(onFx(condition))) {
        return;
      }
      try {
        Thread.sleep(50);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      }
    }
    throw new AssertionError("Timed out waiting until " + what);
  }

  /** Lets a few pulses pass so that layout and CSS settle. */
  static void settle() {
    CompletableFuture<Void> settled = new CompletableFuture<>();
    onFx(
        () ->
            new javafx.animation.AnimationTimer() {
              private int pulses;

              @Override
              public void handle(long now) {
                if (++pulses == 3) {
                  stop();
                  settled.complete(null);
                }
              }
            }.start());
    try {
      settled.get(30, TimeUnit.SECONDS);
    } catch (Exception failure) {
      throw new AssertionError("JavaFX did not render three pulses", failure);
    }
  }

  /** Whether a visible labeled node under {@code root} shows exactly this text. */
  static boolean shows(Parent root, String text) {
    return find(root, Labeled.class).stream()
        .anyMatch(node -> text.equals(node.getText()) && visible(node));
  }

  /** Whether a visible labeled node under {@code root} shows text starting with the prefix. */
  static boolean showsPrefix(Parent root, String prefix) {
    return find(root, Labeled.class).stream()
        .anyMatch(
            node -> node.getText() != null && node.getText().startsWith(prefix) && visible(node));
  }

  /** A long name gives way: everything beside it stays inside their row, at its full width. */
  static void assertYields(Label name) {
    Region row = (Region) name.getParent();
    for (Node beside : row.getChildrenUnmodifiable()) {
      if (beside == name || !beside.isManaged()) {
        continue;
      }
      double end = beside.getLayoutX() + beside.getLayoutBounds().getWidth();
      if (end > row.getWidth() + 0.5) {
        throw new AssertionError("pushed out of its row: " + beside);
      }
      if (beside instanceof Labeled words && words.getWidth() < words.prefWidth(-1) - 0.5) {
        throw new AssertionError("shortened: " + beside);
      }
    }
  }

  static boolean visible(Node node) {
    for (Node current = node; current != null; current = current.getParent()) {
      if (!current.isVisible()) {
        return false;
      }
    }
    return node.getScene() != null;
  }

  static <T> List<T> find(Parent root, Class<T> type) {
    List<T> found = new ArrayList<>();
    collect(root, type, found);
    return found;
  }

  private static <T> void collect(Node node, Class<T> type, List<T> found) {
    if (type.isInstance(node)) {
      found.add(type.cast(node));
    }
    if (node instanceof Parent parent) {
      for (Node child : parent.getChildrenUnmodifiable()) {
        collect(child, type, found);
      }
    }
  }

  /** Saves the scene as a PNG under target/ui-snapshots for review. */
  static Path snapshot(Scene scene, String name) {
    WritableImage image = onFx(() -> scene.snapshot(null));
    int width = (int) image.getWidth();
    int height = (int) image.getHeight();
    // Write into the encoder's raster directly, avoiding a third full-size pixel buffer.
    BufferedImage buffered = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    int[] pixels = ((DataBufferInt) buffered.getRaster().getDataBuffer()).getData();
    image
        .getPixelReader()
        .getPixels(0, 0, width, height, PixelFormat.getIntArgbInstance(), pixels, 0, width);
    Path directory = Path.of(System.getProperty("basedir", "."), "target", "ui-snapshots");
    if (System.getProperty("datacraft.requireScale") != null) {
      directory = directory.resolve("scaled");
    }
    try {
      Files.createDirectories(directory);
      Path file = directory.resolve(name + ".png");
      ImageIO.write(buffered, "png", file.toFile());
      return file;
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }
}
