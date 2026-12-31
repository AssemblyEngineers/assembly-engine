package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks the step of a compile that reads the kits a site names.
class SiteKitsTest {
  private static final String COMPONENT = "fixture.kits";
  private static final String LIBRARY = ".ae/libraries/" + "c".repeat(64);
  private static final String SHARED = "data/kits/shared.aekit";
  private static final String SITE_DESIGN =
      """
      site yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, 0, 0] max = [1, 1, 1] }
        uses = ["fixture.kits"]
      }
      """;
  private static final String BROKEN =
      """
      kit plain {
        version = 1
        roles = { deck = "fixture:unlisted" }
        legend = {}
      }
      """;
  private static final String SOUND =
      """
      kit plain {
        version = 1
        roles = { deck = "minecraft:stone" }
        legend = {}
      }
      """;

  @TempDir Path site;

  @Test
  void resolvesLocalKitConsumersAgainstQualifiedBoundElements() throws Exception {
    write("world.ae", "world hall { language = 1 format = 2 uses = [\"fixture.kits\"] }");
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    write(
        "bay/assembly.ae",
        """
        assembly bay {
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [1, 1, 1] }
        }
        """);
    write("bay/first.ae", "lamp first {\n  look = \"kits/shared.aekit\"\n}\n");
    write("bay/second.ae", "lamp bay.second {\n  look = \"kits/shared.aekit\"\n}\n");
    write("bay/" + SHARED, BROKEN);
    var layout = WorldLayout.open(site);
    var compiling = compiling(Planner.CompileMode.PLAN, Map.of());
    var designs = SiteDirectory.captureWithDisk(layout, List.of(), Map.of());
    var inspection =
        SiteCheck.inspect(
            layout, designs.effective(), compiling.components().kinds(), SHARED::equals, List.of());
    var read =
        SiteKits.read(
            site,
            inspection,
            Map.of(),
            compiling.stored().registry(),
            Planner.declarationsOf(compiling.components().families()),
            layout);
    assertEquals(
        List.of(
            unlisted("bay/" + SHARED),
            unreadable("bay/first.ae", 2, 10, "kits/shared.aekit"),
            unreadable("bay/second.ae", 2, 10, "kits/shared.aekit")),
        read.inspection().findings());
    var planner = new Planner(layout, "test", new ComponentRegistry.Session(), new SnapshotCache());
    var compilation =
        planner.compile(
            compiling(Planner.CompileMode.EDITOR, Map.of()),
            designs,
            SiteDirectory.captureData(layout, List.of()));
    var explanation =
        new Explainer(EditorProjection.of(compilation))
            .explain(unreadable("bay/first.ae", 2, 10, "kits/shared.aekit"));
    assertEquals(Optional.of(unlisted("bay/" + SHARED)), explanation.root());
    assertTrue(explanation.summary().contains("bay/" + SHARED), explanation.summary());
  }

  @Test
  void aKitNamedByTwoMembersIsJudgedOnceAndEachMemberIsRefused() throws Exception {
    writeTwoElements(BROKEN);

    for (Planner.CompileMode mode : Planner.CompileMode.values()) {
      var result = compile(compiling(mode, Map.of()), mode, Map.of());

      assertEquals(
          new Outcome.Refused<>(
              List.of(
                  unlisted(SHARED),
                  unreadable("first.ae", 2, 10, "kits/shared.aekit"),
                  unreadable("second.ae", 2, 10, "kits/shared.aekit"))),
          result.outcome(),
          mode.name());
      assertTrue(result.lowered().isEmpty());
    }
  }

  @Test
  void anEditorCompileJudgesTheBytesItCapturedAndNotTheFileAsItIsNow() throws Exception {
    writeTwoElements(BROKEN);
    var designs = SiteDirectory.captureWithDisk(site, List.of(), Map.of());
    var captured = SiteDirectory.captureData(site, List.of());
    Files.writeString(site.resolve(SHARED), SOUND);

    var result =
        planner().compile(compiling(Planner.CompileMode.EDITOR, Map.of()), designs, captured);

    List<Finding> findings = findings(result.outcome());
    assertTrue(findings.contains(unlisted(SHARED)), findings.toString());
  }

  @Test
  void aPlanHoldsTheKitItReadForTheStepsThatFollow() throws Exception {
    writeTwoElements(SOUND);
    var compiling = compiling(Planner.CompileMode.PLAN, Map.of());
    var designs = SiteDirectory.captureWithDisk(site, List.of(), Map.of());
    var inspection =
        SiteCheck.inspect(
            designs.effective(),
            compiling.components().kinds(),
            path -> SiteDirectory.isDataFile(site, List.of(), path));

    var read =
        SiteKits.read(
            site,
            inspection,
            Map.of(),
            compiling.stored().registry(),
            Planner.declarationsOf(compiling.components().families()));

    assertEquals(inspection, read.inspection());
    assertEquals(SOUND, new String(read.data().get(SHARED), StandardCharsets.UTF_8));
  }

  @Test
  void aCompilePlansTheBytesOfAKitThatItJudged() throws Exception {
    writeTwoElements(SOUND);
    var compiling = compiling(Planner.CompileMode.PLAN, Map.of());
    var designs = SiteDirectory.captureWithDisk(site, List.of(), Map.of());
    // A plan captures no kit, so the kit step is what reads it.
    var captured = SolvedFiles.capture(site, List.of());
    String unchanged = planId(planner().compile(compiling, designs, captured));

    var inspected = planner().inspectSources(compiling, designs, captured);
    Files.writeString(site.resolve(SHARED), BROKEN);

    assertEquals(unchanged, planId(planner().compileInspected(compiling, designs, inspected)));
  }

  @Test
  void aKitOfALockedLibraryIsNamedByThatLibrarysElement() throws Exception {
    Files.writeString(site.resolve("site.ae"), SITE_DESIGN);
    write(LIBRARY + "/porch.ae", "lamp porch {\n  look = \"kits/shared.aekit\"\n}\n");
    write(LIBRARY + "/" + SHARED, BROKEN);
    // The site has a sound kit of the same name, which the library's element does not reach.
    write(SHARED, SOUND);
    var libraries = Map.of(LIBRARY, List.of(COMPONENT));
    String kit = LIBRARY + "/" + SHARED;

    var compiling = compiling(Planner.CompileMode.EDITOR, libraries);
    var compilation = compile(compiling, Planner.CompileMode.EDITOR, libraries);

    Finding member = unreadable(LIBRARY + "/porch.ae", 2, 10, "kits/shared.aekit");
    assertEquals(List.of(unlisted(kit), member), findings(compilation.outcome()));
    EditorResult result = EditorProjection.of(compilation);
    assertEquals(
        BROKEN, new String(result.placed(kit).orElseThrow().bytes(), StandardCharsets.UTF_8));
    Explanation explanation = new Explainer(result).explain(member);
    assertEquals(Optional.of(unlisted(kit)), explanation.root());
    assertTrue(explanation.summary().contains(kit), explanation.summary());
  }

  @Test
  void theFindingsOfAKitAreExplainedWithoutReadingItAsADesign() throws Exception {
    writeTwoElements(
        """
        kit plain {
          version = "1"
          roles = {}
          legend = { d = "deck" }
          tint = 1
        }
        """);

    var mode = Planner.CompileMode.EDITOR;
    var result = EditorProjection.of(compile(compiling(mode, Map.of()), mode, Map.of()));

    var summaries =
        new Explainer(result)
            .explainAll().stream()
                .map(Explanation::summary)
                .filter(summary -> !summary.contains("names the kit"))
                .toList();
    assertEquals(
        List.of(
            "`version` holds a value of another type than it takes.",
            "`d` takes a word, which is written without quotes.",
            "`tint` is not a key the kit takes here."),
        summaries);
  }

  @Test
  void aKitBlockWhoseSidesNoPackDescribesStopsTheCompileAtItsString() throws Exception {
    writeTwoElements(SOUND.replace("minecraft:stone", "minecraft:oak_fence"));

    for (Planner.CompileMode mode : Planner.CompileMode.values()) {
      // The stored dump of the other cases lists no block with sides.
      var compiling =
          compiling(
              mode,
              Map.of(),
              "snapshot-store/snapshot-walls",
              new DigestPrefix("2e53"),
              "snapshot-store/registry-vanilla-stairs",
              new DigestPrefix("2798"));

      var result = compile(compiling, mode, Map.of());

      assertEquals(
          new Outcome.Refused<>(
              List.of(
                  new Finding.Named(
                      Code.KIT_BLOCK,
                      Cause.UNDESCRIBED_STATE,
                      new Place.Position(SHARED, 3, 20),
                      "minecraft:oak_fence"),
                  unreadable("first.ae", 2, 10, "kits/shared.aekit"),
                  unreadable("second.ae", 2, 10, "kits/shared.aekit"))),
          result.outcome(),
          mode.name());
      assertTrue(result.lowered().isEmpty());
    }
  }

  @Test
  void anEditorCompileWithNoSnapshotStillJudgesAKitBlockNoPackDescribes() throws Exception {
    // The component of the lowering fixtures, whose `reader` kind takes a kit, and no block pack.
    Path base = Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site");
    try (var files = Files.walk(base)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        Path target = site.resolve(base.relativize(file).toString());
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
    copyStoredFiles("snapshot-store/registry-vanilla-stairs", "registry");
    write(SHARED, SOUND.replace("minecraft:stone", "minecraft:oak_fence"));
    write(
        "reader.ae",
        """
        reader tablet {
          at = {
            min = [2, 0, 2]
            max = [3, 0, 2]
          }
          data = "kits/shared.aekit"
        }
        """);

    var result =
        new Engine(site)
            .compileForEditor(
                new EditorInputs(Optional.empty(), Optional.of(new DigestPrefix("2798"))),
                Map.of());

    var expected =
        new Finding.Named(
            Code.KIT_BLOCK,
            Cause.UNDESCRIBED_STATE,
            new Place.Position(SHARED, 3, 20),
            "minecraft:oak_fence");
    List<Finding> findings =
        result.findings().stream().map(EditorResult.Diagnostic::finding).toList();
    assertTrue(findings.contains(expected), findings.toString());
  }

  @Test
  void aKitFindingStandsInPlaceOfTheFindingsOfFormAndTheFindingsOfBindingHideIt() throws Exception {
    writeTwoElements(BROKEN);
    write(
        "floor.ae",
        """
        cells floor {
          box = { min = [-1, 0, 0] max = [0, 0, 0] }
          block = "minecraft:stone"
        }
        """);
    var mode = Planner.CompileMode.PLAN;

    var formed = compile(compiling(mode, Map.of()), mode, Map.of());
    write("floor.ae", "cells floor {\n  tint = 1\n}\n");
    var bound = compile(compiling(mode, Map.of()), mode, Map.of());

    assertEquals(
        List.of(Code.KIT_BLOCK, Code.DATA_FILE, Code.DATA_FILE),
        findings(formed.outcome()).stream().map(Finding::code).toList());
    List<Finding> unbound = findings(bound.outcome());
    assertTrue(
        unbound.stream().allMatch(finding -> finding.code() == Code.MEMBER), unbound.toString());
  }

  @Test
  void anOpenKitHasItsFindingsThoughNoMemberNamesItAndTheSiteStopsEarlier() throws Exception {
    write(SHARED, SOUND);
    String open = "kit plain { version = 1 }\n";
    var buffers = Map.of(SHARED, open.getBytes(StandardCharsets.UTF_8));
    var inputs = new EditorInputs(Optional.empty(), Optional.empty());

    for (String design :
        List.of("site yard {", SITE_DESIGN.replace("fixture.kits", "fixture.no"))) {
      write("site.ae", design);

      EditorResult result = planner().editor(inputs, buffers);

      assertEquals(
          List.of("legend", "roles"),
          result.kitFindings().stream()
              .map(found -> ((Finding.Named) found.finding()).name())
              .toList(),
          design);
      // What a kit no member names has refuses nothing.
      assertTrue(
          result.findings().stream()
              .noneMatch(found -> ((Place.Position) found.finding().place()).path().equals(SHARED)),
          design);
      assertEquals(
          open,
          new String(result.placed(SHARED).orElseThrow().bytes(), StandardCharsets.UTF_8),
          design);
    }
  }

  @Test
  void aMemberIsRefusedForWhatTheOpenTextOfItsKitHasAndNoLongerOnceItIsMended() throws Exception {
    var mode = Planner.CompileMode.EDITOR;
    writeTwoElements(SOUND);
    var broken =
        SiteDirectory.captureOpen(
            site, List.of(), Map.of(SHARED, BROKEN.getBytes(StandardCharsets.UTF_8)));

    var refused = planner().compile(compiling(mode, Map.of()), broken.designs(), broken.data());

    assertEquals(
        List.of(
            unlisted(SHARED),
            unreadable("first.ae", 2, 10, "kits/shared.aekit"),
            unreadable("second.ae", 2, 10, "kits/shared.aekit")),
        findings(refused.outcome()));

    write(SHARED, BROKEN);
    var mended =
        SiteDirectory.captureOpen(
            site, List.of(), Map.of(SHARED, SOUND.getBytes(StandardCharsets.UTF_8)));

    var compiled = planner().compile(compiling(mode, Map.of()), mended.designs(), mended.data());

    assertTrue(compiled.outcome() instanceof Outcome.Done<?>, compiled.outcome().toString());
  }

  @Test
  void aCompileThatStopsBeforeItReadsDataJudgesTheOpenTextOfASoundSavedKit() throws Exception {
    writeTwoElements(SOUND);
    // A component the store does not hold stops the compile before it reads any data.
    write(
        "ae.lock",
        "{\"components\": {\"fixture.kits\": \"sha256:"
            + "e".repeat(64)
            + "\"}, \"libraries\": {}}");
    String open = "kit plain { version = 1 }\n";
    var inputs = new EditorInputs(Optional.empty(), Optional.empty());

    EditorResult stopped =
        planner().editor(inputs, Map.of(SHARED, open.getBytes(StandardCharsets.UTF_8)));

    assertEquals(
        List.of(Code.LOCK_COMPONENT),
        stopped.findings().stream().map(found -> found.finding().code()).toList());
    assertEquals(
        List.of("legend", "roles"),
        stopped.kitFindings().stream()
            .map(found -> ((Finding.Named) found.finding()).name())
            .toList());
    assertEquals(
        open, new String(stopped.placed(SHARED).orElseThrow().bytes(), StandardCharsets.UTF_8));
  }

  @Test
  void anOpenKitWhoseLibraryLeftTheLockIsNoLongerJudged() throws Exception {
    write("site.ae", SITE_DESIGN);
    String kit = LIBRARY + "/" + SHARED;
    // A kit with no version, which a reader without a registry refuses too.
    String broken = "kit plain { roles = {} legend = {} }\n";
    write(kit, broken);
    write(
        "ae.lock",
        "{\"components\": {}, \"libraries\": {\"fixture.halls\": \"sha256:"
            + "c".repeat(64)
            + "\"}}");
    var buffers = Map.of(kit, broken.getBytes(StandardCharsets.UTF_8));
    var inputs = new EditorInputs(Optional.empty(), Optional.empty());
    assertEquals(1, planner().editor(inputs, buffers).kitFindings().size());

    write("ae.lock", "{\"components\": {}, \"libraries\": {}}");

    EditorResult unlocked = planner().editor(inputs, buffers);
    assertEquals(List.of(), unlocked.kitFindings());
    assertTrue(unlocked.placed(kit).isEmpty());
  }

  @Test
  void aSavedKitThatIsNotUtf8KeepsItsBytesAndItsFindingWhetherItIsOpenOrNot() throws Exception {
    writeTwoElements(SOUND);
    Files.write(site.resolve(SHARED), new byte[] {(byte) 0xff});
    var buffers = Map.of(SHARED, SOUND.getBytes(StandardCharsets.UTF_8));
    Finding encoding =
        new Finding.Plain(
            Code.SYNTAX, Cause.INVALID_ENCODING, new Place.Position(SHARED, 1, 1), "");
    var mode = Planner.CompileMode.EDITOR;

    for (Map<String, byte[]> open : List.of(Map.<String, byte[]>of(), buffers)) {
      var captured = SiteDirectory.captureOpen(site, List.of(), open);
      var compiled =
          planner().compile(compiling(mode, Map.of()), captured.designs(), captured.data());

      assertEquals(encoding, findings(compiled.outcome()).getFirst(), open.keySet().toString());
    }

    // A compile that stops before it reads any data takes the saved bytes of an open kit as well.
    write(
        "ae.lock",
        "{\"components\": {\"fixture.kits\": \"sha256:"
            + "e".repeat(64)
            + "\"}, \"libraries\": {}}");
    var selected =
        new EditorInputs(
            Optional.of(new DigestPrefix("bda5")), Optional.of(new DigestPrefix("9e13")));
    EditorResult stopped = planner().editor(selected, buffers);
    assertEquals(
        List.of(encoding),
        stopped.kitFindings().stream().map(EditorResult.Diagnostic::finding).toList());
  }

  @Test
  void aCaptureWithoutACompileReadsTheOpenTextOfAKit() throws Exception {
    writeTwoElements(SOUND);
    byte[] open = BROKEN.getBytes(StandardCharsets.UTF_8);

    var capture =
        planner()
            .capture(new EditorInputs(Optional.empty(), Optional.empty()), Map.of(SHARED, open));

    assertEquals(
        BROKEN,
        new String(capture.parsed().placed(SHARED).orElseThrow().bytes(), StandardCharsets.UTF_8));
    assertEquals(
        List.of(Optional.of(Fingerprint.of(open).digits())),
        capture.inputs().stream()
            .filter(input -> input.kind().equals("data") && input.path().equals(SHARED))
            .map(EditorResult.Input::digest)
            .toList());
  }

  private void writeTwoElements(String kit) throws IOException {
    write("site.ae", SITE_DESIGN);
    write("first.ae", "lamp first {\n  look = \"kits/shared.aekit\"\n}\n");
    write("second.ae", "lamp second {\n  look = \"kits/shared.aekit\"\n}\n");
    write(SHARED, kit);
  }

  private void write(String path, String text) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private static Finding unlisted(String kit) {
    return new Finding.Named(
        Code.KIT_BLOCK, Cause.UNLISTED_BLOCK, new Place.Position(kit, 3, 20), "fixture:unlisted");
  }

  private static Finding unreadable(String file, int line, int column, String written) {
    return new Finding.Named(
        Code.DATA_FILE, Cause.UNREADABLE_KIT, new Place.Position(file, line, column), written);
  }

  /// The id of the plan a compile made, which covers the contents of the data files it names.
  private static String planId(Planner.Compilation compilation) {
    return switch (compilation.outcome()) {
      case Outcome.Done<CompiledPlan> done -> done.value().files().planId();
      case Outcome.Refused<CompiledPlan> refused ->
          throw new AssertionError("refused: " + refused.findings());
    };
  }

  private static List<Finding> findings(Outcome<?> outcome) {
    return switch (outcome) {
      case Outcome.Refused<?> refused -> refused.findings();
      case Outcome.Done<?> done -> throw new AssertionError("not refused: " + done.value());
    };
  }

  private Planner planner() {
    return new Planner(site, Fingerprint.of(new byte[0]).text());
  }

  private Planner.Compilation compile(
      Planner.Compiling compiling, Planner.CompileMode mode, Map<String, List<String>> libraries)
      throws Exception {
    List<String> directories = List.copyOf(libraries.keySet());
    var designs = SiteDirectory.captureWithDisk(site, directories, Map.of());
    var data =
        mode == Planner.CompileMode.EDITOR
            ? SiteDirectory.captureData(site, directories)
            : SolvedFiles.capture(site, directories);
    return planner().compile(compiling, designs, data);
  }

  /// A kind with one data member, whose lowerer sets nothing, against stored inputs.
  private Planner.Compiling compiling(Planner.CompileMode mode, Map<String, List<String>> libraries)
      throws IOException {
    return compiling(
        mode,
        libraries,
        "lowering/base/site",
        new DigestPrefix("bda5"),
        "lowering/base/site",
        new DigestPrefix("9e13"));
  }

  private Planner.Compiling compiling(
      Planner.CompileMode mode,
      Map<String, List<String>> libraries,
      String snapshots,
      DigestPrefix snapshot,
      String registries,
      DigestPrefix registry)
      throws IOException {
    copyStoredFiles(snapshots, "snapshots");
    copyStoredFiles(registries, "registry");
    var stored =
        ((Outcome.Done<StoredInputs.Loaded>)
                StoredInputs.load(new SnapshotStore(site), snapshot, registry))
            .value();
    var registration =
        new Registration(
            "lamp",
            COMPONENT,
            List.of(Member.optional(new Name("look"), Member.Type.DATA_FILE)),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>());
    var components =
        new Loaded(
            List.of(registration),
            List.of(COMPONENT),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(),
            libraries,
            Optional.empty(),
            Map.of());
    Kinds kinds = components.kinds();
    assertEquals(libraries, kinds.libraries());
    return new Planner.Compiling(
        snapshot, stored, components, OptionalInt.empty(), Map.of(), mode, List.of());
  }

  /// Uses the same stored bytes as a fixture site.
  private void copyStoredFiles(String fixture, String kind) throws IOException {
    Path source = Path.of(System.getProperty("assembly.fixtureRoot"), fixture, ".ae", kind);
    Path destination = Files.createDirectories(site.resolve(".ae").resolve(kind));
    try (var files = Files.list(source)) {
      for (Path file : files.toList()) {
        Path target = destination.resolve(file.getFileName());
        if (Files.notExists(target)) Files.copy(file, target);
      }
    }
  }
}
