package com.example.datacraft.desktop.util;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;

/** How numbers, sizes, durations and times read in the interface. */
public final class Formats {

  private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");

  /**
   * With an en space (U+2002): in the narrow figures a plain one lets day and hour run together.
   */
  private static final DateTimeFormatter DAY_CLOCK =
      DateTimeFormatter.ofPattern("MM-dd\u2002HH:mm");

  private static final DateTimeFormatter LOG_CLOCK = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");

  /** The metrics that count something, so that they get separators or a short form. */
  private static final Set<String> COUNTS =
      Set.of("rows", "columns", "expectedRows", "blankCells", "blankRows", "duplicateRows");

  private Formats() {}

  /** A prompt must never round a limit or turn an unrelated identifier into a size. */
  public static String parameterDefault(String key, String value) {
    if ("maxBytes".equals(key)) {
      try {
        long bytes = Long.parseLong(value);
        long unit = 1024L * 1024;
        if (bytes > 0 && bytes % unit == 0) {
          return (bytes / unit) + " MiB";
        }
      } catch (NumberFormatException ignored) {
        // A non-numeric catalog default is still useful as written.
      }
    }
    return value;
  }

  /** A one-line preview bounded in Unicode code points, without changing the stored value. */
  public static String preview(String value, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be positive");
    }
    String text = singleLine(value);
    return text.codePointCount(0, text.length()) <= limit
        ? text
        : text.substring(0, text.offsetByCodePoints(0, limit - 1)) + "…";
  }

  /** Keep both ends of identifiers, digests and folder names, even in a wide window. */
  public static String identifierPreview(String value) {
    String text = singleLine(value);
    int edge = 8;
    if (text.codePointCount(0, text.length()) <= edge * 2 + 1) {
      return text;
    }
    return text.substring(0, text.offsetByCodePoints(0, edge))
        + "…"
        + text.substring(text.offsetByCodePoints(text.length(), -edge));
  }

  private static String singleLine(String value) {
    return value == null ? "" : value.replaceAll("\\s+", " ").strip();
  }

  /** Compact display for known count metrics; the original remains available in details. */
  public static String compactMetric(String key, String value) {
    if (!COUNTS.contains(key)) {
      return metric(key, value);
    }
    try {
      return compactCount(Long.parseLong(value));
    } catch (NumberFormatException notANumber) {
      return value;
    }
  }

  /** A bounded figure for cards and meters. Keep the exact count available in details. */
  public static String compactCount(long count) {
    double magnitude = Math.abs((double) count);
    // From the value that rounds up to the next unit on, so that no figure reads "10000.0 万".
    if (magnitude >= 999_995_000_000L) {
      return String.format(Locale.ROOT, "%.2e", (double) count);
    }
    if (magnitude >= 99_999_500) {
      return String.format(Locale.ROOT, "%.1f 亿", count / 100_000_000.0);
    }
    // Up to six digits are as short as their rounded form, and they are the count itself.
    if (magnitude >= 1_000_000) {
      return String.format(Locale.ROOT, "%.1f 万", count / 10_000.0);
    }
    return thousands(count);
  }

  /** {@code 23 ms}: a round-trip time. */
  public static String latency(Duration latency) {
    return Math.max(0, latency.toMillis()) + " ms";
  }

  /** {@code 0.4 s}, {@code 1.2 s}, {@code 48 s}, {@code 3 min 05 s}, {@code 2 h 07 min}. */
  public static String duration(Duration duration) {
    long seconds = Math.max(0, duration.getSeconds());
    if (seconds < 10) {
      long tenths = duration.isNegative() ? 0 : Math.round(duration.toMillis() / 100.0);
      return tenths < 100 ? tenths / 10 + "." + tenths % 10 + " s" : "10 s";
    }
    if (seconds < 60) {
      return seconds + " s";
    }
    if (seconds < 3600) {
      return String.format(Locale.ROOT, "%d min %02d s", seconds / 60, seconds % 60);
    }
    if (seconds >= 86_400) {
      double days = seconds / 86_400.0;
      return String.format(Locale.ROOT, days < 1_000_000 ? "%.1f d" : "%.2e d", days);
    }
    return String.format(Locale.ROOT, "%d h %02d min", seconds / 3600, (seconds % 3600) / 60);
  }

  /** {@code 512 B}, {@code 1.5 KiB}, {@code 12 MiB}: binary multiples, named as such. */
  public static String bytes(long bytes) {
    if (bytes < 1024) {
      return bytes + " B";
    }
    String[] units = {"KiB", "MiB", "GiB", "TiB", "PiB", "EiB"};
    double value = bytes;
    int unit = -1;
    // Compare what will be shown: 1023.9 KiB rounds to 1024 KiB, which is 1.0 MiB.
    while ((value >= 1024 || Math.round(value) >= 1024) && unit < units.length - 1) {
      value /= 1024;
      unit++;
    }
    return String.format(Locale.ROOT, value < 9.95 ? "%.1f %s" : "%.0f %s", value, units[unit]);
  }

  /** {@code 1,234,567}. */
  public static String thousands(long value) {
    return String.format(Locale.ROOT, "%,d", value);
  }

  /** {@code 10:42:13} in the local time zone. */
  public static String clock(Instant instant, ZoneId zone) {
    return CLOCK.format(instant.atZone(zone));
  }

  /** {@code 10:42:13} today, {@code 10-26 18:05} on another day. */
  public static String when(Instant instant, Instant now, ZoneId zone) {
    if (instant.atZone(zone).toLocalDate().equals(now.atZone(zone).toLocalDate())) {
      return clock(instant, zone);
    }
    return DAY_CLOCK.format(instant.atZone(zone));
  }

  /**
   * A log line as it is read on screen: the instant it begins with becomes {@code 10-26 18:05:09}
   * in the local time zone, like every other time here. Any other line stays as it is.
   */
  public static String logLine(String line, ZoneId zone) {
    int end = line.indexOf("  ");
    // Every ISO instant has its T in the same place; most other lines are told apart by it.
    if (end < 17 || line.charAt(10) != 'T') {
      return line;
    }
    try {
      return LOG_CLOCK.format(OffsetDateTime.parse(line.substring(0, end)).atZoneSameInstant(zone))
          + line.substring(end);
    } catch (DateTimeException notATime) {
      return line;
    }
  }

  /** {@code 刚刚}, {@code 5 秒前}, {@code 3 分钟前}, {@code 2 小时前}, {@code 4 天前}. */
  public static String ago(Instant then, Instant now) {
    long seconds = Math.max(0, Duration.between(then, now).toSeconds());
    if (seconds < 5) {
      return "刚刚";
    }
    if (seconds < 60) {
      return seconds + " 秒前";
    }
    if (seconds < 3600) {
      return seconds / 60 + " 分钟前";
    }
    if (seconds < 86_400) {
      return seconds / 3600 + " 小时前";
    }
    return seconds / 86_400 + " 天前";
  }

  /** A metric value by its key: durations, sizes and counts get their units and separators. */
  public static String metric(String key, String value) {
    try {
      return switch (key) {
        case "durationMillis" -> duration(Duration.ofMillis(Long.parseLong(value)));
        case "bytes", "maxBytes" -> bytes(Long.parseLong(value));
        default -> COUNTS.contains(key) ? thousands(Long.parseLong(value)) : value;
      };
    } catch (NumberFormatException notANumber) {
      return value;
    }
  }
}
