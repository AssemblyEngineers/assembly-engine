package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises accepted setting evidence through the planner and editor compile.
class SolvedSettingDefaultsTest {
  private static final String COMPONENT = "fixture.routes";
  private static final String ROUTE = "route";
  private static final String SOLVED = "solved";
  private static final String GROUP = "transport";
  private static final Name LEVEL = new Name("level");
  private static final Path ACCEPTED = Path.of("data/solved/route.solved");
  private static final long ORIGINAL = 3;
  private static final long CHANGED = 5;
  private static final DigestPrefix SNAPSHOT = new DigestPrefix("bda5");
  private static final DigestPrefix REGISTRY = new DigestPrefix("9e13");
  private static final EditorResult.SiteConstraints CONSTRAINTS =
      new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 1, 1, 1), Map.of());

  @TempDir Path site;
  private StoredInputs.Loaded stored;

  @BeforeEach
  void setUpSite() throws Exception {
    copyStoredFiles("snapshots");
    copyStoredFiles("registry");
    stored =
        ((Outcome.Done<StoredInputs.Loaded>)
                StoredInputs.load(new SnapshotStore(site), SNAPSHOT, REGISTRY))
            .value();
    Files.writeString(
        site.resolve("site.ae"),
        """
        site yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [1, 1, 1] }
          uses = ["fixture.routes"]
        }
        """);
    Files.writeString(site.resolve("route.ae"), "route route {}\n");
    Files.createDirectories(site.resolve(ACCEPTED.getParent()));
  }

  @Test
  void legacyOmissionCannotProveThatItsFallbackIsCurrent() throws Exception {
    var capture = compile(Planner.CompileMode.EDITOR, withDefault(ORIGINAL));
    accept(capture, ORIGINAL, Map.of());
    assertEquals(
        ORIGINAL,
        Engine.solvedPayload(Files.readAllBytes(site.resolve(ACCEPTED)), SOLVED).getLong());
    assertState(withDefault(CHANGED), SolveState.STALE);
    assertState(withPresentation(MemberPresentation.builder().build()), SolveState.STALE);
  }

  @Test
  void omittedSettingIsCurrentUntilItsObservedFallbackChanges() throws Exception {
    var original = withDefault(ORIGINAL);
    var capture = compile(Planner.CompileMode.EDITOR, original);
    accept(capture, ORIGINAL, observed(new JsonInteger(ORIGINAL)));

    assertState(original, SolveState.CURRENT);
    assertState(withDefault(CHANGED), SolveState.STALE);
    assertState(withPresentation(MemberPresentation.builder().build()), SolveState.STALE);
    assertState(original, SolveState.CURRENT);

    var changed = withDefault(CHANGED);
    accept(
        compile(Planner.CompileMode.EDITOR, changed), CHANGED, observed(new JsonInteger(CHANGED)));
    assertState(changed, SolveState.CURRENT);
  }

  @Test
  void aCaughtMissingDefaultAndAnUnobservedDefaultHaveDifferentEvidence() throws Exception {
    var noDefault = withPresentation(MemberPresentation.builder().build());
    var capture = compile(Planner.CompileMode.EDITOR, noDefault);
    accept(capture, 0, observed(JsonNull.NULL));
    assertState(noDefault, SolveState.CURRENT);
    assertState(withDefault(CHANGED), SolveState.STALE);

    accept(capture, 0, Map.of("settingDefaults", new JsonArray(List.of())));
    assertState(withDefault(CHANGED), SolveState.CURRENT);
  }

  @Test
  void writtenSettingShadowsTheRegisteredDefault() throws Exception {
    Files.writeString(site.resolve("settings.ae"), "settings transport { level = 3 }\n");
    var capture = compile(Planner.CompileMode.EDITOR, withDefault(ORIGINAL));
    accept(capture, ORIGINAL, Map.of());
    assertState(withDefault(CHANGED), SolveState.CURRENT);

    accept(capture, ORIGINAL, Map.of("settingDefaults", new JsonArray(List.of())));
    assertState(withDefault(CHANGED), SolveState.CURRENT);
  }

  private void assertState(Loaded components, SolveState expected) throws Exception {
    var planned = compile(Planner.CompileMode.PLAN, components);
    List<Finding> planFindings =
        switch (planned.outcome()) {
          case Outcome.Done<CompiledPlan>(var compiled) -> compiled.findings();
          case Outcome.Refused<CompiledPlan>(var refused) -> refused;
        };
    var findings =
        planFindings.stream()
            .filter(finding -> finding.code() == Code.SOLVED_DATA)
            .map(finding -> finding.cause())
            .toList();
    var edited = compile(Planner.CompileMode.EDITOR, components);
    assertAll(
        () ->
            assertEquals(
                expected == SolveState.STALE,
                planned.outcome() instanceof Outcome.Refused<CompiledPlan>,
                "planning refused"),
        () ->
            assertEquals(
                expected == SolveState.STALE ? List.of(Cause.STALE) : List.of(),
                findings,
                "planning findings"),
        () ->
            assertEquals(Map.of(ROUTE, Map.of(SOLVED, expected)), edited.solved(), "editor facts"));
  }

  private Planner.Compilation compile(Planner.CompileMode mode, Loaded components)
      throws Exception {
    var inputs =
        new Planner.Compiling(
            SNAPSHOT, stored, components, OptionalInt.empty(), Map.of(), mode, List.of());
    return new Planner(site, Fingerprint.of(new byte[0]).text())
        .compile(
            inputs,
            SiteDirectory.captureWithDisk(site, List.of(), Map.of()),
            SiteDirectory.captureData(site, List.of()));
  }

  private void accept(Planner.Compilation capture, long level, Map<String, JsonValue> observations)
      throws IOException {
    var at = new Place.Position("route.ae", 1, 7);
    var target =
        new EditorResult.Element(
            ROUTE, ROUTE, COMPONENT, at, at, at, at, Optional.empty(), Optional.empty());
    var binding =
        new EditorResult.SolvedBinding(
            capture.metadata().orElseThrow(),
            List.of(COMPONENT),
            CONSTRAINTS,
            List.of(target),
            capture.settings());
    byte[] context =
        Engine.solvedContext(
            binding,
            ROUTE,
            SOLVED,
            new JsonObject(observations),
            EditorResult.ProtectionsRead.ASKED);
    Files.write(
        site.resolve(ACCEPTED),
        Engine.solvedEnvelope(context, ByteBuffer.allocate(Long.BYTES).putLong(level).array()));
  }

  private static Map<String, JsonValue> observed(JsonValue value) {
    return Map.of(
        "settingDefaults",
        new JsonArray(
            List.of(
                new JsonArray(
                    List.of(new JsonString(COMPONENT), new JsonString(LEVEL.text()), value)))));
  }

  private static Loaded withDefault(long level) {
    return withPresentation(MemberPresentation.builder().defaultValue(level).build());
  }

  private static Loaded withPresentation(MemberPresentation facts) {
    var member = Member.optional(LEVEL, Member.Type.INTEGER);
    var presentation =
        new MemberPresentation.Kind(
            List.of(new MemberPresentation.Declaration(member, facts, List.of())), List.of());
    var group = new SettingsDeclaration(new Name(GROUP), List.of(member), presentation);
    var solved = new Name(SOLVED);
    var registration =
        new Registration(
            ROUTE,
            COMPONENT,
            List.of(Member.solvedDataFile(solved)),
            List.of(),
            List.of(),
            new Lowers.Forms(element -> {
              if (element.has(solved)) element.dataFile(solved);
              return List.of();
            }),
            new TreeMap<>());
    return new Loaded(
        List.of(registration),
        List.of(COMPONENT),
        List.of(),
        Conditions.NONE,
        List.of(),
        List.of(),
        Map.of(),
        Map.of(COMPONENT, group),
        Map.of(),
        Optional.empty(),
        Map.of());
  }

  private void copyStoredFiles(String kind) throws IOException {
    Path source =
        Path.of(System.getProperty("assembly.fixtureRoot"), "lowering/base/site/.ae", kind);
    Path destination = Files.createDirectories(site.resolve(".ae").resolve(kind));
    try (var files = Files.list(source)) {
      for (Path file : files.toList()) {
        Files.copy(file, destination.resolve(file.getFileName()));
      }
    }
  }
}
