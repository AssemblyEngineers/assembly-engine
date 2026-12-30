package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// The shape of a survey's start parameters.
class SurveyParamsTest {
  private static final String BOX = "{\"max\":[2,3,4],\"min\":[-2,0,4]}";

  private static JsonValue value(String text) {
    var read = CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8));
    return ((ReadResult.Accepted) read).value();
  }

  private static String params(String boxes, String settings, String rest) {
    return "{\"boxes\":["
        + boxes
        + "],\"component\":\"a.b\",\"path\":\"d.ae\",\"settings\":"
        + settings
        + rest
        + ",\"survey\":\"copy\"}";
  }

  @Test
  void readsTheBoxesInTheirOrder() {
    var second = "{\"max\":[0,0,0],\"min\":[0,0,0]}";
    var read =
        SurveyParams.read(value(params(BOX + "," + second, "{\"a\":1,\"b\":\"x\"}", "")))
            .orElseThrow();

    assertEquals(
        List.of(new EditorResult.Box(-2, 0, 4, 2, 3, 4), new EditorResult.Box(0, 0, 0, 0, 0, 0)),
        read.boxes());
    assertEquals(Optional.empty(), read.snapshot());
    assertEquals(Optional.empty(), read.assembly());
    var world = params(BOX, "{}", ",\"assembly\":\"bay\"");
    assertEquals(Optional.of("bay"), SurveyParams.read(value(world)).orElseThrow().assembly());
    assertEquals(2, read.settings().size());
    var snapshot = ",\"snapshot\":\"" + "0".repeat(64) + "\"";
    assertTrue(SurveyParams.read(value(params(BOX, "{}", snapshot))).isPresent());
  }

  @Test
  void refusesAnotherShape() {
    var many = new ArrayList<String>();
    for (int index = 0; index < 65; index++) many.add(BOX);
    var refused =
        List.of(
            params("", "{}", ""),
            params(String.join(",", many), "{}", ""),
            params("{\"max\":[0,0,0],\"min\":[1,0,0]}", "{}", ""),
            params("{\"max\":[0,0,0],\"min\":[0,1,0]}", "{}", ""),
            params("{\"max\":[0,0,0],\"min\":[0,0,1]}", "{}", ""),
            params("{\"max\":[0,0],\"min\":[0,0]}", "{}", ""),
            params("{\"max\":[0,0,0]}", "{}", ""),
            params(BOX, "[]", ""),
            params(BOX, "{\"A\":1}", ""),
            params(BOX, "{\"a\":\"\"}", ""),
            params(BOX, "{\"a\":true}", ""),
            params(BOX, "{}", ",\"snapshot\":\"abc\""),
            params(BOX, "{}", ",\"assembly\":null"),
            params(BOX, "{}", ",\"assembly\":\"bay/other\""),
            params(BOX, "{}", ",\"solver\":\"copy\""),
            params(BOX, "{}", ",\"target\":{}"),
            "{\"component\":\"a.b\",\"survey\":\"copy\"}");

    for (String params : refused) {
      assertEquals(Optional.empty(), SurveyParams.read(value(params)), params);
    }
  }
}
