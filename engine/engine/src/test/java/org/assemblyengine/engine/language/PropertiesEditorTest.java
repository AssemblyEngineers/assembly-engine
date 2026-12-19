package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.junit.jupiter.api.Test;

/// What completion offers inside the `properties` member of a `cells` element: the properties the
/// block has, then the values of the one being assigned.
class PropertiesEditorTest {
  private static final String SITE = "site test {}";
  private static final String HEAD = "cells floor { box = { min = [0, 0, 0] max = [1, 0, 1] }";

  private static EditorResult.BlockStates states() {
    var door = new LinkedHashMap<String, List<String>>();
    door.put("facing", List.of("north", "south"));
    door.put("open", List.of("true", "false"));
    return new EditorResult.BlockStates(
        Map.of(
            "minecraft:grass_block",
            Map.of("snowy", List.of("true", "false")),
            "minecraft:oak_door",
            door));
  }

  private static EditorResult result(String design, boolean withMetadata) {
    var metadata =
        withMetadata
            ? Optional.of(
                new EditorResult.Metadata(
                    List.of(),
                    Map.of(),
                    List.of("minecraft:grass_block", "minecraft:oak_door", "minecraft:stone"),
                    List.of(),
                    states()))
            : Optional.<EditorResult.Metadata>empty();
    return new EditorResult(
        List.of(),
        Map.of(
            "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
            "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
        List.of(),
        Optional.empty(),
        metadata,
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()));
  }

  private static List<EditorQuery.Completion> completion(String design, boolean withMetadata) {
    return new EditorQueries(result(design, withMetadata)).completion("a.ae", design.length());
  }

  private static List<EditorQuery.Completion> completion(String design) {
    return completion(design, true);
  }

  private static EditorQuery.Completion property(String name, String values) {
    return new EditorQuery.Completion(name, EditorQuery.CompletionKind.MEMBER, values);
  }

  private static EditorQuery.Completion value(String word, String property) {
    return new EditorQuery.Completion(word, EditorQuery.CompletionKind.CHOICE, property);
  }

  private static String grass(String properties) {
    return HEAD + " block = \"minecraft:grass_block\" properties = " + properties;
  }

  @Test
  void anEmptyBraceOffersTheBlocksProperties() {
    assertEquals(List.of(property("snowy", "true, false")), completion(grass("{ ")));
  }

  @Test
  void aPropertyOffersItsValues() {
    // The query sorts completions by label.
    assertEquals(
        List.of(value("false", "snowy"), value("true", "snowy")), completion(grass("{ snowy = ")));
  }

  @Test
  void aPropertyAlreadyAssignedIsNotOfferedAgain() {
    assertEquals(List.of(), completion(grass("{ snowy = true ")));
    assertEquals(
        List.of(property("open", "true, false")),
        completion(HEAD + " block = \"minecraft:oak_door\" properties = { facing = north ", true));
  }

  @Test
  void aBlockWithoutPropertiesOffersNothing() {
    assertEquals(
        List.of(), completion(HEAD + " block = \"minecraft:stone\" properties = { ", true));
  }

  @Test
  void withoutMetadataNothingIsOffered() {
    assertEquals(List.of(), completion(grass("{ "), false));
  }

  @Test
  void aCursorAfterTheClosingBraceOffersNothing() {
    assertTrue(
        completion(grass("{ snowy = true } ")).stream().noneMatch(c -> c.label().equals("snowy")));
  }
}
