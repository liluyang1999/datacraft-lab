package com.example.datacraft.desktop.ui.shell;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.example.datacraft.desktop.ui.theme.ThemeManager;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import javafx.scene.Parent;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;

/**
 * Gives the system's title bar the colour of the page, so that the window reads as one sheet with
 * the icon and name in its corner. Windows 11 takes any colour, Windows 10 only light or dark;
 * elsewhere, and whenever the system declines, the frame simply keeps its own look.
 */
@SuppressWarnings("restricted")
final class WindowFrame {

  private static final System.Logger LOG = System.getLogger(WindowFrame.class.getName());
  private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

  /** DWMWINDOWATTRIBUTE values of dwmapi.h. */
  private static final int USE_IMMERSIVE_DARK_MODE = 20;

  private static final int CAPTION_COLOR = 35;

  /** DWMWA_COLOR_DEFAULT: the system's own colour again. */
  private static final int SYSTEM_COLOR = 0xFFFFFFFF;

  /**
   * Off the UI thread, as the system answers in its own time and nothing here waits for it; one
   * after the other, so that of two quick changes the later one stays.
   */
  private static final Executor PAINTER =
      Executors.newSingleThreadExecutor(Thread.ofVirtual().name("datacraft-frame").factory());

  private WindowFrame() {}

  /** The native calls, linked the first time a window is painted. */
  private static final class Native {
    static final MethodHandle FIND =
        handle(
            "user32",
            "FindWindowExW",
            FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
    static final MethodHandle PROCESS =
        handle(
            "user32",
            "GetWindowThreadProcessId",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    static final MethodHandle SET =
        handle(
            "dwmapi",
            "DwmSetWindowAttribute",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));

    private static MethodHandle handle(String library, String name, FunctionDescriptor shape) {
      return Linker.nativeLinker()
          .downcallHandle(
              SymbolLookup.libraryLookup(library, Arena.global()).findOrThrow(name), shape);
    }
  }

  /** Paints the frame of the window with that title like the page in it. */
  static void match(String title, Parent page, ThemeManager theme) {
    if (!WINDOWS) {
      return;
    }
    page.applyCss();
    Color colour =
        !theme.highContrast()
                && page instanceof Region region
                && region.getBackground() != null
                && !region.getBackground().getFills().isEmpty()
                && region.getBackground().getFills().getFirst().getFill() instanceof Color flat
            ? flat
            : null;
    boolean dark = theme.dark();
    PAINTER.execute(() -> paint(title, colour, dark));
  }

  /**
   * Paints the frame of this process's windows with that title and returns how many there are. A
   * null colour gives the frame back to the system, as high contrast needs it.
   */
  static int paint(String title, Color colour, boolean dark) {
    if (!WINDOWS || title == null) {
      return 0;
    }
    try (Arena arena = Arena.ofConfined()) {
      MemorySegment name = arena.allocateFrom(title, StandardCharsets.UTF_16LE);
      MemorySegment owner = arena.allocate(JAVA_INT);
      MemorySegment value = arena.allocate(JAVA_INT);
      int own = (int) ProcessHandle.current().pid();
      int painted = 0;
      MemorySegment window = MemorySegment.NULL;
      while (true) {
        window =
            (MemorySegment)
                Native.FIND.invokeExact(MemorySegment.NULL, window, MemorySegment.NULL, name);
        if (window.equals(MemorySegment.NULL)) {
          return painted;
        }
        int thread = (int) Native.PROCESS.invokeExact(window, owner);
        if (thread == 0 || owner.get(JAVA_INT, 0) != own) {
          continue;
        }
        painted++;
        set(window, USE_IMMERSIVE_DARK_MODE, dark ? 1 : 0, value);
        set(window, CAPTION_COLOR, colour == null ? SYSTEM_COLOR : colorRef(colour), value);
      }
    } catch (Throwable failure) {
      LOG.log(System.Logger.Level.DEBUG, "The window frame keeps the system's look", failure);
      return 0;
    }
  }

  private static void set(MemorySegment window, int attribute, int number, MemorySegment value)
      throws Throwable {
    value.set(JAVA_INT, 0, number);
    int result = (int) Native.SET.invokeExact(window, attribute, value, (int) JAVA_INT.byteSize());
    if (result != 0) {
      LOG.log(System.Logger.Level.DEBUG, "Window attribute " + attribute + ": " + result);
    }
  }

  /** Windows wants 0x00BBGGRR. */
  static int colorRef(Color colour) {
    int red = (int) Math.round(colour.getRed() * 255);
    int green = (int) Math.round(colour.getGreen() * 255);
    int blue = (int) Math.round(colour.getBlue() * 255);
    return blue << 16 | green << 8 | red;
  }
}
