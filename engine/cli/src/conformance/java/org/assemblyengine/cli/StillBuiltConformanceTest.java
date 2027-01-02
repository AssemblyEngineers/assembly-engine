package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs the cases of `still-built/`, whose README gives their steps: a site with the take-out
/// fixture component beside the builder fixture component, whose plans `ae` applies to a scripted
/// mod.
class StillBuiltConformanceTest {
  private static final Path CASES = PendingSolveSite.FIXTURES.resolve("still-built");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String TAKEOUT = "fixture.takeout";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the still-built fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  /// An agent or a program reads the whole output, so a large assembly must not make it longer.
  @Test
  void theOutputStaysAsLongHoweverManyElementsAreFinished() throws Exception {
    assertEquals(oneMoreThan(3), oneMoreThan(300));
  }

  /// Builds that many elements, adds one, and gives the lengths of the text and of the second form
  /// without the digits of the count.
  private static List<Integer> oneMoreThan(int built) throws Exception {
    Path work = Files.createTempDirectory("still-built-many");
    try {
      var site = new Case(work);
      site.site.design(blocks(built));
      site.step("apply");
      site.site.design(blocks(built + 1));
      var command = site.site.stored(site.snapshot(1800000, Long.MAX_VALUE, Set.of()), "plan");
      var second = site.secondForm(command);
      assertEquals(built, Case.finished(second));
      var text = site.checkedPlan(command);
      assertEquals(
          built, text.out().lines().filter(line -> line.startsWith("AE5007 nothing")).count());
      String count = "unchanged: " + built + " elements\n";
      assertTrue(text.out().contains(count), text::printed);
      var printed = CaseFiles.run(command, site.site.root());
      int digits = Integer.toString(built).length();
      return List.of(printed.out().length() - digits, second.out().length() - digits);
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// One block for each element, in layers above the ground of the chunk at the origin.
  private static String[] blocks(int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> {
          String at = "[" + i % 16 + ", " + (65 + i / 256) + ", " + i / 16 % 16 + "]";
          return "cells block"
              + i
              + " { box = { min = "
              + at
              + " max = "
              + at
              + " } block = \"minecraft:stone\" }";
        })
        .toArray(String[]::new);
  }

  private static void run(Path directory) throws Exception {
    Path work = Files.createTempDirectory("still-built-case");
    try {
      var run = new Case(work);
      List<String> steps = CaseFiles.lines(directory.resolve("steps.txt"));
      for (int i = 0; i < steps.size(); i++) {
        if (steps.get(i).equals("design")) {
          var design = new ArrayList<String>();
          while (i + 1 < steps.size() && steps.get(i + 1).startsWith("  ")) {
            design.add(steps.get(++i).substring(2));
          }
          run.site.design(design.toArray(String[]::new));
        } else {
          run.step(steps.get(i));
        }
      }

      var expected =
          CaseFiles.lines(directory.resolve("expected.txt")).stream()
              .map(StillBuiltConformanceTest::worldLine)
              .toList();
      assertEquals(expected, run.outcome);
      assertEquals(
          CaseFiles.lines(directory.resolve("findings.txt")).stream()
              .map(line -> line.replace(" design.ae ", " bay/design.ae "))
              .toList(),
          CaseFiles.printedFindings(String.join("\n", run.outcome)));
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// The compiler qualifies typed names, including release and downgrade entries. A malformed
  /// downgrade still identifies the local spelling, and the author's reason stays verbatim.
  private static String worldLine(String line) {
    String placed = line.replace(" at design.ae:", " at bay/design.ae:");
    if (placed.startsWith("releases ") && !placed.equals("releases none")) {
      return "releases bay." + placed.substring("releases ".length()).replace(" ", " bay.");
    }
    return placed
        .replaceFirst("^(cells|downgraded) ", "$1 bay.")
        .replaceFirst("^(AE5009 blocks_stand: )", "$1bay.")
        .replaceFirst("^(AE5007 .*: )([a-z]+ wrote nothing:)", "$1bay.$2")
        .replaceFirst("^(AE5001 .*The cells of )", "$1bay.")
        .replaceFirst("^(AE3005 .*The solved data for )", "$1bay.")
        .replaceFirst("^(AE5470 .*The downgrade for )", "$1bay.");
  }

  /// Stores the jar of the take-out component among the site's components and gives its
  /// fingerprint, which the site's lock has to name.
  static Fingerprint installTakeOut(Path root) throws IOException {
    return installTakeOutIn(root.resolve(".ae/components"));
  }

  private static Fingerprint installTakeOutIn(Path components) throws IOException {
    String descriptor =
        "{\"id\":\"fixture.takeout\",\"api\":\"0.5.26\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"fixture.takeout.engine.Entry\"}";
    var entries = new ArrayList<FixtureZip.Entry>();
    for (String name : List.of("Entry", "Entry$Overlay", "Entry$Span")) {
      String path = "fixture/takeout/engine/" + name + ".class";
      try (var input =
          Objects.requireNonNull(
              StillBuiltConformanceTest.class.getResourceAsStream("/" + path), path)) {
        entries.add(new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes())));
      }
    }
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
    Fingerprint fingerprint = Fingerprint.of(jar);
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    return fingerprint;
  }

  /// One case's site, the blocks of its world and what its plans gave.
  private static final class Case {
    private final BuilderSite site;
    private final Map<List<Long>, BuilderSite.Placed> world = new LinkedHashMap<>();
    private final Map<String, String> lock = new TreeMap<>();
    private final List<String> outcome = new ArrayList<>();
    private String dimension = "minecraft:overworld";
    // The plan of the last apply, which a rollback names.
    private String applied = "";
    private String unanswered = "";

    Case(Path work) throws IOException {
      site = BuilderSite.installWorld(work);
      JSON.readTree(Files.readString(site.root().resolve("world.lock")))
          .path("components")
          .properties()
          .forEach(entry -> lock.put(entry.getKey(), entry.getValue().asString()));
      lock.put(TAKEOUT, installTakeOutIn(site.root().resolve(".ae-world/components")).text());
      writeSite();
      for (long z = 0; z < 16; z++) {
        for (long x = 0; x < 16; x++) {
          place(x, 64, z, "minecraft:stone", Map.of());
        }
      }
    }

    void step(String line) throws Exception {
      List<String> words = Arrays.asList(line.split(" ", -1));
      switch (words.getFirst()) {
        case "set" -> set(words);
        case "apply" -> {
          applied = site.build(snapshot(1200, Long.MAX_VALUE, Set.of()));
          apply(applied);
        }
        case "rollback" -> site.rollbackLast(applied, Long.parseLong(words.get(1)));
        case "rollback-failed" -> site.rollbackFails(applied);
        case "apply-unanswered" -> {
          unanswered = site.buildAndLoseTheAnswer(snapshot(1200, Long.MAX_VALUE, Set.of()));
          apply(unanswered);
        }
        case "unlock" -> {
          lock.remove(words.get(1));
          writeSite();
        }
        case "dimension" -> {
          dimension = words.get(1);
          writeSite();
        }
        case "plan" -> plan(line, words.subList(1, words.size()));
        default -> throw new IllegalArgumentException("not a step: " + line);
      }
    }

    private void set(List<String> words) {
      var properties = new HashMap<String, String>();
      for (String property : words.subList(5, words.size())) {
        List<String> parts = Arrays.asList(property.split("=", -1));
        properties.put(parts.get(0), parts.get(1));
      }
      place(
          Long.parseLong(words.get(1)),
          Long.parseLong(words.get(2)),
          Long.parseLong(words.get(3)),
          words.get(4),
          properties);
    }

    private void place(long x, long y, long z, String block, Map<String, String> properties) {
      if (block.equals("minecraft:air")) {
        world.remove(List.of(x, y, z));
      } else {
        world.put(List.of(x, y, z), new BuilderSite.Placed(x, y, z, block, properties));
      }
    }

    /// Writes the cells of the plan to the world, as the transaction of its apply does.
    private void apply(String planId) throws IOException {
      Path cells = site.root().resolve(".ae-world/plans/" + planId + "/cells");
      if (!Files.isDirectory(cells)) return;
      List<Path> files;
      try (var listed = Files.list(cells)) {
        files = listed.sorted().toList();
      }
      for (Path file : files) {
        for (JsonNode cell : JSON.readTree(Files.readString(file))) {
          long x = cell.path("at").get(0).asLong();
          long y = cell.path("at").get(1).asLong();
          long z = cell.path("at").get(2).asLong();
          if (cell.path("kind").asString().equals("clear")) {
            place(x, y, z, "minecraft:air", Map.of());
          } else if (cell.path("kind").asString().equals("write")) {
            var properties = new HashMap<String, String>();
            cell.path("to")
                .path("properties")
                .properties()
                .forEach(entry -> properties.put(entry.getKey(), entry.getValue().asString()));
            place(x, y, z, cell.path("to").path("block").asString(), properties);
          }
        }
      }
    }

    private void plan(String line, List<String> options) throws Exception {
      long tick = 1800000;
      long chunks = Long.MAX_VALUE;
      var unread = new HashSet<Long>();
      var arguments = new ArrayList<String>();
      boolean cells = false;
      boolean editor = false;
      for (String option : options) {
        List<String> parts = Arrays.asList(option.split("=", -1));
        switch (parts.getFirst()) {
          case "tick" -> tick = Long.parseLong(parts.get(1));
          case "chunks" -> chunks = Long.parseLong(parts.get(1));
          case "unread" -> unread.add(Long.parseLong(parts.get(1)));
          case "stage" -> arguments.addAll(List.of("--stage", parts.get(1)));
          case "cells" -> cells = true;
          case "editor" -> editor = true;
          default -> throw new IllegalArgumentException("not an option: " + option);
        }
      }

      outcome.add(line);
      String snapshot = snapshot(tick, chunks, unread);
      if (editor) {
        compile(snapshot);
        return;
      }

      var command = new ArrayList<>(site.stored(snapshot, "plan"));
      command.addAll(arguments);
      if (!unanswered.isEmpty()) {
        checkPending(command, snapshot);
        return;
      }
      var run = checkedPlan(command);
      Optional<Path> planned = Optional.empty();
      for (String printed : run.out().lines().toList()) {
        if (printed.startsWith("planned: ")) {
          planned = Optional.of(site.root().resolve(printed.substring("planned: ".length())));
        } else if (!printed.startsWith("Reused an existing plan.")) {
          // A release writes nothing, so plans against two snapshots can be one plan.
          outcome.add(printed);
        }
      }
      if (planned.isPresent()) {
        record(planned.orElseThrow());
      } else {
        outcome.add("refused");
      }
      if (cells) {
        listCells(command);
      }
    }

    /// The case lists every finding, which the first form of the events has, and then the count of
    /// the finished elements. The text has to hold the findings of the second form and that count.
    private CaseFiles.Run checkedPlan(List<String> command) throws IOException {
      var originals = CaseFiles.read(site.root());
      var machine = CaseFiles.machineCopy(command, site.root());
      var second = secondForm(command);
      var run = CaseFiles.run(command, site.root());
      assertEquals(machine.status(), run.status(), run::printed);
      assertEquals(machine.status(), second.status(), second::printed);
      assertEquals("", machine.err());
      assertEquals("", second.err());
      assertEquals("", run.err());
      String findings = TerminalAssertions.originalFindings(machine.out());
      String shown = TerminalAssertions.originalFindings(second.out());
      int finished = finished(second);
      checkLeftOut(findings, shown, finished);
      String count =
          finished == 0
              ? ""
              : "unchanged: " + finished + (finished == 1 ? " element\n" : " elements\n");
      var event = JSON.readTree(machine.out().lines().toList().getLast());
      String suffix = count + planOutcome(command, event);
      assertEquals(
          TerminalAssertions.expanded(shown, second.out(), originals) + suffix,
          run.out(),
          run::printed);
      return new CaseFiles.Run(run.status(), findings + suffix, run.err());
    }

    private CaseFiles.Run secondForm(List<String> command) throws IOException {
      var arguments = new ArrayList<>(List.of("--events", "2"));
      arguments.addAll(command);
      return CaseFiles.machineCopy(arguments, site.root());
    }

    private static int finished(CaseFiles.Run second) {
      return JSON.readTree(second.out().lines().toList().getLast()).path("unchanged").asInt(0);
    }

    /// The second form leaves out as many findings as it counts, and only the ones that say an
    /// element wrote nothing.
    private static void checkLeftOut(String findings, String shown, int finished) {
      var left = new ArrayList<>(findings.lines().toList());
      shown.lines().forEach(line -> assertTrue(left.remove(line), line));
      assertEquals(finished, left.size(), findings);
      for (String line : left) {
        assertTrue(line.startsWith("AE5007 nothing_written"), line);
      }
    }

    /// An existing plan keeps the original snapshot, even when the command selected a new one.
    private String planOutcome(List<String> command, JsonNode event) throws IOException {
      if (event.path("reason").asString().equals("needs_solve")) {
        return "Planning is waiting for a solve.\n";
      }
      if (!event.has("path")) return "";
      String path = event.get("path").asString();
      var manifest =
          JSON.readTree(Files.readString(site.root().resolve(path).resolve("manifest.json")));
      String snapshot = manifest.at("/info/snapshot").asString();
      String selected = command.get(command.indexOf("--snapshot") + 1);
      String reused =
          snapshot.substring("sha256:".length()).startsWith(selected)
              ? ""
              : "Reused an existing plan. Rendering and review still use its original snapshot "
                  + snapshot
                  + ".\n";
      return reused + "planned: " + path + "\n";
    }

    /// While the answer is outstanding the CLI refuses publication. The editor still checks the
    /// last settled ownership. Once the failed transaction is accounted for, the snapshot can
    /// establish that the old blocks are gone. The release must survive both judgments.
    private void checkPending(List<String> command, String snapshot) throws Exception {
      var before = CaseFiles.read(site.root());
      var refusal = checkedPlan(command);
      assertEquals(
          new CaseFiles.Run(
              1,
              "AE5003 pending at .ae-world/history/entries/r-000000000002/receipt.json: "
                  + "The ownership index is invalid: apply requires ae world settle (pending).\n",
              ""),
          refusal);
      boolean blocking = compile(snapshot);
      CaseFiles.assertSameFiles(before, CaseFiles.read(site.root()));
      assertEquals(
          new CaseFiles.Run(
              0,
              "{\"command\":\"world settle\",\"event\":\"started\"}\n{\"event\":\"finished\"}\n",
              ""),
          site.settleAsFailed(unanswered, "[]"));
      var settled = checkedPlan(command);
      assertEquals(0, settled.status(), settled::printed);
      assertEquals("", settled.err());
      var lines = settled.out().lines().toList();
      assertEquals(2, lines.size());
      assertEquals(
          "AE5007 nothing_written at bay/design.ae:1:6: bay.pier wrote nothing: nothing_written.",
          lines.getFirst());
      String prefix = "planned: .ae-world/plans/";
      assertTrue(lines.getLast().startsWith(prefix), settled::printed);
      Path plan = site.root().resolve(lines.getLast().substring("planned: ".length()));
      var manifest = JSON.readTree(Files.readString(plan.resolve("manifest.json")));
      assertFalse(manifest.path("blocking").asBoolean());
      assertFalse(Files.exists(plan.resolve("downgrades.json")));
      outcome.add("blocking " + blocking);
      recordReleases(manifest);
    }

    /// Records the cells each finding of the plan lists, which the text output leaves out.
    private void listCells(List<String> command) throws IOException {
      var arguments = new ArrayList<>(List.of("--json"));
      arguments.addAll(command);
      var run = CaseFiles.run(arguments, site.root());
      for (JsonNode found : JSON.readTree(run.out().lines().toList().getLast()).path("findings")) {
        if (found.has("cells")) {
          outcome.add(
              "cells "
                  + found.path("name").asString()
                  + " "
                  + found.path("cells")
                  + " omitted "
                  + found.path("cells_omitted").asLong(0));
        }
      }
    }

    private boolean compile(String snapshot) throws Exception {
      var inputs =
          new EditorInputs(
              Optional.of(new DigestPrefix(snapshot)),
              Optional.of(new DigestPrefix(PendingSolveSite.REGISTRY)));
      var engine = new Engine(WorldLayout.open(site.root()));
      var result = engine.compileForEditor(inputs, Map.of());
      for (var found : result.findings()) {
        outcome.add(Lines.finding(found.finding()));
      }
      return !result.blocking().findings().isEmpty();
    }

    /// Whether the plan blocks, what it releases and what it downgraded.
    private void record(Path plan) throws IOException {
      JsonNode manifest = JSON.readTree(Files.readString(plan.resolve("manifest.json")));
      outcome.add("blocking " + manifest.path("blocking").asBoolean());
      recordReleases(manifest);

      Path downgrades = plan.resolve("downgrades.json");
      if (Files.exists(downgrades)) {
        for (JsonNode entry : JSON.readTree(Files.readString(downgrades)).path("downgrades")) {
          outcome.add(
              "downgraded %s %s %s"
                  .formatted(
                      entry.path("element").asString(),
                      entry.path("code").asString(),
                      entry.path("reason").asString()));
        }
      }
    }

    private void recordReleases(JsonNode manifest) {
      var releases = new ArrayList<String>();
      manifest.path("releases").forEach(name -> releases.add(name.asString()));
      outcome.add("releases " + (releases.isEmpty() ? "none" : String.join(" ", releases)));
    }

    /// Stores a snapshot of the world's first `chunks` chunks along x and gives its hash.
    private String snapshot(long tick, long chunks, Set<Long> unread) throws IOException {
      List<BuilderSite.Placed> blocks =
          world.values().stream().filter(block -> Math.floorDiv(block.x(), 16) < chunks).toList();
      byte[] bytes = BuilderSite.SnapshotBytes.of(dimension, 64, 16, blocks, tick, unread);
      String hash = Fingerprint.of(bytes).digits();
      Files.write(site.root().resolve(".ae-world/snapshots/" + hash + ".json"), bytes);
      return hash;
    }

    /// The world owns the component lock and the assembly selects the dimension.
    private void writeSite() throws IOException {
      var components = new ArrayList<String>();
      var uses = new ArrayList<String>();
      lock.forEach((id, fingerprint) -> {
        components.add("\"" + id + "\":\"" + fingerprint + "\"");
        uses.add("\"" + id + "\"");
      });
      Files.writeString(
          site.root().resolve("world.lock"),
          "{\"components\":{" + String.join(",", components) + "},\"libraries\":{}}");
      Files.writeString(
          site.root().resolve("world.ae"),
          "world town { language = 1 format = 2 uses = [" + String.join(", ", uses) + "] }");
      Files.writeString(
          site.root().resolve("bay/assembly.ae"),
          """
          assembly bay {
            dimension = "%s"
            bounds = { min = [0, 64, 0] max = [31, 79, 15] }
          }
          """
              .formatted(dimension));
    }
  }
}
