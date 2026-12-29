package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.element.ReadLog;
import org.assemblyengine.engine.plan.element.SettingRefusals;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.registry.JobsDeclarationFixtures;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks solved data fixtures against the production framing and planner binding.
class JobsConformanceTest {
  private static final int CASE_START_LINE = 1;
  private static final int CASE_START_COLUMN = 1;
  private static final int ENGINE_FIXTURE_COUNT = 32;
  private static final int CLI_FIXTURE_COUNT = 31;
  private static final int SERVE_FIXTURE_COUNT = 2;
  private static final int TOTAL_FIXTURE_COUNT = 65;
  private static final int KEEP_TRAILING_EMPTY_FIELDS = -1;
  private static final int DIGEST_PREFIX_START = 0;
  private static final int DIGEST_PREFIX_LENGTH = 4;
  private static final int COMPONENT_INDEX = 0;
  private static final int NAME_INDEX = 1;
  private static final int USED_INDEX = 2;
  private static final int DECLARATIONS_INDEX = 3;
  private static final int RECORD_FIELDS_INDEX = 4;
  private static final int VALUES_INDEX = 5;
  private static final int VALUE_PAYLOAD_INDEX = 1;
  private static final int BOX_MINIMUM_INDEX = 0;
  private static final int BOX_MAXIMUM_INDEX = 1;
  private static final int X_COORDINATE_INDEX = 0;
  private static final int Y_COORDINATE_INDEX = 1;
  private static final int Z_COORDINATE_INDEX = 2;
  private static final int ORIGIN_COORDINATE = 0;
  private static final int UNIT_COORDINATE = 1;
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "jobs");
  private static final Place.Position AT =
      new Place.Position("route.ae", CASE_START_LINE, CASE_START_COLUMN);
  private static final HexFormat HEX = HexFormat.of();
  @TempDir Path temporary;

  @Test
  void conventionalBinding() throws IOException {
    String library = ".ae/libraries/locked";
    String component = "fixture.test";
    var solved = new Kinds.Declared(Kinds.Type.DATA_FILE, true, List.of(), List.of(), true);
    var raw = new Kinds.Declared(Kinds.Type.DATA_FILE, true, List.of(), List.of(), false);
    var kinds =
        new Kinds(
            Map.of(component, Map.of("route", Map.of("grade", solved, "mesh", solved, "raw", raw))),
            Map.of(),
            Map.of(library, List.of(component)));
    String site =
        """
        site hall { language = 1 dimension = "minecraft:overworld" uses = ["fixture.test"]
          bounds = { min = [0, 0, 0] max = [1, 1, 1] } }
        """;

    var actualFindings = new ArrayList<String>();
    for (String line : Files.readAllLines(FIXTURES.resolve("conventional-binding/case.txt"))) {
      String[] fields = line.split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
      String path = fields[0].equals("site") ? "route.ae" : library + "/route.ae";
      var row = new ConventionalBindingCase(path, fields[1], fields[2], fields[3], fields[4], line);
      Path root = Files.createDirectory(temporary.resolve(row.element()));
      row.installData(root);
      Files.writeString(root.resolve("site.ae"), site);
      var binding = new ConventionalBinding(root, library, kinds, site, row);
      binding.check().ifPresent(actualFindings::add);
    }
    assertEquals(
        Files.readAllLines(FIXTURES.resolve("conventional-binding/findings.txt")), actualFindings);
  }

  /// A conventional path can bind only when the available file has the named spelling and kind.
  private record ConventionalBindingCase(
      String path, String element, String written, String available, String expected, String line) {
    String design() {
      if (element.equals("-")) return "";
      return "route " + element + " { " + (written.equals("-") ? "" : written) + " }\n";
    }

    void installData(Path root) throws IOException {
      for (String entry : available.split(",", KEEP_TRAILING_EMPTY_FIELDS)) {
        if (entry.equals("-")) continue;
        boolean link = entry.startsWith("link:");
        Path file = root.resolve(link ? entry.substring("link:".length()) : entry);
        Files.createDirectories(file.getParent());
        if (link) Files.createSymbolicLink(file, root.resolve("site.ae"));
        else Files.write(file, new byte[0]);
      }
    }
  }

  /// Shares the design and data lookup across the initial inspection and a spelling repair.
  private record ConventionalBinding(
      Path root, String library, Kinds kinds, String site, ConventionalBindingCase row) {
    private Outcome<Site> inspect() throws IOException {
      var files =
          Map.of(
              "site.ae",
              site.getBytes(StandardCharsets.UTF_8),
              row.path(),
              row.design().getBytes(StandardCharsets.UTF_8));
      var libraries = List.of(library);
      return SiteCheck.inspect(
              files,
              kinds,
              name -> SiteDirectory.isDataFile(root, libraries, name),
              SolvedFiles.list(root, libraries))
          .outcome();
    }

    Optional<String> check() throws IOException {
      return switch (inspect()) {
        case Outcome.Done<Site>(var bound) -> {
          var members = new TreeMap<>(bound.extensions().getFirst().members());
          String actual =
              members.entrySet().stream()
                  .map(e ->
                      e.getKey() + "=" + ((Site.MemberValue.DataFileValue) e.getValue()).path())
                  .collect(Collectors.joining(","));
          assertEquals(row.expected(), actual.isEmpty() ? "-" : actual, row.line());
          yield Optional.empty();
        }
        case Outcome.Refused<Site>(var findings) -> {
          assertEquals(1, findings.size(), row.line());
          var finding = (Finding.Named) findings.getFirst();
          assertEquals("refused", row.expected(), row.line());
          checkFinding(finding);
          yield Optional.of(
              finding.code().text() + " " + finding.cause().text() + " " + finding.name());
        }
      };
    }

    private void checkFinding(Finding.Named finding) throws IOException {
      switch (finding.code().text()) {
        case "AE2342" -> {
          assertEquals(new Place.WholeFile("site.ae"), finding.place(), row.line());
          assertEquals(
              "Orphan solved file "
                  + finding.name()
                  + ". For a locked library, contact its author. For a local file, if the element"
                  + " may have been built, restore its original declaration and all its files."
                  + " Keep its private store. To remove it, use the kind's take-out if available"
                  + " (often remove = yes, but the component sets the member and value). Solve,"
                  + " plan, apply and verify removal before deleting the element and its records."
                  + " If there is no take-out, keep the files and ask the component author for"
                  + " help. Only if it was never built may you rename it back or delete the"
                  + " orphan file directly.",
              finding.message(),
              row.line());
          assertEquals(false, finding.code().warning(), row.line());
          assertEquals(false, finding.code().downgradable(), row.line());
        }
        case "AE2343" -> {
          assertEquals(new Place.WholeFile("site.ae"), finding.place(), row.line());
          assertEquals(
              "Reserved path spelling is invalid: " + finding.name() + ".",
              finding.message(),
              row.line());
          Path variant = root.resolve(finding.name().split(" must be spelled ", 2)[0]);
          try (var paths = Files.walk(variant)) {
            for (Path entry : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(entry);
          }
          assertTrue(inspect() instanceof Outcome.Done<Site>, row.line());
        }
        default ->
            assertEquals(
                new Place.Position(row.path(), 1, row.design().indexOf(row.written()) + 1),
                finding.place(),
                row.line());
      }
    }
  }

  private static final Set<String> ENGINE_CASES =
      Set.of(
          "framing",
          "conventional-binding",
          "equal-context",
          "changed-setting",
          "member-mismatch",
          "member-order",
          "legacy-raw",
          "ordinary-raw",
          "payload-bytes",
          "raw-magic-bytes",
          "unsupported-version",
          "truncated-frame",
          "canonical-context",
          "group-selection",
          "typed-context",
          "file-before-invalid",
          "invalid-unknown-read",
          "stale-cycle",
          "invalid-dependency",
          "changed-bounds",
          "changed-protections",
          "oversize-header",
          "wrong-shape",
          "noncanonical",
          "short-context",
          "solved-declaration",
          "solved-required",
          "solved-feature",
          "solved-field",
          "solved-setting",
          "optional-absent",
          "empty-payload");
  private static final Set<String> CLI_CASES =
      Set.of(
          "missing-capture",
          "blocked-before-missing",
          "params-before-missing",
          "readiness-before-missing",
          "missing-before-unknown",
          "missing-before-session",
          "snapshot-unknown",
          "snapshot-air",
          "no-selection",
          "pinned-generation",
          "tool-captured",
          "tool-failed-compile",
          "tool-legacy",
          "tool-params-first",
          "tool-blocked-first",
          "tool-readiness-first",
          "tool-missing-first",
          "scratch-no-element",
          "recovery-complete",
          "recovery-mismatch",
          "recovery-legacy",
          "recovery-malformed",
          "accepted-restart",
          "named-absent",
          "named-cells",
          "named-unrelated",
          "named-extension",
          "solution-raw",
          "solution-solved",
          "accept-order",
          "accept-collision");
  private static final Set<String> SERVE_CASES = Set.of("tool-running-first", "solved-editor");

  @Test
  void inventory() throws IOException {
    var covered = new LinkedHashSet<>(ENGINE_CASES);
    covered.addAll(CLI_CASES);
    covered.addAll(SERVE_CASES);
    assertEquals(ENGINE_FIXTURE_COUNT, ENGINE_CASES.size());
    assertEquals(CLI_FIXTURE_COUNT, CLI_CASES.size());
    assertEquals(SERVE_FIXTURE_COUNT, SERVE_CASES.size());
    assertEquals(TOTAL_FIXTURE_COUNT, covered.size());
    try (var paths = Files.list(FIXTURES)) {
      Set<String> actual =
          paths
              .filter(Files::isDirectory)
              .map(path -> path.getFileName().toString())
              .filter(name -> !name.equals("base"))
              .collect(Collectors.toSet());
      assertEquals(covered, actual);
    }
  }

  @Test
  void framing() throws IOException {
    byte[] context = text("framing/context.txt").getBytes(StandardCharsets.UTF_8);
    byte[] payload = hex("framing/payload.hex");
    byte[] actual = SolvedData.write(context, payload);
    assertArrayEquals(hex("framing/file.hex"), actual);
    assertEquals(text("framing/sha256.txt"), Fingerprint.of(actual).digits());
    var envelope = SolvedData.read(actual).orElseThrow();
    assertArrayEquals(context, CanonicalJson.write(envelope.constraints()));
    assertArrayEquals(payload, envelope.payload());
  }

  @Test
  void dataCases() throws IOException {
    for (String name :
        List.of(
            "equal-context",
            "changed-setting",
            "member-mismatch",
            "legacy-raw",
            "ordinary-raw",
            "unsupported-version",
            "truncated-frame",
            "changed-bounds",
            "changed-protections",
            "oversize-header",
            "wrong-shape",
            "noncanonical",
            "short-context",
            "optional-absent",
            "empty-payload")) {
      String[] parts = text(name + "/case.txt").split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
      assertEquals("data", parts[0], name);
      var mode = parts[1].equals("solved") ? DataMode.SOLVED : DataMode.RAW;
      var presence = parts[2].equals("absent") ? Presence.ABSENT : Presence.PRESENT;
      byte[] data = presence == Presence.ABSENT ? new byte[0] : hex("base/" + parts[2] + ".hex");
      Binding binding = binding(parts[3], mode, presence);

      Map<String, Cause> failures =
          SolvedPreflight.forPlan(
                  binding.site(),
                  Map.of("data/route", data),
                  binding.binding(),
                  CapturedPhysics.absentWorld(),
                  null)
              .failures();
      String planning = failures.isEmpty() ? "accept" : failures.get("target").text();
      assertEquals(parts[4], planning, name);
      assertEquals(
          parts[5],
          authoring(
              binding,
              binding.binding().metadata().kinds().getFirst().members().keySet().iterator().next(),
              mode,
              presence,
              data),
          name);
    }
  }

  @Test
  void exactPayloadBytes() throws IOException {
    for (String name : List.of("payload-bytes", "raw-magic-bytes")) {
      String[] parts = text(name + "/case.txt").split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
      byte[] data = hex("base/" + parts[2] + ".hex");
      var mode = parts[1].equals("solved") ? DataMode.SOLVED : DataMode.RAW;
      Binding binding = binding("a", mode, Presence.PRESENT);
      byte[] read = read(binding, mode, data);
      String actual = mode == DataMode.SOLVED ? HEX.formatHex(read) : Fingerprint.of(read).digits();
      assertEquals(parts[3], actual, name);
    }
  }

  @Test
  void contexts() throws IOException {
    for (String name : List.of("canonical-context", "group-selection", "typed-context")) {
      JsonObject source =
          (JsonObject)
              ((ReadResult.Accepted)
                      CanonicalJson.readValue(
                          Files.readAllBytes(FIXTURES.resolve(name + "/source.json"))))
                  .value();
      byte[] actual = context(source.members());
      assertArrayEquals(text(name + "/context.txt").getBytes(StandardCharsets.UTF_8), actual, name);
    }
  }

  @Test
  void declarations() throws IOException {
    for (String name :
        List.of(
            "solved-declaration",
            "solved-required",
            "solved-feature",
            "solved-field",
            "solved-setting")) {
      String[] parts =
          Pattern.compile("\\|").split(text(name + "/case.txt"), KEEP_TRAILING_EMPTY_FIELDS);
      assertEquals("declaration", parts[0], name);
      assertEquals(parts[4], JobsDeclarationFixtures.observe(parts[1], parts[2], parts[3]), name);
    }
  }

  @Test
  void memberOrder() throws IOException {
    String[] parts =
        Pattern.compile("\\|").split(text("member-order/case.txt"), KEEP_TRAILING_EMPTY_FIELDS);
    var values = new LinkedHashMap<String, Site.MemberValue>();
    var types = new LinkedHashMap<String, String>();
    var files = new LinkedHashMap<String, byte[]>();
    var facts = new LinkedHashMap<String, SolveState>();
    for (String item : Pattern.compile(",").split(parts[1], KEEP_TRAILING_EMPTY_FIELDS)) {
      String[] pair = Pattern.compile(":").split(item, KEEP_TRAILING_EMPTY_FIELDS);
      values.put(pair[0], new Site.MemberValue.DataFileValue("data/" + pair[0]));
      types.put(pair[0], "DATA_FILE");
      boolean stale = pair[1].equals("stale");
      files.put("data/" + pair[0], hex("base/" + (stale ? "valid" : "raw") + ".hex"));
      facts.put(pair[0], stale ? SolveState.STALE : SolveState.INVALID);
    }
    Binding base = binding("a", DataMode.SOLVED, Presence.PRESENT);
    var oldKind = base.binding().metadata().kinds().getFirst();
    var kind =
        new EditorResult.Kind(
            oldKind.component(),
            oldKind.name(),
            types,
            List.of(),
            List.of(),
            Optional.empty(),
            types.keySet(),
            Map.of(),
            Map.of(),
            Optional.of(types.keySet()));
    var metadata =
        new EditorResult.Metadata(
            List.of(kind), Map.of(), List.of(), base.binding().metadata().groups());
    var original = base.site().extensions().getFirst();
    var extension =
        new Site.Extension(
            original.name(), AT, original.component(), original.kind(), values, Map.of());
    var site =
        new Site(
            "minecraft:overworld",
            base.site().bounds(),
            List.of(),
            List.of(extension),
            List.of(),
            List.of());
    var bound =
        new EditorResult.SolvedBinding(
            metadata,
            base.binding().uses(),
            base.binding().constraints(),
            base.binding().elements(),
            base.binding().settings());
    var world = CapturedPhysics.absentWorld();
    var plan = SolvedPreflight.forPlan(site, files, bound, world, null);
    var editor = SolvedPreflight.forEditor(site, files, bound, world, null);
    assertEquals(parts[2], plan.failures().get("target").text());
    assertEquals(plan.failures(), editor.failures());
    assertEquals(Map.of("target", facts), editor.facts());
  }

  @Test
  void plannerPreflight() throws Exception {
    for (String name :
        List.of(
            "file-before-invalid", "invalid-unknown-read", "stale-cycle", "invalid-dependency")) {
      String[] parts = text(name + "/case.txt").split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
      Path site = temporary.resolve(name);
      copySite(site);
      Files.writeString(
          site.resolve("site.ae"),
          """
          site hall {
            language = 1
            dimension = "minecraft:overworld"
            uses = ["fixture.test"]
            bounds = { min = [0, 0, 0] max = [15, 15, 15] }
          }
          """);
      String dependent =
          switch (parts[3]) {
            case "unknown_read" -> "missing";
            case "cycle" -> "other";
            case "dependency" -> "other";
            default -> throw new IllegalArgumentException(parts[3]);
          };
      String other =
          switch (parts[3]) {
            case "cycle" -> "route other { on = target }\n";
            case "dependency" -> "route other { on = missing }\n";
            default -> "";
          };
      String raw = parts[1].equals("missing") ? " raw = \"missing.bin\"" : "";
      Files.writeString(
          site.resolve("route.ae"), "route target { on = " + dependent + raw + " }\n" + other);
      Map<String, byte[]> data =
          Map.of(
              "data/solved/target.solved",
              hex("base/" + (parts[2].equals("stale") ? "valid" : "raw") + ".hex"));
      var compilation = compile(site, data);
      List<Finding> findings =
          switch (compilation.outcome()) {
            case Outcome.Refused<CompiledPlan> refused -> refused.findings();
            case Outcome.Done<CompiledPlan> done -> done.value().findings();
          };
      Set<String> actual =
          findings.stream()
              .filter(finding ->
                  !(finding instanceof Finding.Named named)
                      || parts[1].equals("missing")
                      || named.name().equals("target"))
              .map(finding -> finding.code().text() + ":" + finding.cause().text())
              .collect(Collectors.toSet());
      assertEquals(Set.of(parts[4].split(",", KEEP_TRAILING_EMPTY_FIELDS)), actual, name);
    }
  }

  @Test
  void plannerFixtureFindings() throws Exception {
    for (String name : List.of("changed-setting", "legacy-raw")) {
      String[] parts = text(name + "/case.txt").split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
      Binding binding = binding(parts[3], DataMode.SOLVED, Presence.PRESENT);
      var constraints = binding.binding().constraints();
      var bounds = constraints.bounds();
      var kind = binding.binding().metadata().kinds().getFirst();
      var group = binding.binding().metadata().groups().getFirst();
      long speed = number(binding.binding().settings().getFirst().members().get("speed").value());
      Path site = temporary.resolve(name);
      copySite(site);
      Files.writeString(
          site.resolve("site.ae"),
          "site hall { language = 1 dimension = \"minecraft:overworld\" uses = [\""
              + kind.component()
              + "\"] bounds = { min = ["
              + bounds.minX()
              + ", "
              + bounds.minY()
              + ", "
              + bounds.minZ()
              + "] max = ["
              + bounds.maxX()
              + ", "
              + bounds.maxY()
              + ", "
              + bounds.maxZ()
              + "] } }\n");
      Files.writeString(
          site.resolve("route.ae"),
          "route target {}\nsettings " + group.name() + " { speed = " + speed + " }\n");
      var member = Member.solvedDataFile(new Name("route"));
      var registration =
          new Registration(
              "route",
              kind.component(),
              List.of(member),
              List.of(),
              List.of(),
              new Lowers.Forms(_ -> fail("invalid or stale solved data must block the lowerer")),
              new TreeMap<>());
      var settings =
          new SettingsDeclaration(
              new Name(group.name()),
              List.of(Member.optional(new Name("speed"), Member.Type.INTEGER)));
      var components =
          new Loaded(
              List.of(registration),
              List.of(kind.component()),
              List.of(),
              Conditions.NONE,
              List.of(),
              List.of(),
              Map.of(),
              Map.of(kind.component(), settings),
              Map.of(),
              Optional.empty(),
              Map.of());
      var compilation =
          compile(
              site,
              Map.of("data/solved/target.route", hex("base/" + parts[2] + ".hex")),
              components);
      var compiled = ((Outcome.Done<CompiledPlan>) compilation.outcome()).value();
      List<String> actual =
          compiled.findings().stream().map(f -> f.code().text() + " " + f.cause().text()).toList();
      assertEquals(Files.readAllLines(FIXTURES.resolve(name + "/findings.txt")), actual, name);
    }
  }

  /// Runs a real compile with a registered reader and the fixture's captured file.
  private static Planner.Compilation compile(Path site, Map<String, byte[]> data) throws Exception {
    var on = new Name("on");
    var level = new Name("level");
    var registration =
        new Registration(
            "route",
            "fixture.test",
            List.of(
                new Member(on, Member.Type.ELEMENT),
                Member.solvedDataFile(new Name("solved")),
                Member.optional(new Name("raw"), Member.Type.DATA_FILE)),
            List.of(new Member(level, Member.Type.INTEGER)),
            List.of(new Read.OfFeature(on, level)),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>());
    var components =
        new Loaded(
            List.of(registration),
            List.of("fixture.test"),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of());
    return compile(site, data, components);
  }

  private static Planner.Compilation compile(Path site, Map<String, byte[]> data, Loaded components)
      throws Exception {
    var snapshot =
        new DigestPrefix(
            StoredNames.selector(site.resolve(".ae/snapshots"))
                .digits()
                .substring(DIGEST_PREFIX_START, DIGEST_PREFIX_LENGTH));
    var registry =
        new DigestPrefix(
            StoredNames.selector(site.resolve(".ae/registry"))
                .digits()
                .substring(DIGEST_PREFIX_START, DIGEST_PREFIX_LENGTH));
    var stored =
        ((Outcome.Done<StoredInputs.Loaded>)
                StoredInputs.load(new SnapshotStore(site), snapshot, registry))
            .value();
    var compiling =
        new Planner.Compiling(
            snapshot,
            stored,
            components,
            OptionalInt.empty(),
            Map.of(),
            Planner.CompileMode.EDITOR,
            List.of());
    return new Planner(site, Fingerprint.of(new byte[0]).text())
        .compile(
            compiling,
            SiteDirectory.captureWithDisk(site, List.of(), Map.of()),
            new SiteDirectory.Data(
                data,
                data.keySet().stream()
                    .filter(SolvedFiles::reserved)
                    .sorted()
                    .map(path -> new SolvedFiles.Entry(path, true, ""))
                    .toList()));
  }

  private static void copySite(Path site) throws IOException {
    Path source = FIXTURES.getParent().resolve("lowering/base/site");
    try (var files = Files.walk(source)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        Path destination = site.resolve(source.relativize(file));
        Files.createDirectories(destination.getParent());
        Files.copy(file, destination);
      }
    }
  }

  /// Constructs the captured declarations and settings from a context source.
  private static byte[] context(Map<String, JsonValue> source) {
    var groups = contextGroups(array(source.get("groups")));
    String own = source.containsKey("own") ? string(source.get("own")) : groups.uses().getFirst();
    var target = contextTarget(own, source.get("named"));
    var protections = new LinkedHashMap<String, EditorResult.Box>();
    for (JsonValue item : array(source.get("protections"))) {
      List<JsonValue> protection = array(item);
      protections.put(string(protection.get(COMPONENT_INDEX)), box(protection.get(NAME_INDEX)));
    }
    var metadata =
        new EditorResult.Metadata(
            List.of(target.kind()), Map.of(), List.of(), groups.declarations());
    return SolvedContext.of(
        new EditorResult.SolvedBinding(
            metadata,
            groups.uses(),
            new EditorResult.SiteConstraints(box(source.get("bounds")), protections),
            target.elements(),
            groups.settings()),
        "target",
        string(source.get("member")));
  }

  /// Retains all declarations and the source precedence of used settings.
  private record ContextGroups(
      List<EditorResult.Group> declarations,
      List<String> uses,
      List<EditorResult.Setting> settings) {}

  private static ContextGroups contextGroups(List<JsonValue> fixtures) {
    var groups = new ArrayList<EditorResult.Group>();
    var uses = new ArrayList<String>();
    var settings = new LinkedHashMap<String, EditorResult.Setting>();
    for (JsonValue item : fixtures) {
      List<JsonValue> group = array(item);
      String component = string(group.get(COMPONENT_INDEX));
      String name = string(group.get(NAME_INDEX));
      boolean used = group.get(USED_INDEX) == JsonBoolean.TRUE;
      if (used) uses.add(component);
      var captured = contextGroup(component, name, array(group.get(DECLARATIONS_INDEX)));
      groups.add(captured.declaration());
      if (used && !captured.values().isEmpty())
        settings.putIfAbsent(
            name, new EditorResult.Setting(name, component, AT, AT, captured.values()));
    }
    return new ContextGroups(groups, uses, List.copyOf(settings.values()));
  }

  /// A declaration can exist even when the fixture supplies no value for it.
  private record ContextGroup(
      EditorResult.Group declaration, Map<String, EditorResult.Value> values) {}

  private static ContextGroup contextGroup(
      String component, String name, List<JsonValue> fixtures) {
    var types = new LinkedHashMap<String, String>();
    var optional = new LinkedHashSet<String>();
    var choices = new LinkedHashMap<String, List<String>>();
    var fields = new LinkedHashMap<String, List<EditorResult.Field>>();
    var values = new LinkedHashMap<String, EditorResult.Value>();
    for (JsonValue entry : fixtures) {
      List<JsonValue> declaration = array(entry);
      String member = string(declaration.get(COMPONENT_INDEX));
      String type = string(declaration.get(NAME_INDEX));
      List<String> words =
          array(declaration.get(DECLARATIONS_INDEX)).stream()
              .map(JobsConformanceTest::string)
              .toList();
      List<EditorResult.Field> recordFields =
          array(declaration.get(RECORD_FIELDS_INDEX)).stream()
              .map(JobsConformanceTest::field)
              .toList();
      types.put(member, type);
      if (string(declaration.get(USED_INDEX)).equals("OPTIONAL")) optional.add(member);
      if (!words.isEmpty()) choices.put(member, words);
      if (!recordFields.isEmpty()) fields.put(member, recordFields);
      List<JsonValue> value = array(declaration.get(VALUES_INDEX));
      if (string(value.getFirst()).equals("present")) {
        values.put(
            member,
            new EditorResult.Value(
                inputValue(type, words, recordFields, value.get(VALUE_PAYLOAD_INDEX)), AT, AT));
      }
    }
    return new ContextGroup(
        new EditorResult.Group(component, name, types, optional, choices, fields), values);
  }

  /// Keeps the target and the elements available to resolve its direct names.
  private record ContextTarget(EditorResult.Kind kind, List<EditorResult.Element> elements) {}

  private static ContextTarget contextTarget(String own, JsonValue references) {
    var named = new ArrayList<EditorResult.Element>();
    var names = new ArrayList<JsonValue>();
    if (references != null) {
      for (JsonValue entry : array(references)) {
        List<JsonValue> pair = array(entry);
        names.add(pair.get(COMPONENT_INDEX));
        if (pair.get(NAME_INDEX) instanceof JsonString component) {
          named.add(
              new EditorResult.Element(
                  string(pair.get(COMPONENT_INDEX)),
                  "other",
                  component.value(),
                  AT,
                  AT,
                  AT,
                  AT,
                  Optional.empty(),
                  Optional.empty()));
        }
      }
    }
    var members = names.isEmpty() ? Map.<String, String>of() : Map.of("on", "ELEMENTS");
    var values =
        names.isEmpty()
            ? Map.<String, EditorResult.Value>of()
            : Map.of("on", new EditorResult.Value(new JsonArray(names), AT, AT));
    var kind =
        new EditorResult.Kind(
            own,
            "route",
            members,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var target =
        new EditorResult.Element(
            "target", "route", own, AT, AT, AT, AT, Optional.empty(), Optional.empty(), values);
    named.add(target);
    return new ContextTarget(kind, named);
  }

  private static EditorResult.Field field(JsonValue value) {
    List<JsonValue> parts = array(value);
    return new EditorResult.Field(
        string(parts.get(COMPONENT_INDEX)),
        string(parts.get(NAME_INDEX)),
        array(parts.get(DECLARATIONS_INDEX)).stream().map(JobsConformanceTest::string).toList());
  }

  /// Converts fixture values to the representation supplied by an editor binding.
  private static JsonValue inputValue(
      String type, List<String> choices, List<EditorResult.Field> fields, JsonValue value) {
    return switch (type) {
      case "CHOICE" -> new JsonString(choices.get(Math.toIntExact(number(value))));
      case "NUMBER" ->
          new JsonString(
              number(array(value).get(BOX_MINIMUM_INDEX))
                  + "/"
                  + number(array(value).get(BOX_MAXIMUM_INDEX)));
      case "BOX" ->
          new JsonObject(
              Map.of(
                  "min", array(value).get(BOX_MINIMUM_INDEX),
                  "max", array(value).get(BOX_MAXIMUM_INDEX)));
      case "RECORDS" -> {
        var records = new ArrayList<JsonValue>();
        for (JsonValue record : array(value)) {
          var members = new LinkedHashMap<String, JsonValue>();
          for (int i = 0; i < fields.size(); i++) {
            var field = fields.get(i);
            members.put(
                field.name(),
                inputValue(field.type(), field.choices(), List.of(), array(record).get(i)));
          }
          records.add(new JsonObject(members));
        }
        yield new JsonArray(records);
      }
      default -> value;
    };
  }

  private static List<JsonValue> array(JsonValue value) {
    return ((JsonArray) value).elements();
  }

  private static String string(JsonValue value) {
    return ((JsonString) value).value();
  }

  /// The real site and captured declarations used by preflight.
  private record Binding(Site site, EditorResult.SolvedBinding binding) {}

  /// Whether the declared data file contains a solved envelope.
  private enum DataMode {
    SOLVED,
    RAW
  }

  /// Whether the optional data file is supplied.
  private enum Presence {
    PRESENT,
    ABSENT
  }

  /// Constructs a binding from the context fixture's inputs.
  private static Binding binding(String fixture, DataMode mode, Presence presence)
      throws IOException {
    JsonObject source =
        (JsonObject)
            ((ReadResult.Accepted)
                    CanonicalJson.readValue(
                        Files.readAllBytes(FIXTURES.resolve("base/" + fixture + ".context"))))
                .value();
    Map<String, JsonValue> object = source.members();
    String member = ((JsonString) object.get("member")).value();
    List<JsonValue> group =
        ((JsonArray) ((JsonArray) object.get("groups")).elements().getFirst()).elements();
    String component = ((JsonString) group.get(COMPONENT_INDEX)).value();
    String groupName = ((JsonString) group.get(NAME_INDEX)).value();
    List<JsonValue> declaration =
        ((JsonArray) ((JsonArray) group.get(DECLARATIONS_INDEX)).elements().getFirst()).elements();
    String settingName = ((JsonString) declaration.get(COMPONENT_INDEX)).value();
    JsonValue setting =
        ((JsonArray) declaration.get(VALUES_INDEX)).elements().get(VALUE_PAYLOAD_INDEX);
    var groupMetadata =
        new EditorResult.Group(
            component,
            groupName,
            Map.of(settingName, "INTEGER"),
            Set.of(settingName),
            Map.of(),
            Map.of());
    var kind =
        new EditorResult.Kind(
            component,
            "route",
            Map.of(member, "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(member),
            Map.of(),
            Map.of(),
            Optional.of(mode == DataMode.SOLVED ? Set.of(member) : Set.of()));
    var metadata =
        new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of(groupMetadata));
    var element =
        new EditorResult.Element(
            "target", "route", component, AT, AT, AT, AT, Optional.empty(), Optional.empty());
    var settings =
        List.of(
            new EditorResult.Setting(
                groupName,
                component,
                AT,
                AT,
                Map.of(settingName, new EditorResult.Value(setting, AT, AT))));
    EditorResult.Box bounds = box(object.get("bounds"));
    var protections = new LinkedHashMap<String, EditorResult.Box>();
    for (JsonValue value : ((JsonArray) object.get("protections")).elements()) {
      List<JsonValue> entry = ((JsonArray) value).elements();
      protections.put(
          ((JsonString) entry.get(COMPONENT_INDEX)).value(), box(entry.get(NAME_INDEX)));
    }
    var constraints = new EditorResult.SiteConstraints(bounds, protections);
    var members =
        presence == Presence.ABSENT
            ? Map.<String, Site.MemberValue>of()
            : Map.<String, Site.MemberValue>of(
                member, new Site.MemberValue.DataFileValue("data/route"));
    var extension = new Site.Extension("target", AT, component, "route", members, Map.of());
    var site =
        new Site(
            "minecraft:overworld",
            new Box(
                new Position(ORIGIN_COORDINATE, ORIGIN_COORDINATE, ORIGIN_COORDINATE),
                new Position(UNIT_COORDINATE, UNIT_COORDINATE, UNIT_COORDINATE)),
            List.of(),
            List.of(extension),
            List.of(),
            List.of());
    return new Binding(
        site,
        new EditorResult.SolvedBinding(
            metadata, List.of(component), constraints, List.of(element), settings));
  }

  private static EditorResult.Box box(JsonValue value) {
    List<JsonValue> corners = ((JsonArray) value).elements();
    List<JsonValue> min = ((JsonArray) corners.get(BOX_MINIMUM_INDEX)).elements();
    List<JsonValue> max = ((JsonArray) corners.get(BOX_MAXIMUM_INDEX)).elements();
    return new EditorResult.Box(
        number(min.get(X_COORDINATE_INDEX)),
        number(min.get(Y_COORDINATE_INDEX)),
        number(min.get(Z_COORDINATE_INDEX)),
        number(max.get(X_COORDINATE_INDEX)),
        number(max.get(Y_COORDINATE_INDEX)),
        number(max.get(Z_COORDINATE_INDEX)));
  }

  private static long number(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  /// Reads through the element interface a lowerer receives.
  private static byte[] read(Binding binding, DataMode mode, byte[] data) {
    Site.Extension extension = binding.site().extensions().getFirst();
    String member = extension.members().keySet().iterator().next();
    var declaration =
        mode == DataMode.SOLVED
            ? Member.solvedDataFile(new Name(member))
            : Member.optional(new Name(member), Member.Type.DATA_FILE);
    var files = Map.of("data/route", data);
    var checked =
        SolvedPreflight.forPlan(
            binding.site(), files, binding.binding(), CapturedPhysics.absentWorld(), null);
    var block =
        ElementBlock.ofRule(
            extension,
            List.of(declaration),
            List.of(),
            new Digests(List.of(extension), files),
            checked.data(),
            GroupSettings.NONE.reads(extension, new SettingRefusals()),
            List.of());
    ByteBuffer bytes = block.dataFile(new Name(member));
    byte[] result = new byte[bytes.remaining()];
    bytes.get(result);
    return result;
  }

  private static String authoring(
      Binding binding, String member, DataMode mode, Presence presence, byte[] data) {
    if (presence == Presence.ABSENT) {
      Site.Extension extension = binding.site().extensions().getFirst();
      var declaration = Member.solvedDataFile(new Name(member));
      var reads = new ElementBlock.Reads(List.of(), Map.of(), Map.of(), Map.of(), new ReadLog());
      var block =
          new ElementBlock(
              extension,
              List.of(declaration),
              reads,
              Map.of(),
              new Digests(List.of(extension), Map.of()));
      return block.has(new Name(member)) ? "present" : "absent";
    }
    try {
      if (mode == DataMode.SOLVED) Engine.solvedPayload(data, member);
      else read(binding, DataMode.RAW, data);
      return mode == DataMode.SOLVED ? "payload" : "raw";
    } catch (IllegalStateException _) {
      return "invalid";
    }
  }

  private static String text(String path) throws IOException {
    return Files.readString(FIXTURES.resolve(path), StandardCharsets.UTF_8).stripTrailing();
  }

  private static byte[] hex(String path) throws IOException {
    return HEX.parseHex(text(path));
  }
}
