package com.example.datacraft.desktop.ui;

import static com.example.datacraft.desktop.ui.FxTesting.find;
import static com.example.datacraft.desktop.ui.FxTesting.onFx;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.datacraft.desktop.ui.component.LogPager;
import com.example.datacraft.desktop.util.Formats;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.collections.FXCollections;
import javafx.css.PseudoClass;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ListCell;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class LogPagerTest {
  @BeforeAll
  static void toolkit() {
    FxTesting.start();
  }

  @Test
  void pagesKeepEveryLineInOrderAndExposeTheirBoundaries() {
    onFx(
        () -> {
          var source = FXCollections.observableArrayList(content(0, 401));
          try (LogPager pager = new LogPager(source)) {
            assertEquals(401, pager.lineCount());
            assertEquals(content(400, 401), pager.lines().getItems());
            assertTrue(button(pager, "下一页").isDisabled());
            button(pager, "首页").fire();
            assertEquals(content(0, 100), pager.lines().getItems());
            assertTrue(button(pager, "上一页").isDisabled());
            button(pager, "下一页").fire();
            assertEquals(content(100, 200), pager.lines().getItems());
            assertFalse(button(pager, "上一页").isDisabled());
            assertFalse(button(pager, "下一页").isDisabled());
            button(pager, "上一页").fire();
            assertEquals(content(0, 100), pager.lines().getItems());
            button(pager, "末页").fire();
            assertEquals(content(400, 401), pager.lines().getItems());
          }
        });
  }

  @Test
  void appendsFollowTheTailAndLeaveAnEarlierPageAndSelectionAlone() {
    onFx(
        () -> {
          var source = FXCollections.observableArrayList(content(0, 200));
          try (LogPager pager = new LogPager(source)) {
            source.addAll(content(200, 405));
            assertEquals(content(400, 405), pager.lines().getItems());
            button(pager, "首页").fire();
            pager.lines().getSelectionModel().select(17);
            source.addAll(content(405, 610));
            assertEquals(content(0, 100), pager.lines().getItems());
            assertEquals(17, pager.lines().getSelectionModel().getSelectedIndex());
            button(pager, "末页").fire();
            source.add("line 610");
            assertEquals(content(600, 611), pager.lines().getItems());
          }
        });
  }

  @Test
  void clearingOrShrinkingClampsThePageAndClosingDetachesTheSource() {
    onFx(
        () -> {
          var source = FXCollections.observableArrayList(content(0, 601));
          LogPager pager = new LogPager(source);
          button(pager, "上一页").fire();
          source.setAll(content(0, 5));
          assertEquals(content(0, 5), pager.lines().getItems());
          source.clear();
          assertEquals(0, pager.lineCount());
          assertTrue(pager.lines().getItems().isEmpty());
          assertTrue(find(pager, Button.class).stream().allMatch(Button::isDisabled));
          source.addAll(content(0, 201));
          assertEquals(content(200, 201), pager.lines().getItems());
          pager.close();
          pager.close();
          source.clear();
          assertEquals(201, pager.lineCount());
          assertEquals(content(200, 201), pager.lines().getItems());
        });
  }

  @Test
  void linesShowLocalTimeAndTheirLevelWhileTheCopyKeepsTheOriginal() {
    onFx(
        () -> {
          List<String> log =
              List.of(
                  "2026-12-31T23:59:59.5Z  INFO  ERROR  is only a word here",
                  "2026-12-31T23:59:59.6Z  WARNING  slow",
                  "2026-12-31T23:59:59.7Z  ERROR  broken",
                  "  ValueError: no time of its own");
          List<String> copied = new ArrayList<>();
          try (LogPager pager =
              new LogPager(
                  FXCollections.observableArrayList(log),
                  new SimpleIntegerProperty(),
                  copied::add)) {
            new Scene(pager, 600, 300);
            pager.applyCss();
            pager.layout();
            List<ListCell<?>> cells =
                find(pager, ListCell.class).stream()
                    .<ListCell<?>>map(cell -> cell)
                    .filter(cell -> !cell.isEmpty())
                    .sorted(Comparator.comparingInt(cell -> cell.getIndex()))
                    .toList();
            assertEquals(
                log.stream().map(line -> Formats.logLine(line, ZoneId.systemDefault())).toList(),
                cells.stream().map(cell -> cell.getText()).toList());
            assertFalse(cells.getFirst().getText().contains("T23:"), cells.getFirst().getText());
            PseudoClass failed = PseudoClass.getPseudoClass("failed");
            PseudoClass warning = PseudoClass.getPseudoClass("warning");
            assertEquals(
                List.of(false, false, true, false),
                cells.stream().map(cell -> cell.getPseudoClassStates().contains(failed)).toList());
            assertEquals(
                List.of(false, true, false, false),
                cells.stream().map(cell -> cell.getPseudoClassStates().contains(warning)).toList());
            find(pager, Button.class).stream()
                .filter(button -> "复制已读日志".equals(button.getAccessibleText()))
                .findFirst()
                .orElseThrow()
                .fire();
            assertEquals(List.of(String.join("\n", log)), copied);
          }
        });
  }

  @Test
  void aSinglePageShowsNoPagingAndTheWholeLogCanBeCopied() {
    onFx(
        () -> {
          var source = FXCollections.observableArrayList(content(0, 3));
          List<String> copied = new ArrayList<>();
          try (LogPager pager = new LogPager(source, new SimpleIntegerProperty(), copied::add)) {
            for (String step : List.of("首页", "上一页", "下一页", "末页")) {
              assertFalse(button(pager, step).isVisible(), step);
              assertFalse(button(pager, step).isManaged(), step);
            }
            source.addAll(content(3, 150));
            assertTrue(button(pager, "首页").isVisible());
            Button copy =
                find(pager, Button.class).stream()
                    .filter(button -> "复制已读日志".equals(button.getAccessibleText()))
                    .findFirst()
                    .orElseThrow();
            copy.fire();
            assertEquals(List.of(String.join("\n", content(0, 150))), copied);
            source.clear();
            assertTrue(copy.isDisabled());
          }
        });
  }

  @Test
  void linesKeepTheirNumberWhenTheFirstOnesWereLeftOut() {
    onFx(
        () -> {
          var omitted = new SimpleIntegerProperty(1200);
          var source = FXCollections.observableArrayList(content(1200, 1450));
          try (LogPager pager = new LogPager(source, omitted, text -> {})) {
            new javafx.scene.Scene(pager);
            assertTrue(FxTesting.shows(pager, "1401–1450 / 1450 行，已省略前 1200 行"));
            omitted.set(0);
            source.setAll("only");
            assertTrue(FxTesting.shows(pager, "1 行"));
          }
        });
  }

  @Test
  void aPageKeepsItsLinesWhileTheOldestOnesAreDropped() {
    onFx(
        () -> {
          var omitted = new SimpleIntegerProperty();
          var source = FXCollections.observableArrayList(content(0, 650));
          try (LogPager pager = new LogPager(source, omitted, text -> {})) {
            new javafx.scene.Scene(pager);
            button(pager, "首页").fire();
            button(pager, "下一页").fire();
            button(pager, "下一页").fire();
            assertEquals(content(200, 300), pager.lines().getItems());
            omitted.set(130);
            source.setAll(content(130, 780));
            assertEquals(content(200, 300), pager.lines().getItems(), "the reader is not moved");
            assertTrue(FxTesting.shows(pager, "201–300 / 780 行，已省略前 130 行"));
            button(pager, "首页").fire();
            assertEquals(content(130, 200), pager.lines().getItems());
            assertTrue(button(pager, "上一页").isDisabled());
            omitted.set(420);
            source.setAll(content(420, 1070));
            assertEquals(content(420, 500), pager.lines().getItems(), "the first kept page");
            button(pager, "末页").fire();
            assertEquals(content(1000, 1070), pager.lines().getItems());
          }
        });
  }

  private static List<String> content(int start, int end) {
    return IntStream.range(start, end).mapToObj(line -> "line " + line).toList();
  }

  private static Button button(LogPager pager, String text) {
    return find(pager, Button.class).stream()
        .filter(button -> text.equals(button.getText()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aVeryLongLineIsShortOnScreenAndWholeInTheCopy() {
    onFx(
        () -> {
          // An emoji is two chars; the cut must not leave half of one.
          String line = "2026-12-31T23:59:59.7Z  ERROR  " + "😀".repeat(500_000);
          List<String> copied = new ArrayList<>();
          try (LogPager pager =
              new LogPager(
                  FXCollections.observableArrayList(line),
                  new SimpleIntegerProperty(),
                  copied::add)) {
            new Scene(pager, 600, 300);
            pager.applyCss();
            pager.layout();
            String shown =
                find(pager, ListCell.class).stream()
                    .filter(cell -> !cell.isEmpty())
                    .findFirst()
                    .orElseThrow()
                    .getText();
            assertTrue(shown.length() < 2_100, "the cell holds " + shown.length() + " chars");
            assertTrue(shown.endsWith("😀…（复制可看全文）"), shown.substring(shown.length() - 20));
            find(pager, Button.class).stream()
                .filter(button -> "复制已读日志".equals(button.getAccessibleText()))
                .findFirst()
                .orElseThrow()
                .fire();
            assertEquals(List.of(line), copied);
          }
        });
  }
}
