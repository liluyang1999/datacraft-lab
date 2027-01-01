package com.example.datacraft.desktop.viewmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class LabelsTest {

  /** The values of Airflow 3.4.1's {@code DagRunType}, and one that a later release may add. */
  @Test
  void everyWayARunStartsHasAWordOfItsOwn() {
    List<String> types =
        List.of(
            "manual",
            "scheduled",
            "backfill",
            "asset_triggered",
            "asset_materialization",
            "operator_triggered",
            "unheard_of");
    List<String> words = types.stream().map(Labels::runType).toList();
    assertEquals(types.size(), words.stream().distinct().count(), words.toString());
    for (String word : words) {
      assertTrue(word.codePoints().allMatch(Character::isIdeographic), word);
    }
    assertEquals("", Labels.runType(null));
  }
}
