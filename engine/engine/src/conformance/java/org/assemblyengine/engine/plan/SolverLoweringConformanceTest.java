package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.plan.SolverInputSites.position;
import static org.assemblyengine.engine.plan.SolverInputSites.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.lower.SolverLowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.FormLowering;
import org.assemblyengine.engine.solve.FormLowering.Result;
import org.assemblyengine.engine.solve.LoweredBlockObservations;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every line of `engine/conformance/fixtures/solver-lowering/cases.jsonl` through the
/// lowering a solver calls, and checks its cells and slots, its refusal or its exception, and the
/// blocks it leaves in the solved context.
class SolverLoweringConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solver-lowering", "cases.jsonl");
  private static final String COMPONENT = "fixture.lowering";
  private static final String KIND = "road";
  private static final String ROLES = "lowering:";
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(15, 15, 15));
  private static final String SIGN = "fixture:sign";

  // {label: "", lines: 2}
  private static final String SIGN_PAYLOAD = "CgAACAAFbGFiZWwAAAMABWxpbmVzAAAAAgA=";

  private static final Map<String, Class<? extends RuntimeException>> EXCEPTIONS =
      Map.of("IllegalArgumentException", IllegalArgumentException.class);

  @TestFactory
  List<DynamicTest> everyCase() throws IOException {
    var lines = Files.readAllLines(CASES, StandardCharsets.UTF_8);
    assertFalse(lines.isEmpty(), "the solver lowering fixtures hold no case");
    var tests = new ArrayList<DynamicTest>();
    for (String line : lines) {
      var fields = parse(line).members();
      tests.add(DynamicTest.dynamicTest(text(fields.get("case")), () -> run(fields)));
    }
    return tests;
  }

  private static void run(Map<String, JsonValue> row) {
    var forms = array(row.get("forms")).stream().map(SolverLoweringConformanceTest::form).toList();
    var observations = new LoweredBlockObservations(new Registered(lowering()));
    if (row.containsKey("throws")) {
      assertThrows(
          EXCEPTIONS.get(text(row.get("throws"))),
          () -> observations.lower(COMPONENT, KIND, BOUNDS, forms));
    } else {
      Result result = observations.lower(COMPONENT, KIND, BOUNDS, forms);
      if (row.containsKey("refused")) {
        Result.Refused refused = assertInstanceOf(Result.Refused.class, result);
        assertEquals(
            array(row.get("refused")).stream().map(SolverInputSites::text).toList(),
            refused.causes().stream().map(Cause::text).toList());
      } else {
        Result.Laid laid = assertInstanceOf(Result.Laid.class, result);
        assertEquals(row.get("cells"), cells(laid));
        assertEquals(row.get("slots"), slots(laid));
      }
    }
    assertEquals(row.get("blocks"), listed(observations.observation().orElseThrow()));
  }

  /// The recorded blocks, with whether the registry lists each in place of its fingerprint.
  private static JsonValue listed(JsonValue observation) {
    if (!(observation instanceof JsonObject blocks)) {
      return observation;
    }
    var listed = new LinkedHashMap<String, JsonValue>();
    blocks
        .members()
        .forEach((block, print) ->
            listed.put(block, print == JsonNull.NULL ? JsonBoolean.FALSE : JsonBoolean.TRUE));
    return new JsonObject(listed);
  }

  private static JsonArray cells(Result.Laid laid) {
    var cells = new ArrayList<JsonValue>();
    laid.cells()
        .forEach((at, cell) -> {
          var properties = new LinkedHashMap<String, JsonValue>();
          cell.state()
              .properties()
              .forEach((name, value) -> properties.put(name, new JsonString(value)));
          cells.add(
              new JsonArray(
                  List.of(
                      json(at),
                      new JsonString(cell.state().block()),
                      new JsonObject(properties),
                      cell.part()
                          .<JsonValue>map(part -> new JsonString(part.tag()))
                          .orElse(JsonNull.NULL))));
        });
    return new JsonArray(cells);
  }

  private static JsonObject slots(Result.Laid laid) {
    var slots = new LinkedHashMap<String, JsonValue>();
    laid.slots()
        .forEach((name, slot) ->
            slots.put(
                name,
                slot.outside()
                    ? new JsonString("outside")
                    : new JsonArray(
                        slot.points().stream()
                            .<JsonValue>map(point ->
                                new JsonArray(
                                    List.of(
                                        json(point.at()), new JsonString(point.facing().name()))))
                            .toList())));
    return new JsonObject(slots);
  }

  private static JsonArray json(Position at) {
    return new JsonArray(
        List.of(new JsonInteger(at.x()), new JsonInteger(at.y()), new JsonInteger(at.z())));
  }

  /// One form of a case, whose first entry names it.
  private static Form form(JsonValue row) {
    var values = array(row);
    return switch (text(values.getFirst())) {
      case "solid" -> new Form.Solid(box(values.get(1)), part(values.get(2)));
      case "clear" -> new Form.Clear(box(values.get(1)));
      case "cells" -> new Form.Cells(parts(values.get(1)));
      case "stamp" ->
          new Form.Stamp(
              new Anchor.At(position(values.get(1))),
              Math.toIntExact(integer(values.get(2))),
              parts(values.get(3)));
      case "mark" -> new Form.Mark(new Name(text(values.get(1))), anchor(values.get(2)));
      case "feature" ->
          new Form.Feature(
              new Name(text(values.get(1))), new Value.OfInteger(integer(values.get(2))));
      case "sweep" -> sweep(values);
      case "keyed" -> varying(values.get(1), List.of(), keys(values.get(2)), List.of());
      case "braced" ->
          varying(values.get(1), sections(values.get(2)), List.of(), braces(values.get(3)));
      case "columns" -> new Form.Columns(box(values.get(1)), part(values.get(2)), List.of());
      case "removal" -> new Form.Removal(box(values.get(1)), List.of("minecraft:stone"));
      case "guarded" ->
          new Form.GuardedSolid(
              box(values.get(1)), part(values.get(2)), List.of("minecraft:stone"));
      default -> throw new AssertionError("a form that means nothing: " + row);
    };
  }

  private static Form.Sweep sweep(List<JsonValue> values) {
    List<Long> radii =
        array(values.get(2)).stream().map(SolverLoweringConformanceTest::integer).toList();
    List<Slot> slots =
        array(values.get(4)).stream()
            .map(SolverInputSites::array)
            .map(slot ->
                new Slot(
                    new Name(text(slot.get(0))),
                    integer(slot.get(1)),
                    integer(slot.get(2)),
                    integer(slot.get(3))))
            .toList();
    return new Form.Sweep(path(values.get(1)), radii, sections(values.get(3)), slots);
  }

  /// A segmented sweep whose profile varies along its path.
  private static Form.Sweep varying(
      JsonValue corners, List<Section> profile, List<Key> keys, List<Brace> braces) {
    List<Anchor> path = path(corners);
    return new Form.Sweep(
        path,
        Collections.nCopies(path.size(), 0L),
        org.assemblyengine.extension.api.space.Path.Laying.SEGMENTED,
        profile,
        List.of(),
        keys,
        braces);
  }

  private static List<Anchor> path(JsonValue corners) {
    return array(corners).stream().<Anchor>map(corner -> new Anchor.At(position(corner))).toList();
  }

  private static List<Section> sections(JsonValue rows) {
    return array(rows).stream()
        .map(SolverInputSites::array)
        .map(section -> {
          long up = integer(section.get(1));
          Optional<Name> name =
              section.size() > 3 ? Optional.of(new Name(text(section.get(3)))) : Optional.empty();
          return new Section(integer(section.get(0)), up, up, part(section.get(2)), name);
        })
        .toList();
  }

  private static List<Key> keys(JsonValue rows) {
    return array(rows).stream()
        .map(SolverInputSites::array)
        .map(key -> new Key(new Place.Station(integer(key.get(0))), sections(key.get(1))))
        .toList();
  }

  private static List<Brace> braces(JsonValue rows) {
    return array(rows).stream()
        .map(SolverInputSites::array)
        .map(brace ->
            new Brace(
                new Brace.End(new Name(text(brace.get(0)))),
                new Brace.End(new Name(text(brace.get(1)))),
                integer(brace.get(2)),
                integer(brace.get(3)),
                integer(brace.get(4)),
                new Brace.Parts(part(brace.get(5)))))
        .toList();
  }

  private static Anchor anchor(JsonValue value) {
    if (value instanceof JsonArray) {
      return new Anchor.At(position(value));
    }
    return switch (text(value)) {
      case "named" -> new Anchor.Named(new Name("other"), new Name("top"));
      case "ground" -> new Anchor.GroundBelow(new Anchor.At(new Position(1, 9, 1)), List.of());
      default -> throw new AssertionError("an anchor that means nothing: " + value);
    };
  }

  private static Map<Position, Part> parts(JsonValue rows) {
    var parts = new LinkedHashMap<Position, Part>();
    for (JsonValue row : array(rows)) {
      parts.put(position(array(row).get(0)), part(array(row).get(1)));
    }
    return parts;
  }

  private static Part part(JsonValue row) {
    var values = array(row);
    var properties = new LinkedHashMap<String, String>();
    ((JsonObject) values.get(3))
        .members()
        .forEach((name, value) -> properties.put(name, text(value)));
    var content = new BlockState(text(values.get(2)), properties);
    Role role = role(text(values.get(0)));
    String tag = text(values.get(1));
    return values.size() > 4
        ? Part.withPayload(role, tag, content, text(values.get(4)))
        : Part.of(role, tag, content);
  }

  private static Role role(String name) {
    return new Role(new RoleName(ROLES + name), SpatialClass.BODY, Scope.UNSCOPED);
  }

  private static Box box(JsonValue value) {
    return new Box(position(array(value).get(0)), position(array(value).get(1)));
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  private static FormLowering lowering() {
    var roles = new TreeMap<String, Role>();
    roles.put(ROLES + "deck", role("deck"));
    var kind =
        new Registration(
            KIND,
            COMPONENT,
            List.of(),
            List.of(Member.required(new Name("span"), Member.Type.INTEGER)),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            roles);
    return new SolverLowering(
        registry(),
        List.of(kind),
        Map.of(SIGN, SIGN_PAYLOAD),
        Map.of(SIGN, List.of(List.of("label"))));
  }

  private static Registry registry() {
    var none = new Registry.States(Map.of(), Map.of());
    var blocks = new TreeMap<String, Registry.Family>();
    blocks.put("minecraft:air", RegistryFixtures.family(none));
    blocks.put("minecraft:stone", RegistryFixtures.family(none));
    blocks.put("minecraft:chest", RegistryFixtures.family(none, RegistryFixtures.blockEntity()));
    blocks.put(SIGN, RegistryFixtures.family(none, RegistryFixtures.blockEntity()));
    blocks.put(
        "minecraft:oak_stairs",
        RegistryFixtures.family(
            new Registry.States(
                Map.of(
                    "facing",
                    List.of("north", "east", "south", "west"),
                    "half",
                    List.of("bottom", "top")),
                Map.of("facing", "north", "half", "bottom"))));
    blocks.put(
        "fixture:lever",
        RegistryFixtures.family(
            new Registry.States(
                Map.of("side", List.of("north", "east")), Map.of("side", "north"))));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  /// A captured world whose only input is the registry the lowering holds.
  private record Registered(FormLowering lowering) implements CapturedWorld {
    @Override
    public Optional<FormLowering> formLowering() {
      return Optional.of(lowering);
    }

    @Override
    public String block(int x, int y, int z) {
      throw CapturedWorld.unknown(x, y, z);
    }

    @Override
    public Optional<State> state(int x, int y, int z) {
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
  }
}
