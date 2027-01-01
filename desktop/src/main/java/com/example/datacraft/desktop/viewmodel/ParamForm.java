package com.example.datacraft.desktop.viewmodel;

import com.example.datacraft.desktop.service.JobCatalog;
import com.example.datacraft.desktop.util.Maps;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Shared job and pipeline form rules: reject ambiguous rows before producing a request map. */
public final class ParamForm {
  /** How a tab is typed and shown: a text field takes none. */
  private static final String TYPED_TAB = "\\t";

  private ParamForm() {}

  /** Whether a text field can show the value and give back exactly the same one. */
  static boolean roundTrips(String key, String value) {
    String shown = shown(key, value);
    return JobCatalog.given(key, value)
        && shown.codePoints().noneMatch(Character::isISOControl)
        && typed(key, shown).equals(value);
  }

  private static String typed(String key, String value) {
    return JobCatalog.DELIMITER.equals(key) && TYPED_TAB.equals(value) ? "\t" : value;
  }

  private static String shown(String key, String value) {
    return JobCatalog.DELIMITER.equals(key) && "\t".equals(value) ? TYPED_TAB : value;
  }

  public record Values(Map<String, String> values, String error) {
    public Values {
      values = Maps.frozen(values);
    }

    public boolean valid() {
      return error.isEmpty();
    }
  }

  /** Empty values use backend defaults; unnamed values and duplicate keys are never discarded. */
  public static Values collect(List<ParamRow> rows) {
    Map<String, String> values = new LinkedHashMap<>();
    Set<String> keys = new HashSet<>();
    for (ParamRow row : rows) {
      String key = row.key().get() == null ? "" : row.key().get().strip();
      String value = row.value().get() == null ? "" : row.value().get();
      if (key.isEmpty() && !value.isBlank()) {
        return new Values(Map.of(), "填写参数名称");
      }
      if (!key.isEmpty() && !keys.add(key)) {
        return new Values(Map.of(), "参数名称重复：" + key);
      }
      if (!key.isEmpty() && JobCatalog.given(key, value)) {
        values.put(key, typed(key, value));
      }
    }
    return new Values(values, "");
  }

  /** Known parameters keep their metadata; unknown keys remain editable and retain their values. */
  public static List<ParamRow> rows(Optional<JobCatalog.Entry> entry, Map<String, String> values) {
    List<ParamRow> rows = new ArrayList<>();
    entry.ifPresent(
        known ->
            known
                .params()
                .forEach(
                    param ->
                        rows.add(
                            new ParamRow(
                                Optional.of(param),
                                param.key(),
                                shown(param.key(), values.getOrDefault(param.key(), ""))))));
    values.forEach(
        (key, value) -> {
          if (entry.flatMap(known -> known.param(key)).isEmpty()) {
            rows.add(new ParamRow(Optional.empty(), key, shown(key, value)));
          }
        });
    return rows;
  }
}
