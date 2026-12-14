package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.Test;

/// The values available to a solver from one prepared binding.
class WorkerProblemTest {
  private static final int SOURCE_LINE = 1;
  private static final int SOURCE_COLUMN = 1;
  private static final int WIDTH = 7;
  private static final int LIMIT = 11;
  private static final int BINDING_VERSION = 1;
  private static final int WORLD_MIN = 0;
  private static final int WORLD_MAX = 9;
  private static final int ALPHA_MIN = 1;
  private static final int ALPHA_MAX = 2;
  private static final int BETA_MIN = 3;
  private static final int BETA_MAX = 4;
  private static final int DIGEST_LENGTH = 64;

  @Test
  void directNamesSettingsAndConstraintsComeFromTheCapture() {
    var at = new Place.Position("road.ae", SOURCE_LINE, SOURCE_COLUMN);
    var target =
        element(
            "target",
            "fixture.road",
            at,
            Map.of(
                "one", value(new JsonString("named"), at),
                "many",
                    value(
                        new JsonArray(List.of(new JsonString("missing"), new JsonString("cells"))),
                        at)));
    var named =
        element("named", "fixture.road", at, Map.of("width", value(new JsonInteger(WIDTH), at)));
    var unrelated = element("unrelated", "fixture.road", at, Map.of());
    var cells = element("cells", "kernel", at, Map.of());
    var kind =
        new EditorResult.Kind(
            "fixture.road",
            "road",
            Map.of("one", "ELEMENT", "many", "ELEMENTS", "width", "INTEGER"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("one", "many", "width"),
            Map.of(),
            Map.of());
    var group =
        new EditorResult.Group(
            "fixture.road", "settings", Map.of("limit", "INTEGER"), Set.of(), Map.of(), Map.of());
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of(group));
    byte[] digest = new byte[32];
    var source = new EditorResult.Source(digest);
    var box =
        new EditorResult.Box(WORLD_MIN, WORLD_MIN, WORLD_MIN, WORLD_MAX, WORLD_MAX, WORLD_MAX);
    var alpha =
        new EditorResult.Box(ALPHA_MIN, ALPHA_MIN, ALPHA_MIN, ALPHA_MAX, ALPHA_MAX, ALPHA_MAX);
    var beta = new EditorResult.Box(BETA_MIN, BETA_MIN, BETA_MIN, BETA_MAX, BETA_MAX, BETA_MAX);
    var constraints = new EditorResult.SiteConstraints(box, Map.of("beta", beta, "alpha", alpha));
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of(),
            Map.of("target", Map.of(), "named", Map.of(), "unrelated", Map.of()),
            Map.of("target", source, "named", source, "unrelated", source),
            Map.of("target", source, "named", source, "unrelated", source),
            Optional.of(constraints));
    var load =
        new EditorResult.RegisteredLoad(
            Map.of("fixture.road", "sha256:" + "a".repeat(DIGEST_LENGTH)),
            List.of("fixture.road"),
            Optional.empty());
    var setting =
        new EditorResult.Setting(
            "settings", "fixture.road", at, at, Map.of("limit", value(new JsonInteger(LIMIT), at)));
    var facts =
        new ToolBinding.Facts(
            List.of(target, named, unrelated, cells),
            List.of(setting),
            Optional.of(List.of()),
            Optional.of(load),
            Optional.of(capture));
    var binding =
        new ToolBinding(
            "id",
            Optional.of(BINDING_VERSION),
            Map.of(),
            Map.of(),
            Optional.of(metadata),
            facts,
            true);

    var world = Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    var problem = WorkerProblem.create(binding, target, world, List::copyOf).orElseThrow();
    assertEquals(WIDTH, problem.named(new Name("named")).integer(new Name("width")));
    assertEquals(LIMIT, problem.setting(new Name("settings"), new Name("limit")).integer());
    assertEquals(
        new Box(
            new Position(WORLD_MIN, WORLD_MIN, WORLD_MIN),
            new Position(WORLD_MAX, WORLD_MAX, WORLD_MAX)),
        problem.bounds());
    assertEquals(
        List.of(
            new Box(
                new Position(ALPHA_MIN, ALPHA_MIN, ALPHA_MIN),
                new Position(ALPHA_MAX, ALPHA_MAX, ALPHA_MAX)),
            new Box(
                new Position(BETA_MIN, BETA_MIN, BETA_MIN),
                new Position(BETA_MAX, BETA_MAX, BETA_MAX))),
        problem.protections());
    for (String name : List.of("missing", "cells", "unrelated")) {
      assertEquals(
          "Unknown element: " + name,
          assertThrows(IllegalArgumentException.class, () -> problem.named(new Name(name)))
              .getMessage());
    }
    var invalid =
        new ToolBinding(
            "id",
            Optional.of(BINDING_VERSION),
            Map.of(),
            Map.of(),
            Optional.of(metadata),
            facts,
            false);
    assertTrue(WorkerProblem.create(invalid, target, world, List::copyOf).isEmpty());
  }

  @Test
  void recorderOrdersByXBeforeYWhenTheirOrdersDisagree() {
    var world = Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    var recorder = new WorkerSnapshot(world);
    assertThrows(IllegalStateException.class, () -> recorder.hasBlockEntity(1, 0, 0));
    assertThrows(IllegalStateException.class, () -> recorder.hasBlockEntity(0, 1, 0));
    assertEquals(
        "[[\"entity\",[0,1,0],null],[\"entity\",[1,0,0],null]]",
        new String(CanonicalJson.write(recorder.observations()), StandardCharsets.UTF_8));
  }

  private static EditorResult.Value value(JsonValue value, Place.Position at) {
    return new EditorResult.Value(value, at, at);
  }

  private static EditorResult.Element element(
      String name, String component, Place.Position at, Map<String, EditorResult.Value> members) {
    return new EditorResult.Element(
        name,
        component.equals("kernel") ? "cells" : "road",
        component,
        at,
        at,
        at,
        at,
        Optional.empty(),
        Optional.empty(),
        members);
  }
}
