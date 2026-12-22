package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.Physics;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/block-packs` through the component registry.
/// Each case is a site directory. A read of it is expected to give the findings of `findings.txt`
/// or the families of `families.txt`, and a load of a case with findings the same findings. Each
/// family a read gives carries the default payload, the mask, the connection rules, the physics and
/// the corner of its declaration, which planning and apply use. Every entry class of a case's jars
/// has a major version the Java Virtual Machine refuses, so a read or load that defined one, even
/// without initializing it, would throw instead of giving the outcome. The cases are found by
/// listing the directory, so a new case runs without a change here and an empty directory fails.
class BlockPacksConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "block-packs");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(cases.isEmpty(), "the block-packs fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static void run(Path site) throws IOException {
    Path findings = site.resolve("findings.txt");
    Outcome<Families> read = ComponentRegistry.read(site);
    if (Files.exists(findings)) {
      var refused = (Outcome.Refused<Families>) read;
      assertEquals(lines(findings), lines(refused), "the findings of a read");
      var load = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);
      assertEquals(lines(findings), lines(load), "the findings of a load");
      return;
    }

    var families = ((Outcome.Done<Families>) read).value();
    assertEquals(
        lines(site.resolve("families.txt")),
        families.families().stream()
            .map(f -> f.block() + " " + f.origin().component() + " " + f.fingerprint())
            .toList(),
        "the families");

    for (Family family : families.families()) {
      JsonValue declaration = value(family.declared().declaration());
      assertEquals(
          BlockPacks.fingerprint(family.block(), declaration).text(),
          family.fingerprint(),
          "the fingerprint of " + family.block() + " covers its declaration");
      assertEquals(payload(declaration), family.defaultPayload(), "the default payload");
      assertEquals(mask(declaration), family.mask(), "the mask of " + family.block());
      assertEquals(
          connections(declaration),
          family.connections(),
          "the connection rules of " + family.block());
      assertEquals(physics(declaration), family.physics(), "the physics of " + family.block());
      assertEquals(corner(declaration), family.corner(), "the corner of " + family.block());
    }
  }

  /// The `corner` member of a declaration, when it has one.
  private static Optional<Corner> corner(JsonValue declaration) {
    Map<String, JsonValue> family = members(declaration);
    if (!family.containsKey("corner")) {
      return Optional.empty();
    }
    Map<String, JsonValue> corner = members(member(family, "corner"));
    return Optional.of(
        new Corner(
            text(member(corner, "property")),
            text(member(corner, "facing")),
            text(member(corner, "half")),
            text(member(corner, "straight")),
            text(member(corner, "inner_left")),
            text(member(corner, "inner_right")),
            text(member(corner, "outer_left")),
            text(member(corner, "outer_right"))));
  }

  /// The `physics` member of a declaration, when it has one.
  private static Optional<Physics> physics(JsonValue declaration) {
    Map<String, JsonValue> family = members(declaration);
    if (!family.containsKey("physics")) {
      return Optional.empty();
    }
    Map<String, JsonValue> physics = members(member(family, "physics"));
    var kept = new TreeMap<String, String>();
    if (physics.containsKey("kept")) {
      members(member(physics, "kept")).forEach((name, value) -> kept.put(name, text(value)));
    }
    return Optional.of(
        new Physics(
            Physics.Role.valueOf(text(member(physics, "role")).toUpperCase(Locale.ROOT)), kept));
  }

  /// The `mask` member of a declaration.
  private static Mask mask(JsonValue declaration) {
    Map<String, JsonValue> mask = members(member(members(declaration), "mask"));
    List<List<String>> fields =
        elements(member(mask, "fields")).stream().map(BlockPacksConformanceTest::strings).toList();
    return new Mask(
        strings(member(mask, "properties")), fields, strings(member(mask, "transition")));
  }

  /// The `connections` member of a declaration, by the property each rule predicts, or no rule.
  private static Map<String, Connection> connections(JsonValue declaration) {
    var rules = new TreeMap<String, Connection>();
    Map<String, JsonValue> family = members(declaration);
    if (!family.containsKey("connections")) {
      return rules;
    }
    members(member(family, "connections"))
        .forEach((property, value) -> {
          Map<String, JsonValue> rule = members(value);
          var neighbors = new ArrayList<Connection.Neighbor>();
          for (JsonValue entry : elements(member(rule, "neighbors"))) {
            Map<String, JsonValue> neighbor = members(entry);
            if (neighbor.containsKey("sturdy")) {
              neighbors.add(
                  new Connection.Neighbor.Sturdy(
                      Registry.Direction.valueOf(
                          text(member(neighbor, "sturdy")).toUpperCase(Locale.ROOT))));
              continue;
            }
            var when = new TreeMap<String, String>();
            if (neighbor.containsKey("when")) {
              members(member(neighbor, "when")).forEach((name, held) -> when.put(name, text(held)));
            }
            neighbors.add(new Connection.Neighbor.Block(text(member(neighbor, "block")), when));
          }
          rules.put(
              property,
              new Connection(
                  Registry.Direction.valueOf(
                      text(member(rule, "direction")).toUpperCase(Locale.ROOT)),
                  text(member(rule, "connected")),
                  text(member(rule, "unconnected")),
                  neighbors,
                  Optional.ofNullable(rule.get("covered")).map(BlockPacksConformanceTest::text)));
        });
    return rules;
  }

  /// The member of the name, which the schema requires.
  private static JsonValue member(Map<String, JsonValue> members, String name) {
    JsonValue value = members.get(name);
    if (value == null) {
      throw new AssertionError("a declaration's object has no " + name);
    }
    return value;
  }

  private static Map<String, JsonValue> members(JsonValue value) {
    return assertInstanceOf(JsonObject.class, value).members();
  }

  private static List<JsonValue> elements(JsonValue value) {
    return assertInstanceOf(JsonArray.class, value).elements();
  }

  private static String text(JsonValue value) {
    return assertInstanceOf(JsonString.class, value).value();
  }

  private static List<String> strings(JsonValue value) {
    return elements(value).stream().map(BlockPacksConformanceTest::text).toList();
  }

  /// The value a declaration's canonical text holds.
  private static JsonValue value(String declaration) {
    var read = CanonicalJson.read(declaration.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(ReadResult.Accepted.class, read, "a declaration is canonical").value();
  }

  /// The `default_payload` member of a declaration.
  private static Optional<String> payload(JsonValue declaration) {
    var object = assertInstanceOf(JsonObject.class, declaration);
    return Optional.ofNullable(object.members().get("default_payload"))
        .map(member -> assertInstanceOf(JsonString.class, member).value());
  }

  /// A refusal's findings as `findings.txt` writes them: code, cause, place and named part.
  private static List<String> lines(Outcome.Refused<?> refused) {
    return refused.findings().stream().map(BlockPacksConformanceTest::line).toList();
  }

  private static String line(Finding finding) {
    var file = assertInstanceOf(Place.WholeFile.class, finding.place());
    var named = assertInstanceOf(Finding.Named.class, finding);
    return finding.code().text()
        + " "
        + finding.cause().text()
        + " "
        + file.path()
        + " "
        + named.name();
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8).lines().toList();
  }
}
