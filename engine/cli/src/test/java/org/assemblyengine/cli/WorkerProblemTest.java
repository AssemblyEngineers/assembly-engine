package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.CapturedKits;
import org.assemblyengine.engine.solve.CapturedWorld;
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
  private static final int ALPHA_MIN = 3;
  private static final int ALPHA_MAX = 4;
  private static final int BETA_MIN = 1;
  private static final int BETA_MAX = 2;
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
    var facts = capturedFacts(target, at);
    var metadata = roadMetadata();
    var world = Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    var problem =
        WorkerProblem.create(
                binding(metadata, facts, true), target, world, (removed, _) -> List.copyOf(removed))
            .orElseThrow();

    assertEquals(WIDTH, problem.named(new Name("named")).integer(new Name("width")));
    assertEquals(LIMIT, problem.setting(new Name("settings"), new Name("limit")).integer());
    assertEquals(box(WORLD_MIN, WORLD_MAX), problem.bounds());
    // Protection names determine the order even when their boxes run in the opposite order.
    assertEquals(
        List.of(box(ALPHA_MIN, ALPHA_MAX), box(BETA_MIN, BETA_MAX)), problem.protections());
    for (String name : List.of("missing", "cells", "unrelated")) {
      assertEquals(
          "Unknown element: " + name,
          assertThrows(IllegalArgumentException.class, () -> problem.named(new Name(name)))
              .getMessage());
    }
    assertTrue(
        WorkerProblem.create(
                binding(metadata, facts, false),
                target,
                world,
                (removed, _) -> List.copyOf(removed))
            .isEmpty());
  }

  @Test
  void everyKitOfAProblemIsReadThroughTheOneReaderOfItsWorld() {
    var at = new Place.Position("road.ae", SOURCE_LINE, SOURCE_COLUMN);
    var kit = value(new JsonString("plain.aekit"), at);
    var target =
        element(
            "target",
            "fixture.road",
            at,
            Map.of("one", value(new JsonString("named"), at), "kit", kit));
    var named = element("named", "fixture.road", at, Map.of("kit", kit));
    var bare = element("bare", "fixture.road", at, Map.of());
    var capture = kitCapture();
    var binding =
        binding(
            kitMetadata(),
            new ToolBinding.Facts(
                List.of(target, named, bare),
                List.of(),
                Optional.of(List.of()),
                Optional.of(
                    new EditorResult.RegisteredLoad(
                        Map.of("fixture.road", "sha256:" + "a".repeat(DIGEST_LENGTH)),
                        List.of("fixture.road"),
                        Optional.empty())),
                Optional.of(capture)),
            true);
    var read = new ArrayList<String>();
    CapturedKits kits = Engine.capturedKits(capture);
    var world =
        new ReadingWorld((path, bytes, turning) -> {
          read.add(path);
          return kits.kit(path, bytes, turning);
        });

    assertTrue(
        WorkerProblem.create(binding, bare, world, (removed, _) -> List.copyOf(removed))
            .isPresent());
    assertEquals(List.of(), read, "a problem without a kit member reads none");
    assertTrue(
        WorkerProblem.create(binding, target, world, (removed, _) -> List.copyOf(removed))
            .isPresent());
    assertEquals(List.of("data/target.aekit", "data/named.aekit"), read);
  }

  private static EditorResult.AuthoringCapture kitCapture() {
    var digest = new EditorResult.Source(new byte[32]);
    var digests = Map.of("target", digest, "named", digest, "bare", digest);
    var file =
        new EditorResult.Source(
            "kit plain { version = 1 roles = {} legend = {} }\n".getBytes(StandardCharsets.UTF_8));
    return new EditorResult.AuthoringCapture(
        Map.of("data/target.aekit", file, "data/named.aekit", file),
        Map.of(
            "target",
            Map.of("kit", "data/target.aekit"),
            "named",
            Map.of("kit", "data/named.aekit"),
            "bare",
            Map.of()),
        digests,
        digests,
        Optional.of(new EditorResult.SiteConstraints(capturedBox(WORLD_MIN, WORLD_MAX), Map.of())));
  }

  private static EditorResult.Metadata kitMetadata() {
    var kind =
        new EditorResult.Kind(
            "fixture.road",
            "road",
            Map.of("one", "ELEMENT", "kit", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("one", "kit"),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            Set.of("kit"));
    return new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of());
  }

  /// A world whose kits are read by the reader given, and that holds no cell.
  private record ReadingWorld(CapturedKits reader) implements CapturedWorld {
    @Override
    public String block(int x, int y, int z) {
      throw CapturedWorld.unknown(x, y, z);
    }

    @Override
    public Optional<CapturedWorld.State> state(int x, int y, int z) {
      return Optional.empty();
    }

    @Override
    public Optional<Boolean> entity(int x, int y, int z) {
      return Optional.empty();
    }

    @Override
    public Optional<String> biome(int x, int y, int z) {
      return Optional.empty();
    }

    @Override
    public Optional<CapturedKits> kits() {
      return Optional.of(reader);
    }
  }

  @Test
  void onlyAProtectionThatStopsTheTargetReachesTheSolverAndOnlyAnAskIsRecorded() {
    var at = new Place.Position("road.ae", SOURCE_LINE, SOURCE_COLUMN);
    var target = element("target", "fixture.road", at, Map.of());
    var constraints =
        new EditorResult.SiteConstraints(
            capturedBox(WORLD_MIN, WORLD_MAX),
            Map.of(
                "alpha", capturedBox(BETA_MAX, ALPHA_MAX), "beta", capturedBox(BETA_MIN, BETA_MAX)),
            Optional.empty(),
            Optional.empty(),
            Map.of("alpha", Set.of("target"), "beta", Set.of("named")));
    var world = Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    var problem =
        WorkerProblem.create(
                binding(roadMetadata(), capturedFacts(target, at, constraints), true),
                target,
                world,
                (removed, _) -> List.copyOf(removed))
            .orElseThrow();
    var member = new Name("answer");

    assertFalse(context(problem, member).contains("protections"));
    assertEquals(List.of(box(BETA_MIN, BETA_MAX)), problem.protections());
    assertTrue(context(problem, member).contains("\"protections\":[[\"beta\",[[1,1,1],[2,2,2]]]]"));
    var boxes = problem.protectionsForNewElement();
    assertEquals(List.of(box(BETA_MAX, ALPHA_MAX), box(BETA_MIN, BETA_MAX)), boxes);
    assertThrows(UnsupportedOperationException.class, boxes::clear);
    var both = context(problem, member);
    assertTrue(
        both.contains(
            "\"protectionsForNewElement\":[[\"alpha\",[[2,2,2],[4,4,4]]],"
                + "[\"beta\",[[1,1,1],[2,2,2]]]]"));
    problem.protectionsForNewElement();
    assertEquals(both, context(problem, member));
  }

  @Test
  void anAskWhoseEmptyAnswerIsIgnoredIsRecorded() {
    var at = new Place.Position("road.ae", SOURCE_LINE, SOURCE_COLUMN);
    var target = element("target", "fixture.road", at, Map.of());
    var constraints = new EditorResult.SiteConstraints(capturedBox(WORLD_MIN, WORLD_MAX), Map.of());
    var world = Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    var problem =
        WorkerProblem.create(
                binding(roadMetadata(), capturedFacts(target, at, constraints), true),
                target,
                world,
                (removed, _) -> List.copyOf(removed))
            .orElseThrow();

    var member = new Name("answer");
    problem.protectionsForNewElement();
    assertTrue(context(problem, member).contains("\"protectionsForNewElement\":[]"));
    assertFalse(context(problem, member).contains("\"protections\":"));
    problem.protections();
    assertTrue(context(problem, member).contains("\"protections\":[]"));
  }

  private static String context(WorkerProblem problem, Name member) {
    return new String(problem.context(member), StandardCharsets.UTF_8);
  }

  private static EditorResult.Metadata roadMetadata() {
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
    return new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of(group));
  }

  private static ToolBinding.Facts capturedFacts(EditorResult.Element target, Place.Position at) {
    var constraints =
        new EditorResult.SiteConstraints(
            capturedBox(WORLD_MIN, WORLD_MAX),
            Map.of(
                "beta",
                capturedBox(BETA_MIN, BETA_MAX),
                "alpha",
                capturedBox(ALPHA_MIN, ALPHA_MAX)));
    return capturedFacts(target, at, constraints);
  }

  private static ToolBinding.Facts capturedFacts(
      EditorResult.Element target, Place.Position at, EditorResult.SiteConstraints constraints) {
    var named =
        element("named", "fixture.road", at, Map.of("width", value(new JsonInteger(WIDTH), at)));
    var unrelated = element("unrelated", "fixture.road", at, Map.of());
    var cells = element("cells", "kernel", at, Map.of());
    var source = new EditorResult.Source(new byte[32]);
    var digests = Map.of("target", source, "named", source, "unrelated", source);
    var capture =
        new EditorResult.AuthoringCapture(
            Map.of(),
            Map.of("target", Map.of(), "named", Map.of(), "unrelated", Map.of()),
            digests,
            digests,
            Optional.of(constraints));
    var load =
        new EditorResult.RegisteredLoad(
            Map.of("fixture.road", "sha256:" + "a".repeat(DIGEST_LENGTH)),
            List.of("fixture.road"),
            Optional.empty());
    var setting =
        new EditorResult.Setting(
            "settings", "fixture.road", at, at, Map.of("limit", value(new JsonInteger(LIMIT), at)));
    return new ToolBinding.Facts(
        List.of(target, named, unrelated, cells),
        List.of(setting),
        Optional.of(List.of()),
        Optional.of(load),
        Optional.of(capture));
  }

  private static ToolBinding binding(
      EditorResult.Metadata metadata, ToolBinding.Facts facts, boolean eligible) {
    return new ToolBinding(
        "id",
        Optional.of(BINDING_VERSION),
        Map.of(),
        Map.of(),
        Optional.of(metadata),
        facts,
        eligible);
  }

  private static EditorResult.Box capturedBox(int min, int max) {
    return new EditorResult.Box(min, min, min, max, max, max);
  }

  private static Box box(int min, int max) {
    return new Box(new Position(min, min, min), new Position(max, max, max));
  }

  @Test
  void recorderOrdersByXBeforeYWhenTheirOrdersDisagree() {
    var world = Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    var recorder = new WorkerSnapshot(world);
    assertThrows(IllegalStateException.class, () -> recorder.hasBlockEntity(1, 0, 0));
    assertThrows(IllegalStateException.class, () -> recorder.hasBlockEntity(0, 1, 0));
    assertEquals(
        "{\"cells\":[{\"entity\":null}],\"runs\":[[0,0,1,1,0],[1,0,0,1,0]]}",
        new String(CanonicalJson.write(recorder.observations().encode()), StandardCharsets.UTF_8));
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
