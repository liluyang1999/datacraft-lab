package com.example.datacraft.desktop.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.service.Messages;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.Test;

class FormatsTest {

  @Test
  void byteLimitsOnlyChangeUnitsWhenTheDefaultIsExact() {
    assertEquals("64 MiB", Formats.parameterDefault("maxBytes", "67108864"));
    assertEquals("67108865", Formats.parameterDefault("maxBytes", "67108865"));
    assertEquals("67108864", Formats.parameterDefault("id", "67108864"));
    assertEquals("不限", Formats.parameterDefault("maxBytes", "不限"));
  }

  @Test
  void previewsPreserveUnicodeAndBoundMultilineContent() {
    assertEquals("中文 😀…", Formats.preview(" 中文\n 😀 hello ", 5));
    assertEquals("…", Formats.preview("很长", 1));
    assertEquals("", Formats.preview(null, 10));
    assertThrows(IllegalArgumentException.class, () -> Formats.preview("abc", 0));
  }

  @Test
  void identifiersKeepBothEndsAcrossUnicodeBoundaries() {
    assertEquals("12345678901234567", Formats.identifierPreview("12345678901234567"));
    assertEquals("1234567😀…🍎abcdefg", Formats.identifierPreview("1234567😀89🍎abcdefg"));
    assertEquals("a b", Formats.identifierPreview(" a\r\nb "));
    assertEquals("", Formats.identifierPreview(null));
  }

  @Test
  void compactMetricsOnlyAbbreviateKnownCounts() {
    assertEquals("12,480", Formats.compactMetric("rows", "12480"), "the count itself is as short");
    assertEquals("999,999", Formats.compactMetric("rows", "999999"));
    assertEquals("100.0 万", Formats.compactMetric("rows", "1000000"));
    assertEquals("1.2 亿", Formats.compactMetric("expectedRows", "120000000"));
    for (String key : List.of("blankCells", "blankRows", "duplicateRows")) {
      assertEquals("124.8 万", Formats.compactMetric(key, "1248000"), key);
      assertEquals("1,248,000", Formats.metric(key, "1248000"), key);
    }
    assertEquals("9999.9 万", Formats.compactCount(99_999_499));
    assertEquals("1.0 亿", Formats.compactCount(99_999_500));
    assertEquals("9999.9 亿", Formats.compactCount(999_994_999_999L));
    assertEquals("1.00e+12", Formats.compactCount(999_995_000_000L));
    assertEquals("9.22e+18", Formats.compactMetric("rows", Long.toString(Long.MAX_VALUE)));
    assertEquals("3.5.1", Formats.compactMetric("sparkVersion", "3.5.1"));
    assertEquals("1234567890123456789", Formats.compactMetric("identifier", "1234567890123456789"));
    assertEquals("unknown", Formats.compactMetric("rows", "unknown"));
  }

  @Test
  void extremeDurationsRemainFiniteReadableAndDoNotOverflow() {
    assertTrue(Formats.duration(Duration.ofSeconds(Long.MAX_VALUE)).length() <= 16);
    assertEquals("0.0 s", Formats.duration(Duration.ofSeconds(Long.MIN_VALUE)));
  }

  @Test
  void durationsReadInTheirLargestUsefulUnit() {
    assertEquals("0.4 s", Formats.duration(Duration.ofMillis(400)));
    assertEquals("1.2 s", Formats.duration(Duration.ofMillis(1234)));
    assertEquals("48 s", Formats.duration(Duration.ofSeconds(48)));
    assertEquals("3 min 05 s", Formats.duration(Duration.ofSeconds(185)));
    assertEquals("2 h 07 min", Formats.duration(Duration.ofMinutes(127)));
    assertEquals("0.0 s", Formats.duration(Duration.ofMillis(-5)));
  }

  @Test
  void sizesAndCounts() {
    assertEquals("512 B", Formats.bytes(512));
    assertEquals("1.5 KiB", Formats.bytes(1536));
    assertEquals("64 MiB", Formats.bytes(64L * 1024 * 1024));
    assertEquals("1,234,567", Formats.thousands(1_234_567));
    assertEquals("12 ms", Formats.latency(Duration.ofMillis(12)));
  }

  @Test
  void metricsAreFormattedByTheirKey() {
    assertEquals("1.2 s", Formats.metric("durationMillis", "1234"));
    assertEquals("2.0 KiB", Formats.metric("bytes", "2048"));
    assertEquals("12,000", Formats.metric("rows", "12000"));
    assertEquals("abc", Formats.metric("rows", "abc"));
    assertEquals("3.5.1", Formats.metric("sparkVersion", "3.5.1"));
  }

  @Test
  void timesAreRelativeOrOnTheClock() {
    Instant now = Instant.parse("2026-10-27T10:00:00Z");
    assertEquals("刚刚", Formats.ago(now.minusSeconds(2), now));
    assertEquals("30 秒前", Formats.ago(now.minusSeconds(30), now));
    assertEquals("3 分钟前", Formats.ago(now.minusSeconds(200), now));
    assertEquals("2 小时前", Formats.ago(now.minusSeconds(7300), now));
    assertEquals("4 天前", Formats.ago(now.minusSeconds(4 * 86_400 + 5), now));
    assertEquals(
        "09:58:07", Formats.when(Instant.parse("2026-10-27T09:58:07Z"), now, ZoneOffset.UTC));
    assertEquals(
        "10-26\u200218:05",
        Formats.when(Instant.parse("2026-10-26T18:05:00Z"), now, ZoneOffset.UTC));
  }

  @Test
  void aLogLineShowsItsInstantInLocalTimeAndAnyOtherLineAsItIs() {
    ZoneId tokyo = ZoneId.of("Asia/Tokyo");
    assertEquals(
        "01-01 08:59:59  INFO  Task started",
        Formats.logLine("2026-12-31T23:59:59.123456Z  INFO  Task started", tokyo));
    assertEquals(
        "01-01 08:59:59  no level", Formats.logLine("2026-12-31T23:59:59+00:00  no level", tokyo));
    for (String other :
        List.of(
            "",
            "  ",
            "    File \"/opt/airflow/dags/spark.py\", line 7, in run",
            "2026-12-31T23:59:59Z",
            "2026-13-31T23:59:59Z  not a month",
            "2026-12-31T23:59:59  without a zone",
            "a word  TTTTTTTTTTTTTTTT  and more")) {
      assertEquals(other, Formats.logLine(other, tokyo));
    }
  }

  @Test
  void chineseAndLatinAreSpaced() {
    assertEquals("无法连接 Airflow（x）", Messages.spaced("无法连接Airflow（x）"));
    assertEquals("引擎 API 拒绝了", Messages.spaced("引擎 API拒绝了"));
    assertEquals("作业 7 个", Messages.spaced("作业7个"));
  }

  @Test
  void latestKeepsOnlyTheNewestValueUntilTheUiRuns() {
    List<Runnable> queued = new ArrayList<>();
    Executor ui = queued::add;
    List<String> applied = new ArrayList<>();
    Latest<String> latest = new Latest<>(ui, applied::add);
    latest.offer("a");
    latest.offer("b");
    latest.offer("c");
    assertEquals(1, queued.size(), "one hand-off for the three values");
    queued.removeFirst().run();
    assertEquals(List.of("c"), applied);
    latest.offer("d");
    queued.removeFirst().run();
    assertEquals(List.of("c", "d"), applied);
  }

  @Test
  void roundingMovesOnToTheNextUnitInsteadOfOverflowingItsOwn() {
    assertEquals("1.0 MiB", Formats.bytes(1_048_575));
    assertEquals("10 KiB", Formats.bytes(10_235));
    assertEquals("9.9 KiB", Formats.bytes(10_137));
    assertEquals("1023 KiB", Formats.bytes(1_047_552));
    assertEquals("9.9 s", Formats.duration(Duration.ofMillis(9_949)));
    assertEquals("10 s", Formats.duration(Duration.ofMillis(9_950)));
    assertEquals("10 s", Formats.duration(Duration.ofMillis(9_999)));
  }
}
