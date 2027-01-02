package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.Member.LocalNames;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Build the fixture kinds and compile designs in a synthetic assembly and library.
final class TemplateFixtures {
  private static final Path ROOT = Path.of(System.getProperty("assembly.fixtureRoot"), "templates");
  private static final String LIBRARY = ".ae/libraries/" + "a".repeat(64);
  private static final String COMPONENT = "fixture.glint";
  private final Kinds kinds;
  private final WorldView world =
      new WorldView(
          Path.of("."),
          "hall",
          List.of(COMPONENT),
          "main",
          "minecraft:overworld",
          new Box(new Position(-16, -16, -16), new Position(16, 16, 16)),
          new WorldFormat(Optional.empty(), Map.of())) {};
  private final List<Parsed> headers =
      List.of(parse("world.ae", read("world")), parse("main/assembly.ae", read("assembly")));

  TemplateFixtures() throws IOException {
    var declared = new LinkedHashMap<String, Map<String, Kinds.Declared>>();
    Map<String, Kinds.Declared> members = Map.of();
    for (String line : read("kinds").lines().toList()) {
      String[] words = line.split(" ");
      switch (words[0]) {
        case "kind" -> {
          members = new LinkedHashMap<>();
          declared.put(words[1], members);
        }
        case "member" -> {
          var rows = fieldList(words[1]);
          members.put(
              words[1],
              new Kinds.Declared(
                  Kinds.Type.valueOf(words[2]),
                  words[3].equals("optional"),
                  List.of(words).subList(4, words.length),
                  rows,
                  false));
        }
        case "field" -> {}
        default -> {}
      }
    }
    declared
        .get("template")
        .put("file", new Kinds.Declared(Kinds.Type.DATA_FILE, true, List.of(), List.of(), false));
    var pulse = new Name("pulse");
    var nested =
        List.of(
            new NestedBlock(
                new Name("chime"),
                new Name("beats"),
                pulse,
                new Name("key"),
                true,
                Map.of(pulse, new Name("parent"))),
            new NestedBlock(
                new Name("chime"),
                new Name("taps"),
                new Name("tap"),
                new Name("key"),
                true,
                Map.of()));
    kinds =
        new Kinds(
            Map.of(COMPONENT, declared),
            Map.of(),
            Map.of(LIBRARY, List.of(COMPONENT)),
            Map.of(),
            Map.of(),
            Map.of(COMPONENT, nested));
  }

  private static List<Kinds.Field> fieldList(String member) throws IOException {
    return read("kinds")
        .lines()
        .filter(line -> line.startsWith("field " + member + " "))
        .map(line -> field(line.split(" ")))
        .toList();
  }

  private static Kinds.Field field(String[] words) {
    Optional<LocalNames> names =
        words.length == 5
            ? Optional.empty()
            : Optional.of(
                new LocalNames(
                    new Name(words[6]),
                    switch (words[5]) {
                      case "defines" -> LocalNames.Use.DEFINES;
                      case "refers" -> LocalNames.Use.REFERS;
                      case "open" -> LocalNames.Use.OPEN;
                      default -> throw new IllegalArgumentException(words[5]);
                    }));
    return new Kinds.Field(
        words[2], Kinds.Type.valueOf(words[3]), words[4].equals("optional"), List.of(), names);
  }

  static String read(String name) throws IOException {
    return Files.readString(ROOT.resolve(name + ".txt"), UTF_8);
  }

  private static Parsed parse(String path, String text) {
    var result = SourceReader.readDesign(path, text.getBytes(UTF_8));
    return (Parsed) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
  }

  Outcome<BoundSite> bind(String design) {
    return bind(design, "", "");
  }

  SiteCheck.Inspection inspect(String design, String definitions, String library) {
    var files = new LinkedHashMap<String, byte[]>();
    for (var file : files(design, definitions, library)) {
      var source = file.source();
      files.put(source.path(), source.spelling(0, source.length()).getBytes(UTF_8));
    }
    return SiteCheck.inspect(world, files, kinds, path -> false, List.of());
  }

  Outcome<BoundSite> bind(String design, String definitions, String library) {
    return Binder.bindWorld(
        world,
        files(design, definitions, library),
        kinds,
        path -> path.equals(LIBRARY + "/data/ink.json"),
        List.of());
  }

  List<Parsed> files(String design, String definitions, String library) {
    var files = new ArrayList<>(headers);
    files.add(parse("main/design.ae", design));
    if (!definitions.isEmpty()) files.add(parse("main/wash.ae", definitions));
    if (!library.isEmpty()) files.add(parse(LIBRARY + "/design.ae", library));
    return files;
  }

  Outcome<BoundSite> measure(String design, int limit) {
    return Binder.bindWorld(world, files(design, "", ""), kinds, path -> false, List.of(), limit);
  }

  Outcome<Integer> preflight(String design, int limit) {
    var binder = new Binder(kinds, path -> false, List.of());
    var graph = new TemplateGraph(List.of(parse("main/design.ae", design)), binder);
    var findings = binder.sources().findings;
    int units = new TemplateBudget(graph, limit).check();
    return findings.isEmpty() ? new Outcome.Done<>(units) : new Outcome.Refused<>(findings);
  }
}
