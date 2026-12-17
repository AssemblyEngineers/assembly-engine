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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/block-entity-fields` through the engine. A
/// case states the block packs of a site, the blocks of its registry, the parts each lowerer
/// returned and the world before the plan and after the apply, and this maps it to the engine's
/// inputs: the block packs are read as a load reads them, each element of the parts is an extension
/// element whose lowerer returns the forms of its lines with a payload text for a part that has
/// one, and the world is a stored snapshot over a stone floor. The plan is the engine's
/// `CellPlanner`, and the steps after the apply use the engine's comparisons: the stale comparison
/// and masks of step 7 of the apply, the equality of a sample, of `ae check` and of a rollback, and
/// a second plan against the world after the apply. The result is written as the case's
/// `expected.txt` is and compared with it as text. The cases are found by listing the directory, so
/// a new case runs without a change here and an empty directory fails.
class BlockEntityFieldsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "block-entity-fields");
  private static final String COMPONENT = "fixture.fields";
  private static final String AIR = "minecraft:air";
  private static final Role BODY =
      new Role(new RoleName("fixture:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role ENVELOPE =
      new Role(new RoleName("fixture:envelope"), SpatialClass.ENVELOPE, Scope.UNSCOPED);
  private static final Box BOUNDS = new Box(new Position(-64, -64, -64), new Position(63, 319, 63));
  private static final long FLOOR = -1;
  private static final long MIN_Y = -16;
  private static final int LAYERS = 32;
  private static final Content AIR_CONTENT = new Content.Plain(AIR, Map.of());

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).filter(c -> !isSite(c)).sorted().toList();
    }
    assertFalse(cases.isEmpty(), "the block entity fields fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static boolean isSite(Path directory) {
    return directory.getFileName().toString().equals("site");
  }

  // ---- the case

  /// One part line of a case's `parts.txt`.
  private record PartLine(
      String element,
      String form,
      List<String> fields,
      String role,
      String block,
      Map<String, String> properties,
      Optional<String> text) {}

  private static void run(Path directory) throws IOException {
    var out = new StringBuilder();
    Path site = FIXTURES.resolve("site");

    Outcome<List<Family>> planRead = read(packs(directory, "packs", site));
    if (planRead instanceof Outcome.Refused<List<Family>> refused) {
      section(out, "reads", readLines(refused.findings()));
      check(directory, out);
      return;
    }

    List<Family> planFamilies = ((Outcome.Done<List<Family>>) planRead).value();
    if (!Files.exists(directory.resolve("parts.txt"))) {
      section(out, "fingerprints", fingerprints(planFamilies));
      check(directory, out);
      return;
    }

    Map<String, Registry.Family> blocks = registry(directory, site);
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    Map<Position, Content> world = contents(directory.resolve("world.txt"));
    List<PartLine> parts = partLines(directory.resolve("parts.txt"));

    Plan plan = plan(parts, planFamilies, registry, world);
    section(out, "findings", plan.findings());
    section(out, "cells", plan.rows());

    if (!hasApplySteps(directory)) {
      check(directory, out);
      return;
    }

    List<Family> applyFamilies = planFamilies;
    if (Files.isDirectory(directory.resolve("apply-packs"))) {
      applyFamilies =
          ((Outcome.Done<List<Family>>) read(packs(directory, "apply-packs", site))).value();
    }

    apply(directory, out, plan, parts, planFamilies, applyFamilies, registry, world);
    check(directory, out);
  }

  private static boolean hasApplySteps(Path directory) {
    return Files.isDirectory(directory.resolve("apply-packs"))
        || Files.exists(directory.resolve("readback.txt"))
        || Files.exists(directory.resolve("after.txt"))
        || masksStated(directory);
  }

  private static boolean masksStated(Path directory) {
    try {
      return Files.readString(directory.resolve("expected.txt"), StandardCharsets.UTF_8)
          .lines()
          .anyMatch(line -> line.equals("masks:"));
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static void check(Path directory, StringBuilder out) throws IOException {
    assertEquals(
        Files.readString(directory.resolve("expected.txt"), StandardCharsets.UTF_8),
        out.toString(),
        directory.getFileName().toString());
  }

  private static void section(StringBuilder out, String name, List<String> rows) {
    if (rows.isEmpty()) {
      return;
    }
    out.append(name).append(":\n");
    rows.forEach(row -> out.append(row).append('\n'));
  }

  // ---- the block packs

  private static Path packs(Path directory, String name, Path site) {
    Path own = directory.resolve(name);
    return Files.isDirectory(own) ? own : site.resolve("packs");
  }

  // The families of the packs of a directory, or the findings of the read: one pack to a file,
  // named
  // by the component id it declares, whose jar is the id with `.jar`.
  private static Outcome<List<Family>> read(Path packs) throws IOException {
    var held = new TreeMap<String, Jar.Held>(CodePointOrder.INSTANCE);
    try (Stream<Path> files = Files.list(packs)) {
      for (Path file : files.sorted().toList()) {
        String name = file.getFileName().toString();
        String id = name.substring(0, name.length() - ".json".length());
        var descriptor =
            new Jar.Descriptor(List.of(), List.of(), "x.Entry", Optional.empty(), Optional.empty());
        held.put(
            id,
            new Jar.Held(
                id + ".jar",
                descriptor,
                new TreeMap<>(),
                new TreeSet<>(),
                Optional.of(Files.readAllBytes(file)),
                new TreeSet<>()));
      }
    }

    return BlockPacks.check(held);
  }

  // The findings of a read, as the case's rows write them, in code point order.
  private static List<String> readLines(List<Finding> findings) {
    var lines = new ArrayList<String>();
    for (Finding finding : findings) {
      var file = assertInstanceOf(Place.WholeFile.class, finding.place());
      var named = assertInstanceOf(Finding.Named.class, finding);
      lines.add(
          finding.code().text()
              + " "
              + finding.cause().text()
              + " "
              + file.path()
              + " "
              + named.name());
    }
    lines.sort(CodePointOrder.INSTANCE);
    return lines;
  }

  private static List<String> fingerprints(List<Family> families) {
    var rows = new ArrayList<String>();
    for (Family family : families) {
      rows.add(family.origin().component() + " " + family.block() + " " + family.fingerprint());
    }
    rows.sort(CodePointOrder.INSTANCE);
    return rows;
  }

  // ---- the registry and the world

  // The registry of the case's blocks and the two the world holds anyway. A property takes the
  // values the case uses for it, and one more when it uses a single value, since a registry dump
  // lists at least two. A `facing` has the four horizontal directions, which a stamp turns.
  private static Map<String, Registry.Family> registry(Path directory, Path site)
      throws IOException {
    Path file =
        Files.exists(directory.resolve("registry.txt"))
            ? directory.resolve("registry.txt")
            : site.resolve("registry.txt");
    var entity = new TreeSet<String>(CodePointOrder.INSTANCE);
    var defaults = new TreeMap<String, Map<String, String>>(CodePointOrder.INSTANCE);
    var values = new TreeMap<String, Map<String, Set<String>>>(CodePointOrder.INSTANCE);
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      String[] fields = line.split("\\|", -1);
      if (fields[1].equals("be")) {
        entity.add(fields[0]);
      }
      defaults.put(fields[0], properties(fields[2]));
    }
    defaults.putIfAbsent(AIR, Map.of());
    defaults.putIfAbsent("minecraft:stone", Map.of());

    defaults.forEach((block, state) -> {
      var seen = values.computeIfAbsent(block, _ -> new TreeMap<>());
      state.forEach((name, value) -> seen.computeIfAbsent(name, _ -> new TreeSet<>()).add(value));
    });
    for (String name : List.of("parts.txt", "world.txt", "after.txt", "readback.txt")) {
      if (Files.exists(directory.resolve(name))) {
        usedValues(directory.resolve(name), name.equals("parts.txt"), values);
      }
    }

    var blocks = new TreeMap<String, Registry.Family>(CodePointOrder.INSTANCE);
    values.forEach((block, properties) -> {
      var listed = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
      properties.forEach((name, seen) -> {
        var all = new TreeSet<>(seen);
        if (name.equals("facing")) {
          all.addAll(List.of("north", "east", "south", "west"));
        } else if (all.size() < 2) {
          all.add("unused");
        }
        listed.put(name, List.copyOf(all));
      });
      blocks.put(
          block,
          RegistryFixtures.family(
              new Registry.States(listed, new TreeMap<>(defaults.get(block))),
              entity.contains(block) ? RegistryFixtures.blockEntity() : RegistryFixtures.plain()));
    });

    return blocks;
  }

  // Adds the property values a file of the case holds to those the registry lists.
  private static void usedValues(
      Path file, boolean parts, Map<String, Map<String, Set<String>>> values) throws IOException {
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      String[] fields = line.split("\\|", -1);
      String block;
      String properties;
      if (parts) {
        PartLine part = partLine(line);
        block = part.block();
        properties =
            part.properties().entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .reduce((a, b) -> a + ";" + b)
                .orElse("-");
      } else if (file.getFileName().toString().equals("readback.txt")) {
        block = fields[0];
        properties = fields[1];
      } else {
        block = fields[1];
        properties = fields[2];
      }

      Map<String, Set<String>> seen = values.get(block);
      if (seen != null) {
        properties(properties)
            .forEach((name, value) -> seen.computeIfAbsent(name, _ -> new TreeSet<>()).add(value));
      }
    }
  }

  private static Map<String, String> properties(String text) {
    var properties = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    if (!text.equals("-")) {
      for (String pair : text.split(";", -1)) {
        String[] parts = pair.split("=", -1);
        properties.put(parts[0], parts[1]);
      }
    }
    return properties;
  }

  private static Content content(String block, String properties, String payload) {
    return payload.equals("-")
        ? new Content.Plain(block, properties(properties))
        : new Content.WithPayload(block, properties(properties), payload);
  }

  private static Position position(String text) {
    String[] axes = text.split(",", -1);
    return new Position(Long.parseLong(axes[0]), Long.parseLong(axes[1]), Long.parseLong(axes[2]));
  }

  private static String text(Position at) {
    return at.x() + "," + at.y() + "," + at.z();
  }

  // The contents a world file holds, by cell.
  private static Map<Position, Content> contents(Path file) throws IOException {
    var contents = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    if (!Files.exists(file)) {
      return contents;
    }
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      String[] fields = line.split("\\|", -1);
      contents.put(position(fields[0]), content(fields[1], fields[2], fields[3]));
    }
    return contents;
  }

  // The stored snapshot of a world: air over a stone floor under the cells, in every chunk the
  // cells and the elements reach.
  private static StoredSnapshot snapshot(Map<Position, Content> world, Set<Position> reached) {
    var cells = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    cells.putAll(world);
    var chunks =
        new TreeSet<ChunkPos>(
            java.util.Comparator.comparingInt(ChunkPos::cz).thenComparingInt(ChunkPos::cx));
    for (Position at : cells.keySet()) {
      chunks.add(
          new ChunkPos(
              Math.toIntExact(Math.floorDiv(at.x(), 16)),
              Math.toIntExact(Math.floorDiv(at.z(), 16))));
    }
    for (Position at : reached) {
      chunks.add(
          new ChunkPos(
              Math.toIntExact(Math.floorDiv(at.x(), 16)),
              Math.toIntExact(Math.floorDiv(at.z(), 16))));
    }

    int minX = chunks.stream().mapToInt(ChunkPos::cx).min().orElse(0);
    int maxX = chunks.stream().mapToInt(ChunkPos::cx).max().orElse(0);
    int minZ = chunks.stream().mapToInt(ChunkPos::cz).min().orElse(0);
    int maxZ = chunks.stream().mapToInt(ChunkPos::cz).max().orElse(0);

    var all = new ArrayList<SnapshotChunk>();
    for (int cz = minZ; cz <= maxZ; cz++) {
      for (int cx = minX; cx <= maxX; cx++) {
        all.add(chunk(cx, cz, cells));
      }
    }

    return new StoredSnapshot(
        "minecraft:overworld",
        0,
        MIN_Y,
        LAYERS,
        new Snapshot.Area(minX, minZ, maxX - minX + 1, maxZ - minZ + 1),
        all);
  }

  private static SnapshotChunk chunk(int cx, int cz, Map<Position, Content> cells) {
    var contents = new ArrayList<Content>();
    for (int i = 0; i < 256 * LAYERS; i++) {
      contents.add(
          i < 256 * (FLOOR - MIN_Y + 1) && i >= 256 * (FLOOR - MIN_Y)
              ? new Content.Plain("minecraft:stone", Map.of())
              : AIR_CONTENT);
    }

    cells.forEach((at, content) -> {
      if (Math.floorDiv(at.x(), 16) == cx && Math.floorDiv(at.z(), 16) == cz) {
        long layer = at.y() - MIN_Y;
        contents.set(
            Math.toIntExact(
                (layer * 16 + Math.floorMod(at.z(), 16)) * 16 + Math.floorMod(at.x(), 16)),
            content);
      }
    });

    var palette = new ArrayList<Content>();
    var runs = new ArrayList<SnapshotChunk.Run>();
    for (Content content : contents) {
      int index = palette.indexOf(content);
      if (index < 0) {
        index = palette.size();
        palette.add(content);
      }

      if (!runs.isEmpty() && runs.getLast().paletteIndex() == index) {
        runs.set(runs.size() - 1, new SnapshotChunk.Run(index, runs.getLast().count() + 1));
      } else {
        runs.add(new SnapshotChunk.Run(index, 1));
      }
    }

    return new SnapshotChunk.Ok(new ChunkPos(cx, cz), palette, runs);
  }

  // ---- the parts

  private static List<PartLine> partLines(Path file) throws IOException {
    var lines = new ArrayList<PartLine>();
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      lines.add(partLine(line));
    }
    return lines;
  }

  // A line is `element|form|...`, and the text is the last field, which may hold vertical bars.
  private static PartLine partLine(String line) {
    String[] head = line.split("\\|", 3);
    String form = head[1];
    int leading =
        switch (form) {
          case "cell" -> 1;
          case "solid" -> 2;
          case "stamp" -> 3;
          default -> throw new AssertionError("a form " + form);
        };
    // The fields after the form: the position fields, then class, block, properties and text.
    String[] rest = head[2].split("\\|", leading + 4);
    List<String> fields = List.of(rest).subList(0, leading);
    return new PartLine(
        head[0],
        form,
        fields,
        rest[leading],
        rest[leading + 1],
        properties(rest[leading + 2]),
        rest[leading + 3].equals("-") ? Optional.empty() : Optional.of(rest[leading + 3]));
  }

  private static Part part(PartLine line) {
    Role role = line.role().equals("body") ? BODY : ENVELOPE;
    var state = new BlockState(line.block(), line.properties());
    return line.text().isPresent()
        ? Part.withPayload(role, "t", state, line.text().get())
        : Part.of(role, "t", state);
  }

  private static Form form(PartLine line) {
    Part part = part(line);
    return switch (line.form()) {
      case "cell" -> new Form.Cells(Map.of(position(line.fields().get(0)), part));
      case "solid" ->
          new Form.Solid(
              new Box(position(line.fields().get(0)), position(line.fields().get(1))), part);
      case "stamp" ->
          new Form.Stamp(
              new Anchor.At(position(line.fields().get(0))),
              Integer.parseInt(line.fields().get(1)),
              Map.of(position(line.fields().get(2)), part));
      default -> throw new AssertionError("a form " + line.form());
    };
  }

  // ---- the plan

  /// What the engine planned for the case, as the case's rows state it.
  ///
  /// @param findings the findings of the plan, one `code cause element` each
  /// @param rows the cells of the plan
  /// @param planned the engine's plan
  /// @param lowered what the elements lowered to
  private record Plan(
      List<String> findings,
      List<String> rows,
      CellPlanner.Planned planned,
      List<Lowered> lowered,
      Set<Position> cells) {}

  private static FamilyDeclarations declarations(List<Family> families) {
    var payloads = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    var designSets = new TreeMap<String, List<List<String>>>(CodePointOrder.INSTANCE);
    for (Family family : families) {
      family.defaultPayload().ifPresent(payload -> payloads.put(family.block(), payload));
      if (!family.designSet().isEmpty()) {
        designSets.put(family.block(), family.designSet());
      }
    }

    return new FamilyDeclarations(
        payloads,
        Map.of(),
        Map.of(),
        Map.of(),
        Set.of(),
        Map.of(),
        Fidelity.masks(families),
        designSets);
  }

  private static Plan plan(
      List<PartLine> lines,
      List<Family> families,
      Registry registry,
      Map<Position, Content> world) {
    var forms = new TreeMap<String, List<Form>>(CodePointOrder.INSTANCE);
    var reached = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (PartLine line : lines) {
      forms.computeIfAbsent(line.element(), _ -> new ArrayList<>()).add(form(line));
      reached.add(position(line.fields().get(0)));
    }

    var extensions = new ArrayList<Site.Extension>();
    forms
        .keySet()
        .forEach(name ->
            extensions.add(
                new Site.Extension(
                    name,
                    new Place.Position(name + ".ae", 1, 7),
                    COMPONENT,
                    "mark",
                    Map.of(),
                    Map.of())));
    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    roles.put(BODY.name().text(), BODY);
    roles.put(ENVELOPE.name().text(), ENVELOPE);
    var kind =
        new Registration(
            "mark",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(element -> forms.get(element.name().text())),
            roles);

    StoredSnapshot snapshot = snapshot(world, reached);
    var site = new Site("minecraft:overworld", BOUNDS, List.of(), extensions, List.of(), List.of());
    FamilyDeclarations declared = declarations(families);
    List<Lowered> lowered =
        Lowering.lower(
            List.of(kind),
            new Lowering.Inputs(
                site,
                snapshot,
                registry,
                ElementData.raw(Map.of()),
                declared.payloads(),
                Map.of(),
                GroupSettings.NONE,
                declared.designSets()));
    CellPlanner.Planned planned =
        CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(snapshot, registry),
            declared,
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));

    return rows(planned, lowered, declared, registry);
  }

  private static Plan rows(
      CellPlanner.Planned planned,
      List<Lowered> lowered,
      FamilyDeclarations declared,
      Registry registry) {
    var findings = new ArrayList<String>();
    var held = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Finding finding : planned.findings()) {
      var named = assertInstanceOf(Finding.Named.class, finding);
      if (!finding.code().warning()) {
        findings.add(finding.code().text() + " " + finding.cause().text() + " " + named.name());
        held.add(named.name());
      }
    }
    findings.sort(CodePointOrder.INSTANCE);

    var rows = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    var cells = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (var conflict : planned.conflicts()) {
      rows.put(conflict.at(), text(conflict.at()) + "|-|conflict|-");
      cells.add(conflict.at());
    }
    for (WriteCell cell : planned.cells()) {
      String owner = cell.owner().orElseThrow().element();
      rows.put(
          cell.at(),
          text(cell.at()) + "|" + owner + "|write|" + cell.to().optionalPayload().orElse("-"));
      cells.add(cell.at());
    }

    Composition composition =
        Composition.of(
            registry,
            declared.payloads(),
            Map.of(),
            List.of(),
            Lowered.composed(lowered),
            new PartPayloads(registry, declared.payloads(), declared.designSets()));
    for (Lowered.Composed element : Lowered.composed(lowered)) {
      String name = element.element().name();
      if (held.contains(name)) {
        continue;
      }

      element
          .cells()
          .forEach((at, cell) -> {
            if (rows.containsKey(at)) {
              return;
            }

            Composition.Setter source =
                composition.shared().get(at) instanceof Composition.Outcome.Won won
                    ? won.source()
                    : composition.setter(name, cell);
            if (source.name().equals(name)) {
              rows.put(
                  at,
                  text(at)
                      + "|"
                      + name
                      + "|in_place|"
                      + source.content().optionalPayload().orElse("-"));
              cells.add(at);
            }
          });
    }

    return new Plan(findings, List.copyOf(rows.values()), planned, lowered, cells);
  }

  // ---- the steps after the plan

  private static void apply(
      Path directory,
      StringBuilder out,
      Plan plan,
      List<PartLine> parts,
      List<Family> planFamilies,
      List<Family> applyFamilies,
      Registry registry,
      Map<Position, Content> world)
      throws IOException {
    Map<String, Mask> masks = Fidelity.masks(applyFamilies);
    var maskRows = new ArrayList<String>();
    masks.forEach((block, mask) -> maskRows.add(block + "|" + canonical(mask)));
    section(out, "masks", maskRows);

    var byBlock = new TreeMap<String, Family>(CodePointOrder.INSTANCE);
    applyFamilies.forEach(family -> byBlock.put(family.block(), family));
    List<WriteCell> written = plan.planned().cells();

    var fidelity = new ArrayList<String>();
    var blocks = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (WriteCell cell : written) {
      if (cell.to().optionalPayload().isPresent()) {
        blocks.add(cell.to().block());
      }
    }

    boolean stale = false;
    for (String block : blocks) {
      boolean differs =
          Fidelity.stale(written.stream().map(WriteCell::to).toList(), byBlock.get(block));
      stale |= differs;
      fidelity.add(block + "|" + (differs ? "stale_family" : "ok"));
    }
    section(out, "fidelity", fidelity);
    if (stale) {
      return;
    }

    var equality = new Equality(masks);
    Map<String, Content> readbacks = readbacks(directory.resolve("readback.txt"));
    var sample = new ArrayList<String>();
    for (String block : blocks) {
      Content readback = readbacks.get(block);
      if (readback != null) {
        Content wanted =
            new Content.WithPayload(
                block,
                registry.blocks().get(block).states().defaults(),
                byBlock.get(block).defaultPayload().orElseThrow());
        sample.add(
            block
                + "|"
                + (ContentEquality.equal(equality, readback, wanted) ? "passes" : "differs"));
      }
    }
    section(out, "sample", sample);

    if (!Files.exists(directory.resolve("after.txt"))) {
      return;
    }

    Map<Position, Content> after = contents(directory.resolve("after.txt"));
    afterwards(out, plan, parts, planFamilies, registry, world, after, equality);
  }

  private static Map<String, Content> readbacks(Path file) throws IOException {
    var readbacks = new TreeMap<String, Content>(CodePointOrder.INSTANCE);
    if (Files.exists(file)) {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        String[] fields = line.split("\\|", -1);
        readbacks.put(fields[0], content(fields[0], fields[1], fields[2]));
      }
    }
    return readbacks;
  }

  // Check, the plan of the applied site again, and the rollback, from the world after the apply.
  private static void afterwards(
      StringBuilder out,
      Plan plan,
      List<PartLine> parts,
      List<Family> families,
      Registry registry,
      Map<Position, Content> world,
      Map<Position, Content> after,
      Equality equality) {
    var check = new ArrayList<String>();
    var rollback = new ArrayList<String>();
    var written = new TreeMap<Position, WriteCell>(Coordinates.BOTTOM_UP);
    plan.planned().cells().forEach(cell -> written.put(cell.at(), cell));

    // The plan again, against the world as the apply left it.
    Map<Position, Content> applied = new TreeMap<>(Coordinates.BOTTOM_UP);
    applied.putAll(world);
    after.forEach(applied::put);
    Plan again = plan(parts, families, registry, applied);
    var rewritten = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    again.planned().cells().forEach(cell -> rewritten.add(cell.at()));
    var replan = new ArrayList<String>();
    for (Position at : plan.cells()) {
      if (!plan.planned().conflicts().stream().anyMatch(c -> c.at().equals(at))) {
        replan.add(text(at) + "|" + (rewritten.contains(at) ? "write" : "in_place"));
      }
    }

    for (var entry : written.entrySet()) {
      Position at = entry.getKey();
      Content now = after.getOrDefault(at, AIR_CONTENT);
      boolean landed = ContentEquality.equal(equality, now, entry.getValue().to());
      check.add(text(at) + "|" + (landed ? "landed" : "differs"));

      if (landed) {
        Content from = world.getOrDefault(at, AIR_CONTENT);
        Content restored = equality.carriedForward(now, from);
        rollback.add(text(at) + "|restored|" + restored.optionalPayload().orElse("-"));
      } else {
        rollback.add(text(at) + "|left");
      }
    }

    section(out, "check", check);
    section(out, "replan", replan);
    section(out, "rollback", rollback);
  }

  // A mask as canonical JSON.
  private static String canonical(Mask mask) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put(
        "fields",
        new JsonArray(mask.fields().stream().map(path -> (JsonValue) strings(path)).toList()));
    members.put("properties", strings(mask.properties()));
    members.put("transition", strings(mask.transition()));
    return new String(CanonicalJson.write(new JsonObject(members)), StandardCharsets.UTF_8);
  }

  private static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().map(value -> (JsonValue) new JsonString(value)).toList());
  }
}
