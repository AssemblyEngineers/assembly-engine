package org.assemblyengine.engine.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Requires the engine's finding catalog to agree with active contracts and to refuse invalid
/// causes.
class CodeCatalogTest {
  private static final Path CATALOG = Path.of("..", "..", "contracts", "findings.json");
  private static final Path RUNS = Path.of("src", "conformance", "resources", "fixture-runs.txt");
  private static final Pattern FIXTURE_RUN =
      Pattern.compile("^(\\S+)[ \\t]+(\\S+)(?:[ \\t]+(\\S+))?$", Pattern.MULTILINE);
  private static final Pattern REQUIREMENT =
      Pattern.compile("(?m)^(R-[A-Z]+-[1-9][0-9]*) (AE\\d{4}) ([a-z][a-z0-9_]*)$");
  private static final Pattern CITATION = Pattern.compile("`(R-[A-Z]+-[1-9][0-9]*)`");
  private static final Pattern FIXTURE_FINDING =
      Pattern.compile("^(AE\\d{4}) ([a-z][a-z0-9_]*)(?: |$)");
  private static final Pattern ENTRY = Pattern.compile("\"(AE\\d{4})\": \\{");
  private static final Pattern CAUSES = Pattern.compile("\"causes\": \\[(.*?)]");
  private static final Pattern MESSAGE = Pattern.compile("\"message\": \"(.*?)\",\n");
  private static final Pattern SEVERITY = Pattern.compile("\"severity\": \"([a-z]+)\"");
  private static final Pattern DOWNGRADABLE = Pattern.compile("\"downgradable\": (true|false)");
  // An entry holds no `}` before its pending causes, so a match never runs into the next entry.
  private static final Pattern PENDING_CAUSES =
      Pattern.compile("\"(AE\\d{4})\": \\{[^}]*?\"pending_causes\": \\[(.*?)]");

  /// A cause expected by a golden finding for one catalog code.
  private record FindingCause(String code, String cause) {}

  @Test
  void everyCodeMatchesItsCatalogEntry() throws IOException {
    String catalog = Files.readString(CATALOG, StandardCharsets.UTF_8);
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    var pending = pendingCauses(fixtures, RUNS, catalogPairs(catalog), enginePairs());

    var expected = new TreeMap<String, List<String>>();
    Matcher entry = ENTRY.matcher(catalog);
    while (entry.find()) {
      String rest = catalog.substring(entry.end());
      Matcher causes = CAUSES.matcher(rest);
      Matcher message = MESSAGE.matcher(rest);
      Matcher severity = SEVERITY.matcher(rest);
      Matcher downgradable = DOWNGRADABLE.matcher(rest);
      assertEquals(true, causes.find() && message.find() && severity.find() && downgradable.find());
      expected.put(
          entry.group(1),
          List.of(
              message.group(1),
              activeCauses(entry.group(1), causes.group(1), pending),
              severity.group(1),
              downgradable.group(1)));
    }

    // Which codes a downgrade can name and which never block come from the catalog.
    var actual = new TreeMap<String, List<String>>();
    for (Code code : Code.values()) {
      String causes = String.join(",", code.causes().stream().map(Cause::text).toList());
      actual.put(
          code.text(),
          List.of(
              code.template(),
              causes,
              code.warning() ? "warning" : "error",
              String.valueOf(code.downgradable())));
    }

    // Only the codes the engine raises are in the enum, so the catalog may hold more.
    for (var raised : actual.entrySet()) {
      assertEquals(expected.get(raised.getKey()), raised.getValue(), raised.getKey());
    }

    // Binding asks the enum whether a code is downgradable, so every code the catalog marks
    // downgradable is in it.
    for (var listed : expected.entrySet()) {
      if (listed.getValue().get(3).equals("true")) {
        assertEquals(true, actual.containsKey(listed.getKey()), listed.getKey());
      }
    }
  }

  @Test
  void turningConformanceOnMakesItsFixtureCauseRequired(@TempDir Path fixtures) throws IOException {
    Path runs = fixtures.resolve("fixture-runs.txt");
    Path example = Files.createDirectories(fixtures.resolve("example"));
    write(fixtures.resolve("example-causes.txt"), "R-EXAMPLE-1 AE0001 new_cause\n");
    write(example.resolve("case.txt"), "Verifies `R-EXAMPLE-1`.\n");
    write(example.resolve("findings.txt"), "AE0001 new_cause place\n");
    String listed = "\"existing_cause\", \"new_cause\"";
    var catalog =
        Set.of(
            new FindingCause("AE0001", "existing_cause"), new FindingCause("AE0001", "new_cause"));

    write(runs, "example off example-causes.txt\n");
    var off = pendingCauses(fixtures, runs, catalog, Set.of());
    var implemented = pendingCauses(fixtures, runs, catalog, catalog);
    write(runs, "example engine\n");
    var on = pendingCauses(fixtures, runs, catalog, Set.of());

    assertEquals("existing_cause", activeCauses("AE0001", listed, off));
    assertEquals("existing_cause,new_cause", activeCauses("AE0001", listed, implemented));
    assertEquals("existing_cause,new_cause", activeCauses("AE0001", listed, on));
  }

  @Test
  void anOffFixtureCannotHideDriftInTheOwnershipIndexCause(@TempDir Path fixtures)
      throws IOException {
    Path runs = fixtures.resolve("fixture-runs.txt");
    Path active = Files.createDirectories(fixtures.resolve("index"));
    Path off = Files.createDirectories(fixtures.resolve("member-presentation"));
    Path pool = Files.createDirectories(off.resolve("base"));
    String existing = "AE5003 inconsistent at index/manifest.json\n";
    write(active.resolve("verify.txt"), existing);
    write(pool.resolve("findings.txt"), existing);

    write(
        runs,
        """
        index cli
        member-presentation off pending-causes.txt
        """);
    write(
        fixtures.resolve("pending-causes.txt"),
        """
        R-CASE-1 AE8014 invalid_member_default
        R-CASE-2 AE5003 inconsistent
        """);
    var inconsistent = new FindingCause("AE5003", "inconsistent");
    var catalog = Set.of(inconsistent);

    assertEquals(
        "inconsistent",
        activeCauses(
            "AE5003", "\"inconsistent\"", pendingCauses(fixtures, runs, catalog, Set.of())));
    write(pool.resolve("case.txt"), "Verifies `R-CASE-2`.\n");
    assertEquals(Set.of(), pendingCauses(fixtures, runs, catalog, Set.of()));
    write(pool.resolve("findings.txt"), "AE5003 invented at index/manifest.json\n");
    assertThrows(AssertionError.class, () -> pendingCauses(fixtures, runs, catalog, Set.of()));
  }

  /// An off case can defer only a catalog pair assigned by the requirement it verifies.
  private static Set<FindingCause> pendingCauses(
      Path fixtures, Path runs, Set<FindingCause> catalog, Set<FindingCause> raised)
      throws IOException {
    var active = new LinkedHashSet<Path>();
    var pending = new LinkedHashSet<FindingCause>();
    Matcher row = FIXTURE_RUN.matcher(read(runs));
    while (row.find()) {
      Path root = fixtures.resolve(row.group(1));
      if (row.group(2).equals("off")) {
        String assignments = row.group(3);
        if (assignments == null) {
          throw new AssertionError(root + ": an off run needs cause assignments");
        }
        pending.addAll(
            offCauses(root, requirements(read(runs.resolveSibling(assignments))), catalog));
      } else {
        active.add(root);
      }
    }

    pending.removeAll(raised);
    if (pending.isEmpty()) return Set.of();
    for (Path root : active) {
      for (Path file : expectations(root, Set.of("findings.txt", "verify.txt"))) {
        pending.removeAll(pairs(FIXTURE_FINDING, Files.readAllLines(file, StandardCharsets.UTF_8)));
      }
    }
    return pending;
  }

  /// Reads new cause assignments from requirement definitions, not from fixture data.
  private static Map<String, Set<FindingCause>> requirements(String rows) {
    var assignments = new TreeMap<String, Set<FindingCause>>();
    Matcher requirement = REQUIREMENT.matcher(rows);
    while (requirement.find()) {
      assignments
          .computeIfAbsent(requirement.group(1), _ -> new LinkedHashSet<>())
          .add(new FindingCause(requirement.group(2), requirement.group(3)));
    }
    return assignments;
  }

  /// Checks every off finding against the catalog, then selects only cited cause assignments.
  private static Set<FindingCause> offCauses(
      Path root, Map<String, Set<FindingCause>> requirements, Set<FindingCause> catalog)
      throws IOException {
    var pending = new LinkedHashSet<FindingCause>();
    for (Path file : expectations(root, Set.of("findings.txt", "verify.txt"))) {
      var observed = new LinkedHashSet<FindingCause>();
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        Matcher finding = FIXTURE_FINDING.matcher(line);
        assertEquals(true, finding.find(), file + ": " + line);
        var pair = new FindingCause(finding.group(1), finding.group(2));
        assertEquals(true, catalog.contains(pair), file + ": " + pair);
        observed.add(pair);
      }

      Path description = file.resolveSibling("case.txt");
      if (!Files.isRegularFile(description)) continue;
      Matcher citation = CITATION.matcher(read(description));
      while (citation.find()) {
        for (FindingCause pair : requirements.getOrDefault(citation.group(1), Set.of())) {
          if (observed.contains(pair)) pending.add(pair);
        }
      }
    }
    return pending;
  }

  /// Lists textual expectation files used by finding and verification cases.
  private static List<Path> expectations(Path root, Set<String> names) throws IOException {
    try (var paths = Files.walk(root)) {
      return paths
          .filter(path -> names.contains(path.getFileName().toString()))
          .filter(Files::isRegularFile)
          .toList();
    }
  }

  /// Reads the code and cause pairs expressed in golden lines.
  private static Set<FindingCause> pairs(Pattern pattern, List<String> lines) {
    var causes = new LinkedHashSet<FindingCause>();
    for (String line : lines) {
      Matcher finding = pattern.matcher(line);
      while (finding.find()) causes.add(new FindingCause(finding.group(1), finding.group(2)));
    }
    return causes;
  }

  /// Lists the catalog's code and cause pairs before any run is taken into account.
  private static Set<FindingCause> catalogPairs(String catalog) {
    var result = new LinkedHashSet<FindingCause>();
    Matcher entry = ENTRY.matcher(catalog);
    while (entry.find()) {
      Matcher causes = CAUSES.matcher(catalog).region(entry.end(), catalog.length());
      assertEquals(true, causes.find(), entry.group(1));
      for (String cause : causes.group(1).replace("\"", "").split(", ", -1)) {
        if (!cause.isEmpty()) result.add(new FindingCause(entry.group(1), cause));
      }
    }
    return result;
  }

  /// Protects every implemented pair independently of whether a fixture expects it.
  private static Set<FindingCause> enginePairs() {
    var result = new LinkedHashSet<FindingCause>();
    for (Code code : Code.values()) {
      for (Cause cause : code.causes()) result.add(new FindingCause(code.text(), cause.text()));
    }
    return result;
  }

  private static String read(Path path) throws IOException {
    return Files.readString(path, StandardCharsets.UTF_8);
  }

  private static void write(Path path, String text) throws IOException {
    Files.writeString(path, text, StandardCharsets.UTF_8);
  }

  /// Keeps catalog cause order and excludes exactly the causes owned only by pending runs.
  private static String activeCauses(String code, String listed, Set<FindingCause> pending) {
    return Arrays.stream(listed.replace("\"", "").split(", "))
        .filter(cause -> !pending.contains(new FindingCause(code, cause)))
        .collect(Collectors.joining(","));
  }

  @Test
  void aReservedSpellingIsABlockingBindingFinding() {
    assertEquals("AE2343", Code.RESERVED_PATH_SPELLING.text());
    assertEquals(List.of(Cause.NOT_ACCEPTED), Code.RESERVED_PATH_SPELLING.causes());
    assertEquals(false, Code.RESERVED_PATH_SPELLING.warning());
    assertEquals(false, Code.RESERVED_PATH_SPELLING.downgradable());
  }

  @Test
  void solveRefusalsMatchTheCatalog() {
    assertEquals("AE8026", Code.SOLVE.text());
    assertEquals(false, Code.SOLVE.warning());
    assertEquals(false, Code.SOLVE.downgradable());
    assertEquals(
        "The solve for route3 cannot finish: unknown_solver.",
        new Finding.Named(Code.SOLVE, Cause.UNKNOWN_SOLVER, new Place.None(), "route3").message());
  }

  @Test
  void solvedDataIsAnUndowngradableErrorWhoseAbsentAndStaleCausesArePending() {
    assertEquals("AE3005", Code.SOLVED_DATA.text());
    assertEquals(false, Code.SOLVED_DATA.warning());
    assertEquals(false, Code.SOLVED_DATA.downgradable());
    assertEquals(List.of(Cause.ABSENT, Cause.INVALID, Cause.STALE), Code.SOLVED_DATA.causes());
    assertEquals(List.of(Cause.ABSENT, Cause.STALE), Code.SOLVED_DATA.pendingCauses());
    assertEquals(
        "The solved data for route is stale.",
        new Finding.Named(Code.SOLVED_DATA, Cause.STALE, new Place.WholeFile("route.ae"), "route")
            .message());
  }

  @Test
  void theCatalogGivesPendingStandingToTheCausesTheEngineDoes() throws IOException {
    String catalog = Files.readString(CATALOG, StandardCharsets.UTF_8);
    var listed = new TreeMap<String, String>();
    Matcher entry = PENDING_CAUSES.matcher(catalog);
    while (entry.find()) {
      listed.put(entry.group(1), entry.group(2).replace("\"", "").replace(" ", ""));
    }

    var raised = new TreeMap<String, String>();
    for (Code code : Code.values()) {
      if (!code.pendingCauses().isEmpty()) {
        raised.put(
            code.text(), String.join(",", code.pendingCauses().stream().map(Cause::text).toList()));
      }
    }
    assertEquals(false, listed.isEmpty());
    assertEquals(listed, raised);
  }

  @Test
  void theFindingOfAnElementThatWroteNothingIsAWarningWithTwoCausesAndNoDowngrade() {
    assertEquals("AE5007", Code.PLAN_UNCHANGED.text());
    assertEquals(true, Code.PLAN_UNCHANGED.warning());
    assertEquals(false, Code.PLAN_UNCHANGED.downgradable());
    assertEquals(List.of(Cause.NOTHING_WRITTEN, Cause.SETS_NO_CELLS), Code.PLAN_UNCHANGED.causes());
    assertEquals(
        "floor wrote nothing: nothing_written.",
        new Finding.Named(
                Code.PLAN_UNCHANGED,
                Cause.NOTHING_WRITTEN,
                new Place.WholeFile("floor.ae"),
                "floor")
            .message());
    assertThrows(
        EngineFault.class,
        () ->
            new Finding.Named(
                Code.PLAN_CELLS, Cause.NOTHING_WRITTEN, new Place.WholeFile("floor.ae"), "floor"));
  }

  @Test
  void theFindingOfAnElementWithNoSeamIsAnErrorThatNoDowngradeLifts() {
    assertEquals("AE4172", Code.PHYSICAL_MISSING_SEAM.text());
    assertEquals(false, Code.PHYSICAL_MISSING_SEAM.warning());
    assertEquals(false, Code.PHYSICAL_MISSING_SEAM.downgradable());
    assertEquals(List.of(Cause.NO_SEAM), Code.PHYSICAL_MISSING_SEAM.causes());
    assertEquals(
        "deck has a seam condition and no seam to test.",
        new Finding.Named(
                Code.PHYSICAL_MISSING_SEAM, Cause.NO_SEAM, new Place.WholeFile("deck.ae"), "deck")
            .message());
  }

  @Test
  void theLoweringFindingTakesTheCausesOfAnInvalidTerminal() {
    assertEquals(true, Code.LOWERING.causes().contains(Cause.TERMINAL_OUTSIDE));
    assertEquals(true, Code.LOWERING.causes().contains(Cause.TERMINAL_INWARD));
    assertEquals("terminal_outside", Cause.TERMINAL_OUTSIDE.text());
    assertEquals("terminal_inward", Cause.TERMINAL_INWARD.text());
  }

  @Test
  void theFindingOfAnElementThatNeedsASettingNamesTheSettingAndItsGroupByOneString() {
    var place = new Place.Position("design.ae", 1, 7);

    // The template has one place for a name, so the finding names the setting with its group in
    // one string and the message needs no second part.
    assertEquals(false, Code.SETTING.template().contains("{name}"));
    assertEquals(
        "An element cannot be lowered: missing_setting: min_radius in settings transport is"
            + " required.",
        new Finding.Named(
                Code.SETTING, Cause.MISSING_SETTING, place, "min_radius in settings transport")
            .message());
    assertThrows(
        EngineFault.class, () -> new Finding.Plain(Code.SETTING, Cause.MISSING_SETTING, place));
    assertEquals(List.of(Cause.MISSING_SETTING), Code.SETTING.causes());
  }

  @Test
  void aFindingRefusesACauseItsCodeDoesNotTake() {
    var place = new Place.WholeFile("floor.ae");

    assertThrows(
        EngineFault.class, () -> new Finding.Plain(Code.SYNTAX, Cause.NOT_CANONICAL, place));
  }

  @Test
  void onlyTheDimensionMismatchCanReplaceTheSyncAnswerMessage() {
    assertThrows(
        EngineFault.class,
        () -> new Finding.Plain(Code.SYNC_ANSWER, Cause.INVALID_MEMBERS, Place.NONE, "Check."));
  }

  @Test
  void aFindingNamesAPartExactlyWhenItsMessageDoes() {
    var place = new Place.WholeFile("floor.ae");

    assertThrows(EngineFault.class, () -> new Finding.Plain(Code.MEMBER, Cause.UNKNOWN, place));
    assertThrows(
        EngineFault.class,
        () -> new Finding.Named(Code.SYNTAX, Cause.UNEXPECTED_END, place, "tint"));
    assertEquals(
        "The member tint is unknown.",
        new Finding.Named(Code.MEMBER, Cause.UNKNOWN, place, "tint").message());
  }

  @Test
  void everyCauseIsTakenByACode() {
    List<Cause> taken = Arrays.stream(Code.values()).flatMap(c -> c.causes().stream()).toList();

    for (Cause cause : Cause.values()) {
      assertEquals(true, taken.contains(cause), cause.text());
    }
  }
}
