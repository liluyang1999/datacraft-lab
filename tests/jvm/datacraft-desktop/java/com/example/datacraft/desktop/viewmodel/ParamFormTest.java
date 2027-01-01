package com.example.datacraft.desktop.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ParamFormTest {

  private static Map<String, String> collected(String key, String value) {
    return ParamForm.collect(List.of(new ParamRow(Optional.empty(), key, value))).values();
  }

  @Test
  void aSpaceOrATabIsADelimiterAndNotAMissingValue() {
    assertEquals(Map.of("delimiter", " "), collected("delimiter", " "));
    assertEquals(Map.of("delimiter", "\t"), collected("delimiter", "\t"));
    assertEquals(Map.of("delimiter", "\t"), collected("delimiter", "\\t"), "a field takes no tab");
    assertEquals(Map.of(), collected("delimiter", ""));
    assertEquals(Map.of(), collected("input", "  "), "elsewhere spaces alone are no value");
    assertEquals(Map.of("message", "\\t"), collected("message", "\\t"));
  }

  @Test
  void aRecalledTabIsShownAsItIsTyped() {
    ParamRow row = ParamForm.rows(Optional.empty(), Map.of("delimiter", "\t")).getFirst();
    assertEquals("\\t", row.value().get());
    assertEquals(Map.of("delimiter", "\t"), ParamForm.collect(List.of(row)).values());
  }
}
