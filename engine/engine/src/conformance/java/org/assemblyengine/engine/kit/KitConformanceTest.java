package org.assemblyengine.engine.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.registry.DeclaredFamilies;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/kits` through the kit reader: its findings,
/// or the kit as `kit.json` shows it, and the same answer from a second reading under another
/// default locale. The cases are found by listing the directory. Each case's kit also formats to
/// its `canonical.aekit`, or to its own bytes without one.
class KitConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "kits");
  private static final String KIT = "kit.aekit";
  // The one case whose kit does not match the grammar, so that it has no canonical form.
  private static final String UNMATCHED = "syntax";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the kit fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    byte[] bytes = Files.readAllBytes(directory.resolve(KIT));
    Registry registry = registry(directory.resolve("registry.json"));
    Path declared = directory.resolve("families.json");
    FamilyDeclarations families = Files.exists(declared) ? DeclaredFamilies.read(declared) : null;
    Outcome<Kit> read = KitReader.read(KIT, bytes, registry, families);

    Path findings = directory.resolve("findings.txt");
    if (Files.exists(findings)) {
      assertFalse(Files.exists(directory.resolve("kit.json")), "a case holds one expectation");
      var refused = assertInstanceOf(Outcome.Refused.class, read, "the kit is refused");
      assertEquals(
          Files.readAllLines(findings, StandardCharsets.UTF_8),
          ((List<?>) refused.findings()).stream().map(f -> line((Finding) f)).toList());
    } else {
      assertEquals(
          text(json(directory.resolve("kit.json"))),
          text(projection(done(read))),
          "the kit the file reads as");
    }

    assertEquals(read, underOtherLocale(() -> KitReader.read(KIT, bytes, registry, families)));
    assertCanonicalForm(directory, bytes);
  }

  private static void assertCanonicalForm(Path directory, byte[] bytes) throws IOException {
    Outcome<CanonicalText> formatted = Formatter.format(KIT, bytes);
    if (directory.getFileName().toString().equals(UNMATCHED)) {
      assertInstanceOf(Outcome.Refused.class, formatted, "a kit that matches no grammar");
      return;
    }

    Path canonical = directory.resolve("canonical.aekit");
    Path expected = Files.exists(canonical) ? canonical : directory.resolve(KIT);
    var done = assertInstanceOf(Outcome.Done.class, formatted, "the kit has a canonical form");
    assertEquals(
        Files.readString(expected, StandardCharsets.UTF_8),
        ((CanonicalText) done.value()).text(),
        "the canonical form");
  }

  /// A kit's answer must not depend on how the machine writes letters and digits.
  private Outcome<Kit> underOtherLocale(java.util.function.Supplier<Outcome<Kit>> reading) {
    Locale before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR-u-nu-arab"));
      return reading.get();
    } finally {
      Locale.setDefault(before);
    }
  }

  private static Kit done(Outcome<Kit> read) {
    return switch (read) {
      case Outcome.Done<Kit> done -> done.value();
      case Outcome.Refused<Kit> refused ->
          throw new AssertionError("the kit has findings: " + refused.findings());
    };
  }

  private static String line(Finding finding) {
    var place = (Place.Position) finding.place();
    String line =
        finding.code().text()
            + " "
            + finding.cause().text()
            + " "
            + place.path()
            + " "
            + place.line()
            + ":"
            + place.column();
    return finding instanceof Finding.Named named ? line + " " + named.name() : line;
  }

  private static @Nullable Registry registry(Path file) throws IOException {
    if (!Files.exists(file)) return null;

    return switch (Registry.read(CanonicalJson.write(json(file)))) {
      case Parsed.Accepted<Registry> accepted -> accepted.value();
      case Parsed.Invalid<Registry> invalid ->
          throw new AssertionError(file + ": " + invalid.refusal());
    };
  }

  private static JsonValue json(Path file) throws IOException {
    var read = CanonicalJson.readValue(Files.readAllBytes(file));
    return assertInstanceOf(ReadResult.Accepted.class, read).value();
  }

  private static String text(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  /// The kit as `contracts/schemas/kit.schema.json` shows it.
  private static JsonValue projection(Kit kit) {
    var fields =
        new TreeMap<>(
            object(
                    "name", new JsonString(kit.name()),
                    "version", new JsonInteger(kit.version()),
                    "roles",
                        array(
                            kit.roles(),
                            role ->
                                object(
                                    "name",
                                    new JsonString(role.name()),
                                    "block",
                                    block(role.block()))),
                    "legend",
                        array(
                            kit.legend(),
                            letter ->
                                object(
                                    "letter", new JsonString(letter.letter()),
                                    "paint", new JsonString(letter.paint()))),
                    "braces", array(kit.braces(), KitConformanceTest::brace),
                    "sections", array(kit.sections(), KitConformanceTest::section),
                    "parts", array(kit.parts(), KitConformanceTest::part))
                .members());
    if (!kit.surfaces().isEmpty()) {
      fields.put(
          "surfaces",
          array(
              kit.surfaces(),
              surface ->
                  object(
                      "name",
                      new JsonString(surface.name()),
                      "variants",
                      array(
                          surface.variants(),
                          variant ->
                              object(
                                  "block",
                                  block(variant.block()),
                                  "height",
                                  new JsonString(
                                      variant.height().numerator()
                                          + "/"
                                          + variant.height().denominator()))))));
    }
    return new JsonObject(fields);
  }

  private static JsonValue brace(Kit.Brace brace) {
    return object(
        "name", new JsonString(brace.name()),
        "flat", block(brace.flat()),
        "gentle", block(brace.gentle()),
        "diagonal", block(brace.diagonal()),
        "steep", block(brace.steep()));
  }

  private static JsonValue section(Kit.Section section) {
    return object(
        "name", new JsonString(section.name()),
        "bay", new JsonInteger(section.bay()),
        "at", integers(section.column(), section.row()),
        "width", new JsonInteger(section.width()),
        "height", new JsonInteger(section.height()),
        "cells",
            array(
                section.cells(),
                row ->
                    array(
                        row,
                        square ->
                            square.paint().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL))));
  }

  private static JsonValue part(Kit.Part part) {
    var members = new TreeMap<String, JsonValue>();
    members.put("name", new JsonString(part.name()));
    members.put(
        "cells",
        array(
            part.cells(),
            cell ->
                object(
                    "at",
                    integers(cell.forward(), cell.up(), cell.right()),
                    "role",
                    new JsonString(cell.role()))));
    part.fallback().ifPresent(name -> members.put("else", new JsonString(name)));
    return new JsonObject(members);
  }

  private static JsonValue block(BlockState block) {
    var properties = new TreeMap<String, JsonValue>();
    block.properties().forEach((name, value) -> properties.put(name, new JsonString(value)));
    return object("id", new JsonString(block.block()), "properties", new JsonObject(properties));
  }

  private static JsonValue integers(long... values) {
    return new JsonArray(
        java.util.Arrays.stream(values).<JsonValue>mapToObj(JsonInteger::new).toList());
  }

  private static <T> JsonValue array(List<T> items, Function<T, JsonValue> json) {
    return new JsonArray(items.stream().map(json).toList());
  }

  private static JsonObject object(Object... pairs) {
    Map<String, JsonValue> members = new TreeMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      members.put((String) pairs[i], (JsonValue) pairs[i + 1]);
    }
    return new JsonObject(members);
  }
}
