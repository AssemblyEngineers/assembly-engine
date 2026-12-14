package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.report.Report;
import org.junit.jupiter.api.Test;

/// Pins what the API's records check of what they are given.
class ReportValuesTest {
  @Test
  void aReportRefusesANullAndAMapOrListHoldingOne() {
    var nullKey = new HashMap<String, Report>();
    nullKey.put(null, new Report.Int(1));
    var nullMember = new HashMap<String, Report>();
    nullMember.put("a", null);

    assertThrows(NullPointerException.class, () -> new Report.Obj(null));
    assertThrows(NullPointerException.class, () -> new Report.Obj(nullKey));
    assertThrows(NullPointerException.class, () -> new Report.Obj(nullMember));
    assertThrows(NullPointerException.class, () -> new Report.Arr(null));
    assertThrows(
        NullPointerException.class, () -> new Report.Arr(Arrays.asList(new Report[] {null})));
    assertThrows(NullPointerException.class, () -> new Report.Str(null));
  }

  @Test
  void aReportObjectAndArrayHoldACopy() {
    var members = new HashMap<String, Report>();
    members.put("a", new Report.Int(1));
    var elements = new ArrayList<Report>();
    elements.add(Report.Bool.TRUE);
    var object = new Report.Obj(members);
    var array = new Report.Arr(elements);

    members.put("b", new Report.Int(2));
    elements.add(Report.Bool.FALSE);

    assertEquals(Map.of("a", new Report.Int(1)), object.members());
    assertEquals(List.of(Report.Bool.TRUE), array.elements());
  }

  // The names of the maps below. Sixty-four of them make it all but certain that an order that
  // depends on the run is not the sorted one, and they sort the same by code unit and by code
  // point.
  private static List<String> names() {
    var names = new ArrayList<String>();
    for (int i = 0; i < 64; i++) {
      names.add("name_" + (char) ('a' + i % 26) + i);
    }

    return names.stream().sorted().toList();
  }

  // Keys whose order by UTF-16 code unit differs from their order by code point: the character
  // U+1F600 is a surrogate pair, which sorts below U+FF61 by code unit and above it by code point.
  private static final List<String> CODE_POINT_ORDER = List.of("a", "｡", "😀");

  @Test
  void aReportObjectIteratesItsMembersInCodePointOrderOfTheirKeys() {
    var names = names();
    var salted = new HashMap<String, Report>();
    var reversed = new LinkedHashMap<String, Report>();
    for (String name : names.reversed()) {
      salted.put(name, Report.Bool.TRUE);
      reversed.put(name, Report.Bool.TRUE);
    }
    var supplementary = new LinkedHashMap<String, Report>();
    for (String name : CODE_POINT_ORDER.reversed()) {
      supplementary.put(name, Report.Bool.TRUE);
    }

    assertEquals(names, List.copyOf(new Report.Obj(Map.copyOf(salted)).members().keySet()));
    assertEquals(names, List.copyOf(new Report.Obj(reversed).members().keySet()));
    assertEquals(CODE_POINT_ORDER, List.copyOf(new Report.Obj(supplementary).members().keySet()));
  }
}
