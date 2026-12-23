package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;

/// Checks that a resource id is held to 256 characters wherever a member of that type is read.
class ResourceIdLengthTest {
  private static final Kinds.Declared ID = Kinds.Declared.required(Kinds.Type.RESOURCE_ID);
  private static final Kinds.Declared ROWS =
      new Kinds.Declared(
          Kinds.Type.RECORDS,
          false,
          List.of(),
          List.of(new Kinds.Field("fill", Kinds.Type.RESOURCE_ID, List.of())),
          false);
  private static final Kinds KINDS =
      new Kinds(
          Map.of("fixture", Map.of("slab", Map.of("material", ID, "rows", ROWS))),
          Map.of(),
          Map.of(),
          Map.of("fixture", new Kinds.Group("paving", Map.of("surface", ID))));

  private static String id(int length) {
    String namespace = "minecraft:";
    return namespace + "a".repeat(length - namespace.length());
  }

  @Test
  void aMemberARecordFieldAndASettingTakeAnIdOfTheLimit() {
    assertEquals(List.of(), findings(id(256)));
  }

  @Test
  void aMemberARecordFieldAndASettingRefuseALongerId() {
    assertEquals(
        List.of(
            "malformed_resource_id material",
            "malformed_resource_id fill",
            "malformed_resource_id surface"),
        findings(id(257)));
  }

  @Test
  void aPrintedValueIsHeldToTheSameLimit() {
    assertTrue(spelled(ID, new JsonString(id(256))));
    assertTrue(!spelled(ID, new JsonString(id(257))));
    assertTrue(spelled(ROWS, rows(id(256))));
    assertTrue(!spelled(ROWS, rows(id(257))));
  }

  private static JsonArray rows(String id) {
    return new JsonArray(List.of(new JsonObject(Map.of("fill", new JsonString(id)))));
  }

  private static boolean spelled(
      Kinds.Declared declaration, org.assemblyengine.canonical.json.JsonValue value) {
    return PrintValues.spelling(declaration, value, "design.ae", KINDS, _ -> false).isPresent();
  }

  private static List<String> findings(String id) {
    Parsed site =
        parsed(
            "site.ae",
            "site test { language = 1 dimension = \"minecraft:overworld\" "
                + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture\"] }\n");
    Parsed design =
        parsed(
            "design.ae",
            "slab floor { material = \"%s\" rows = [{ fill = \"%s\" }] }%n".formatted(id, id)
                + "settings paving { surface = \"%s\" }%n".formatted(id));

    return switch (Binder.bind(List.of(site, design), KINDS, _ -> false, List.of())) {
      case Outcome.Refused<BoundSite> refused ->
          refused.findings().stream()
              .map(finding ->
                  finding.cause().text()
                      + " "
                      + ((org.assemblyengine.engine.core.Finding.Named) finding).name())
              .collect(Collectors.toList());
      case Outcome.Done<BoundSite> _ -> List.of();
    };
  }

  private static Parsed parsed(String path, String text) {
    return (Parsed)
        assertInstanceOf(
                Outcome.Done.class, SourceReader.read(path, text.getBytes(StandardCharsets.UTF_8)))
            .value();
  }
}
