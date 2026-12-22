package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.registry.MemberPresentationFixtures.base;
import static org.assemblyengine.engine.registry.MemberPresentationFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.MemberPresentationCases;
import org.assemblyengine.engine.MemberPresentationCases.Owner;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.MemberPresentationFixtures;
import org.assemblyengine.engine.registry.MemberPresentationFixtures.Definition;
import org.assemblyengine.engine.registry.MemberPresentationFixtures.Presentation;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs ordinary and fallback reads inside registered lowerers served by the engine's binder.
class MemberPresentationLoweringConformanceTest {
  private static final int FIRST_ROW = 0;
  private static final Registry REGISTRY =
      new Registry(
          "1.20.1",
          Map.of("minecraft", "1.20.1"),
          Map.of(
              "minecraft:air", RegistryFixtures.family(new Registry.States(Map.of(), Map.of()))));

  @TestFactory
  Stream<DynamicTest> everyLoweringCase() throws IOException {
    Tree catalog = read(base("components.json"));
    return MemberPresentationCases.discover(Owner.LOWERING).stream()
        .map(directory ->
            dynamicTest(directory.getFileName().toString(), () -> run(directory, catalog)));
  }

  private static void run(Path directory, Tree catalog) throws IOException {
    Tree input = read(directory.resolve("input.json"));
    JsonValue actual =
        switch (directory.getFileName().toString()) {
          case "lowering" -> defaults(catalog, input);
          case "condition-neutrality" -> conditions(directory, catalog, input);
          default -> throw new AssertionError(directory);
        };
    assertEquals(read(directory.resolve("expected.json")).value(), actual);
  }

  private static JsonValue defaults(Tree catalog, Tree input) throws IOException {
    var annotated =
        MemberPresentationFixtures.kind(
            catalog, "fixture.presentation", "profile", Presentation.ANNOTATED);
    var bare =
        MemberPresentationFixtures.kind(
            catalog, "fixture.presentation", "profile", Presentation.BARE);
    var files = files(base("site.ae"), base("profiles.ae"));
    var annotatedTrace = new ScalarTrace();
    var bareTrace = new ScalarTrace();

    var with =
        lower(
            annotated,
            files,
            new ClearSpec(
                MemberPresentationFixtures.words(input.member("lowering").member("elements")),
                "rows.area",
                annotated.declaration("height")),
            element -> annotatedTrace.observe(element, input, annotated));
    var without =
        lower(
            bare,
            files,
            new ClearSpec(
                MemberPresentationFixtures.words(input.member("lowering").member("elements")),
                "rows.area",
                bare.declaration("height")),
            element -> bareTrace.observe(element, input, bare));

    assertEquals(without, with, "binding, returned forms and lowered cells");
    return new JsonObject(
        Map.of(
            "fallback", new JsonObject(annotatedTrace.fallback),
            "withPresentation", annotatedTrace.identity(with),
            "withoutPresentation", bareTrace.identity(without)));
  }

  private static JsonValue conditions(Path directory, Tree catalog, Tree input) throws IOException {
    var annotated =
        MemberPresentationFixtures.kind(
            catalog, "fixture.terrain", "terrain", Presentation.ANNOTATED);
    var bare =
        MemberPresentationFixtures.kind(catalog, "fixture.terrain", "terrain", Presentation.BARE);
    var valid = files(base("terrain-site.ae"), base("terrain.ae"));
    var missing = files(base("terrain-site.ae"), directory.resolve("missing.ae"));

    var with = terrain(annotated, valid, missing, input.member("lowering"));
    var without = terrain(bare, valid, missing, input.member("lowering"));

    assertEquals(without, with, "condition facts affected ordinary binding or lowering");
    return new JsonObject(
        Map.of(
            "validFindings", findings(with.valid().binding().findings()),
            "missingFindings", findings(with.missing()),
            "writtenPoints", with.points().get("defaulted"),
            "ordinaryReads", new JsonObject(with.reads()),
            "forms", forms(with.valid().forms())));
  }

  /// The terrain binding and lowering results, including the ordinary reads.
  private record TerrainTrace(
      Run valid,
      List<Finding> missing,
      Map<String, JsonArray> points,
      Map<String, JsonValue> reads) {}

  private static TerrainTrace terrain(
      Definition kind, Map<String, byte[]> valid, Map<String, byte[]> missing, Tree spec) {
    var points = new LinkedHashMap<String, JsonArray>();
    var reads = new LinkedHashMap<String, JsonValue>();
    var clear =
        new ClearSpec(
            MemberPresentationFixtures.words(spec.member("elements")),
            spec.member("box").string(),
            kind.declaration(spec.member("offset").string()));
    var trace =
        lower(
            kind,
            valid,
            clear,
            element -> {
              var written = element.positions(new Name("points"));
              points.put(
                  element.name().text(),
                  new JsonArray(
                      written.stream()
                          .<JsonValue>map(MemberPresentationLoweringConformanceTest::position)
                          .toList()));
              switch (element.name().text()) {
                case "defaulted" -> {
                  reads.put("memberPad", box(Target.of(element, "pad").box()));
                  reads.put("rowPad", box(Target.of(element, "rows.pad").box()));
                }
                case "hill" ->
                    reads.put(
                        "rowRise", new JsonInteger(Target.of(element, "rows.rise").integer()));
                default -> {}
              }
            });
    var loaded =
        kind.load(_ -> {
          throw new AssertionError("refused binding cannot lower");
        });
    return new TerrainTrace(trace, TestSites.check(missing, loaded.kinds()), points, reads);
  }

  /// The captured binding and the forms and cells produced by its lowerers.
  private record Run(
      SiteCheck.Inspection binding, List<Lowered> cells, Map<String, List<Form>> forms) {}

  /// The member paths read by the fixture's ordinary clear lowerer.
  private record ClearSpec(List<String> names, String box, Member offset) {}

  private static Run lower(
      Definition kind, Map<String, byte[]> files, ClearSpec spec, Consumer<Element> observe) {
    List<String> names = spec.names();
    Member offset = spec.offset();
    var forms = new LinkedHashMap<String, List<Form>>();

    var loaded =
        kind.load(element -> {
          observe.accept(element);
          String name = element.name().text();
          if (!names.contains(name)) return List.of();

          long rise =
              offset.presence() == Member.Presence.REQUIRED || element.has(offset.name())
                  ? element.integer(offset.name())
                  : 0;
          Box written = Target.of(element, spec.box()).box();
          var clear =
              new Form.Clear(new Box(shift(written.min(), rise), shift(written.max(), rise)));
          List<Form> produced = List.of(clear);
          forms.put(name, produced);
          return produced;
        });

    var bound = SiteCheck.inspect(files, loaded.kinds(), files::containsKey);
    assertEquals(List.of(), bound.findings(), "binding of " + kind.name());
    Site site = bound.boundSite().orElseThrow();
    var inputs = new Lowering.Inputs(site, snapshot(), REGISTRY, Map.of(), Map.of(), Map.of());
    List<Lowered> cells = Lowering.lower(loaded.registrations(), inputs);

    assertEquals(
        site.extensions().stream().map(Site.Extension::name).toList(),
        cells.stream().map(element -> element.element().name()).toList(),
        "lowering returned a result for each bound element");
    assertEquals(names.stream().sorted().toList(), forms.keySet().stream().sorted().toList());
    for (Lowered element : cells) {
      String name = element.element().name();
      if (forms.containsKey(name)) {
        var composed = assertInstanceOf(Lowered.Composed.class, element, name);
        assertFalse(composed.cells().isEmpty(), name + " did not lower a clear");
      }
    }
    return new Run(bound, cells, forms);
  }

  private static Map<String, byte[]> files(Path site, Path design) throws IOException {
    return Map.of(
        "site.ae",
        Files.readAllBytes(site),
        design.getFileName().toString(),
        Files.readAllBytes(design));
  }

  private static StoredSnapshot snapshot() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var runs = List.of(new SnapshotChunk.Run(0, 16 * 16 * 32));
    var chunk = new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(air), runs);
    return new StoredSnapshot(
        "minecraft:overworld", 0, -16, 32, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
  }

  private static Position shift(Position point, long rise) {
    return new Position(point.x(), Math.addExact(point.y(), rise), point.z());
  }

  private static JsonArray position(Position point) {
    return new JsonArray(
        List.of(
            new JsonInteger(point.x()), new JsonInteger(point.y()), new JsonInteger(point.z())));
  }

  private static JsonObject forms(Map<String, List<Form>> forms) {
    var result = new LinkedHashMap<String, JsonValue>();
    forms.forEach((name, list) ->
        result.put(
            name,
            new JsonArray(
                list.stream().map(MemberPresentationLoweringConformanceTest::form).toList())));
    return new JsonObject(result);
  }

  private static JsonValue form(Form form) {
    var clear = assertInstanceOf(Form.Clear.class, form);
    return new JsonObject(Map.of("form", new JsonString("Clear"), "box", box(clear.box())));
  }

  private static JsonObject box(Box box) {
    return new JsonObject(Map.of("min", position(box.min()), "max", position(box.max())));
  }

  private static JsonArray findings(List<Finding> findings) {
    var lines =
        findings.stream()
            .<JsonValue>map(finding -> {
              var place = assertInstanceOf(Place.Position.class, finding.place());
              var named = assertInstanceOf(Finding.Named.class, finding);
              return new JsonString(
                  finding.code().text()
                      + " "
                      + finding.cause().text()
                      + " "
                      + place.path()
                      + " "
                      + place.line()
                      + ":"
                      + place.column()
                      + " "
                      + named.name());
            })
            .toList();
    return new JsonArray(lines);
  }

  /// Captures results from the lowerer's bound element and row views, not the source text.
  private static final class ScalarTrace {
    final Map<String, JsonValue> digests = new LinkedHashMap<>();
    final Map<String, JsonValue> fallback = new LinkedHashMap<>();
    final Map<String, JsonValue> ordinary = new LinkedHashMap<>();

    void observe(Element element, Tree input, Definition kind) {
      String name = element.name().text();
      var digest = element.digest();
      byte[] bytes = new byte[digest.remaining()];
      digest.get(bytes);
      digests.put(name, new JsonString(HexFormat.of().formatHex(bytes)));

      if (!kind.presentation().members().isEmpty()) {
        for (Tree query : input.member("reads").array()) {
          if (query.member("element").string().equals(name)) {
            fallback.put(query.member("id").string(), fallback(element, query, kind));
          }
        }
      }
      for (Tree query : input.member("ordinary").array()) {
        if (query.member("element").string().equals(name)) {
          var target = Target.of(element, query.member("member").string());
          ordinary.put(query.member("id").string(), target.ordinary());
        }
      }
    }

    JsonValue identity(Run run) {
      Site site = run.binding().boundSite().orElseThrow();
      var cells = new LinkedHashMap<String, JsonValue>();
      for (Lowered lowered : run.cells()) {
        String name = lowered.element().name();
        if (!run.forms().containsKey(name)) continue;
        var composed = assertInstanceOf(Lowered.Composed.class, lowered);
        cells.put(
            name,
            new JsonArray(
                composed.cells().keySet().stream()
                    .<JsonValue>map(MemberPresentationLoweringConformanceTest::position)
                    .toList()));
      }
      return new JsonObject(
          Map.of(
              "model",
              new JsonString(ModelHash.of(site.files())),
              "elements",
              new JsonObject(digests),
              "binds",
              JsonBoolean.TRUE,
              "cells",
              new JsonObject(cells),
              "forms",
              forms(run.forms()),
              "ordinary",
              new JsonObject(ordinary)));
    }
  }

  private static JsonValue fallback(Element element, Tree query, Definition kind) {
    String path = query.member("member").string();
    var target = Target.of(element, path);
    var candidate =
        query
            .optional("declaration")
            .map(MemberPresentationFixtures::declaration)
            .orElseGet(() -> kind.declaration(path));
    var type = Member.Type.valueOf(query.member("type").string());
    try {
      return target.fallback(candidate, type);
    } catch (IllegalArgumentException refusal) {
      return new JsonString(refusal.getClass().getSimpleName());
    }
  }

  /// A member or first-row field to read through its bound extension view.
  private record Target(Element element, Optional<RecordValue> row, Name name) {
    static Target of(Element element, String path) {
      String[] names = path.split("\\.", -1);
      var first = new Name(names[0]);
      return switch (names.length) {
        case 1 -> new Target(element, Optional.empty(), first);
        case 2 ->
            new Target(element, Optional.of(element.record(first, FIRST_ROW)), new Name(names[1]));
        default -> throw new AssertionError("not a member or field: " + path);
      };
    }

    Box box() {
      return row.isPresent() ? row.get().box(name) : element.box(name);
    }

    private long integer() {
      return row.isPresent() ? row.get().integer(name) : element.integer(name);
    }

    JsonValue ordinary() {
      boolean has = row.isPresent() ? row.get().has(name) : element.has(name);
      if (!has) assertThrows(IllegalStateException.class, this::integer, name.text());
      return new JsonObject(
          Map.of(
              "has",
              has ? JsonBoolean.TRUE : JsonBoolean.FALSE,
              "value",
              has ? new JsonInteger(integer()) : JsonNull.NULL));
    }

    JsonValue fallback(Member candidate, Member.Type type) {
      return switch (type) {
        case INTEGER ->
            new JsonInteger(
                row.isPresent()
                    ? row.get().integerOrDefault(candidate)
                    : element.integerOrDefault(candidate));
        case CHOICE ->
            new JsonInteger(
                row.isPresent()
                    ? row.get().choiceOrDefault(candidate)
                    : element.choiceOrDefault(candidate));
        case NUMBER ->
            exact(
                row.isPresent()
                    ? row.get().numberOrDefault(candidate)
                    : element.numberOrDefault(candidate));
        case BOX, RESOURCE_ID, ELEMENT, DATA_FILE, POSITIONS, RECORDS, ELEMENTS, INTEGERS, NAME ->
            throw new AssertionError("not a fallback type: " + type);
      };
    }

    private static JsonString exact(Rational number) {
      String text = Long.toString(number.numerator());
      return new JsonString(number.denominator() == 1 ? text : text + "/" + number.denominator());
    }
  }
}
