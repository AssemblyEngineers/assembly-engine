package org.assemblyengine.lsp;

import static org.assemblyengine.lsp.MemberPresentationFixture.array;
import static org.assemblyengine.lsp.MemberPresentationFixture.object;
import static org.assemblyengine.lsp.MemberPresentationFixture.read;
import static org.assemblyengine.lsp.MemberPresentationFixture.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.MemberPresentationCases;
import org.assemblyengine.engine.MemberPresentationCases.Owner;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs each presentation fixture through locked registration, editor compilation and LSP replies.
class MemberPresentationConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path BASE = MemberPresentationCases.base();
  private static final String PRESENTATION = "fixture.presentation";
  private static final String SHADOW = "fixture.shadow";
  private static final String TERRAIN = "fixture.terrain";
  private static final SourcePositions.Encoding ENCODING = SourcePositions.Encoding.UTF32;
  private static final Duration COMPILE_TIMEOUT = Duration.ofSeconds(20);
  private static final JsonObject NO_LIBRARIES = new JsonObject(Map.of());

  /// Cases whose expected observations include the language server's actual replies.
  private enum Case {
    CHECKPOINT("checkpoint"),
    COMPLETION("completion"),
    CONDITION_INSPECTOR("condition-inspector"),
    EDITOR("editor"),
    FOOTPRINT("footprint"),
    KERNEL("kernel"),
    UNBOUND("unbound"),
    WIRE("wire");

    private final String directory;

    Case(String directory) {
      this.directory = directory;
    }
  }

  @TempDir static Path scratch;

  @TestFactory
  Stream<DynamicTest> memberPresentationCases() throws IOException {
    List<Path> directories = MemberPresentationCases.discover(Owner.LSP);

    var jars = MemberPresentationFixture.compile(BASE, scratch.resolve("components"));
    return directories.stream()
        .map(directory -> {
          String name = directory.getFileName().toString();
          var fixture =
              Arrays.stream(Case.values())
                  .filter(candidate -> candidate.directory.equals(name))
                  .findFirst()
                  .orElseThrow(() -> new AssertionError("No LSP replay for " + name));
          return dynamicTest(name, () -> replay(fixture, directory, jars));
        });
  }

  private static void replay(Case fixture, Path directory, Map<String, byte[]> jars)
      throws Exception {
    Path site = Files.createDirectory(scratch.resolve(fixture.directory));
    JsonObject input = object(read(directory.resolve("input.json")));
    JsonValue expected = read(directory.resolve("expected.json"));
    switch (fixture) {
      case CHECKPOINT -> checkpoint(site, directory, input, object(expected), jars);
      case COMPLETION -> completion(site, directory, input, object(expected));
      case CONDITION_INSPECTOR -> terrain(fixture, site, input, expected, jars);
      case FOOTPRINT -> {
        terrain(fixture, site, input, expected, jars);
        PositionsFootprintReplay.verify(site, directory.resolve("positions.json"));
      }
      case EDITOR -> editor(site, input, expected, jars);
      case KERNEL, UNBOUND, WIRE -> wire(fixture, directory, site, input, expected, jars);
    }
  }

  private static void wire(
      Case fixture,
      Path directory,
      Path site,
      JsonObject input,
      JsonValue expected,
      Map<String, byte[]> jars)
      throws Exception {
    Files.copy(BASE.resolve("site.ae"), site.resolve("site.ae"));
    MemberPresentationFixture.lock(site, jars, List.of(PRESENTATION), NO_LIBRARIES);
    Path design =
        fixture == Case.WIRE ? BASE.resolve("profiles.ae") : directory.resolve("design.ae");
    Design document = Design.copy(design, site);
    EditorInputs inputs = fixture == Case.KERNEL ? loweringInputs(site) : EditorInputs.NONE;

    Workspace.View view = compile(site, inputs);
    if (fixture == Case.UNBOUND) {
      assertTrue(view.bound().isEmpty(), "the first binding must fail");
      assertTrue(
          result(view).findings().stream()
              .map(EditorResult.Diagnostic::finding)
              .anyMatch(finding -> names(finding, "AE2003", "unknown", "not_declared")),
          () -> "missing binding finding: " + result(view).findings());
    } else if (fixture == Case.KERNEL) {
      var finding = object(input, "finding");
      assertTrue(
          result(view).findings().stream()
              .map(EditorResult.Diagnostic::finding)
              .anyMatch(diagnostic ->
                  names(diagnostic, text(finding, "code"), text(finding, "cause"), "post")),
          () -> "missing lowering finding: " + result(view).findings());
    } else {
      assertClean(view);
    }

    var actual = new ArrayList<JsonValue>();
    for (String name : elements(input)) {
      var reply = members(view, document, name);
      if (fixture == Case.UNBOUND) {
        var error = assertInstanceOf(LspSession.Failure.class, reply);
        assertTrue(error.data().isEmpty());
        var reported =
            new JsonObject(
                Map.of(
                    "code",
                    new JsonInteger(error.code()),
                    "message",
                    new JsonString(error.message())));
        actual.add(new JsonObject(Map.of("error", reported)));
      } else {
        JsonObject memberReply = success(reply);
        assertIdentity(view, memberReply);
        actual.add(without(memberReply, "snapshot"));
      }
    }
    var goldens = assertInstanceOf(JsonArray.class, expected);
    var comparable =
        fixture == Case.UNBOUND
            ? goldens
            : new JsonArray(
                goldens.elements().stream()
                    .<JsonValue>map(value -> without(object(value), "snapshot"))
                    .toList());
    assertEquals(comparable, new JsonArray(actual));
  }

  private static boolean names(Finding finding, String code, String cause, String name) {
    return finding instanceof Finding.Named named
        && named.code().text().equals(code)
        && named.cause().text().equals(cause)
        && named.name().equals(name);
  }

  /// A missing host is checked by real lowering, which requires both stored world inputs.
  private static EditorInputs loweringInputs(Path site) throws IOException {
    Path store = FIXTURES.resolve("lowering/base/site/.ae");
    var snapshot = copyStored(store, site, "snapshots");
    var registry = copyStored(store, site, "registry");
    return new EditorInputs(Optional.of(snapshot), Optional.of(registry));
  }

  private static DigestPrefix copyStored(Path source, Path site, String kind) throws IOException {
    Path directory = Files.createDirectories(site.resolve(".ae").resolve(kind));
    try (var entries = Files.list(source.resolve(kind))) {
      var files = entries.filter(Files::isRegularFile).toList();
      assertEquals(1, files.size(), "number of stored inputs in " + kind);
      Path name = files.getFirst().getFileName();
      Files.copy(files.getFirst(), directory.resolve(name));
      return new DigestPrefix(name.toString().replaceFirst("\\.json$", ""));
    }
  }

  private static void terrain(
      Case fixture, Path site, JsonObject input, JsonValue expected, Map<String, byte[]> jars)
      throws Exception {
    Files.copy(BASE.resolve("terrain-site.ae"), site.resolve("site.ae"));
    MemberPresentationFixture.lock(site, jars, List.of(TERRAIN), NO_LIBRARIES);
    Design design = Design.copy(BASE.resolve("terrain.ae"), site);
    Workspace.View before = compile(site, EditorInputs.NONE);
    assertClean(before);

    var replies = new LinkedHashMap<String, JsonObject>();
    for (String name : elements(input)) {
      JsonObject reply = success(members(before, design, name));
      assertIdentity(before, reply);
      replies.put(name, reply);
    }
    var actual =
        switch (fixture) {
          case CONDITION_INSPECTOR -> MemberPresentationObservations.conditions(replies);
          case FOOTPRINT -> MemberPresentationObservations.footprints(replies, input);
          case CHECKPOINT, COMPLETION, EDITOR, KERNEL, UNBOUND, WIRE ->
              throw new IllegalArgumentException(fixture.name());
        };
    assertEquals(expected, actual);

    if (fixture == Case.CONDITION_INSPECTOR) {
      Workspace.View replacement = restartAfterInvalidEdit(site, before);
      for (var entry : replies.entrySet()) {
        assertRetainedReply(replacement, design, entry.getKey(), entry.getValue());
      }
    }
  }

  private static void checkpoint(
      Path site, Path fixture, JsonObject input, JsonObject expected, Map<String, byte[]> jars)
      throws Exception {
    Files.copy(fixture.resolve("site.ae"), site.resolve("site.ae"));
    Path profiles = BASE.resolve("profiles.ae");
    String library =
        MemberPresentationFixture.installLibrary(site, fixture.resolve("library.json"), profiles);
    var libraries = new JsonObject(Map.of("fixture.library", new JsonString(library)));
    MemberPresentationFixture.lock(site, jars, List.of(PRESENTATION, SHADOW), libraries);
    String libraryPath = ".ae/libraries/" + new Fingerprint(library).digits() + "/profiles.ae";
    var libraryDesign = new Design(libraryPath, Files.readString(profiles));
    String name = text(input, "element");

    Workspace.View before = compile(site, EditorInputs.NONE);
    assertClean(before);
    JsonObject initial = success(members(before, libraryDesign, name));
    assertIdentity(before, initial);

    Path siteOnly = Files.createDirectory(site.resolveSibling("checkpoint-site-selection"));
    Files.copy(fixture.resolve("site.ae"), siteOnly.resolve("site.ae"));
    MemberPresentationFixture.lock(siteOnly, jars, List.of(PRESENTATION, SHADOW), NO_LIBRARIES);
    Design siteDesign = Design.copy(profiles, siteOnly);
    Workspace.View live = compile(siteOnly, EditorInputs.NONE);
    assertClean(live);
    JsonObject siteSelection = success(members(live, siteDesign, name));
    assertIdentity(live, siteSelection);
    assertNotEquals(text(initial, "snapshot"), text(siteSelection, "snapshot"));

    Workspace.View replacement = restartAfterInvalidEdit(site, before);
    JsonObject restored = assertRetainedReply(replacement, libraryDesign, name, initial);
    assertEquals(without(object(expected, "initial"), "snapshot"), selection(initial));
    assertEquals(without(object(expected, "siteSelection"), "snapshot"), selection(siteSelection));
    assertEquals(without(object(expected, "replacement"), "snapshot"), selection(restored));
  }

  private static JsonObject selection(JsonObject reply) {
    return new JsonObject(
        Map.of(
            "component", object(reply, "element").members().get("component"),
            "heightLabel",
                MemberPresentationObservations.member(reply, "height").members().get("label")));
  }

  /// Starts a replacement workspace with the persisted capture, not newly loaded declarations.
  private static Workspace.View restartAfterInvalidEdit(Path site, Workspace.View before)
      throws Exception {
    BoundSnapshot saved = before.bound().orElseThrow();
    byte[] bytes = CanonicalJson.write(CheckpointCodec.write(saved));
    var accepted = assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.readValue(bytes));
    BoundSnapshot restored = CheckpointCodec.read(accepted.value());
    assertEquals(saved.id(), restored.id());
    var seed =
        new Workspace.Seed(
            saved.compile().orElseThrow(),
            Optional.of(restored),
            Optional.empty(),
            Map.of(),
            Set.of(),
            Optional.empty());

    Files.writeString(site.resolve("site.ae"), "site presentation {\n");
    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newSingleThreadExecutor();
        var workspace = workspace(site, EditorInputs.NONE, new Workspace.Threads(timer, workers))) {
      workspace.restore(new Restart(seed, Set.of()));
      Workspace.View replacement = start(workspace);
      assertFalse(result(replacement).findings().isEmpty(), "replacement unexpectedly rebound");
      return replacement;
    }
  }

  private static JsonObject assertRetainedReply(
      Workspace.View replacement, Design design, String name, JsonObject initial) {
    String identity = text(initial, "snapshot");
    var position = design.position(design.element(name));
    var query = new QueryParameters.Members(design.path(), position, Optional.of(identity));
    JsonObject restored = success(SnapshotRequests.members(replacement, ENCODING, query));
    assertIdentity(replacement, restored);
    assertEquals(JsonBoolean.FALSE, initial.members().get("stale"));
    assertEquals(JsonBoolean.TRUE, restored.members().get("stale"));
    assertEquals(without(initial, "stale"), without(restored, "stale"));
    return restored;
  }

  private static void completion(Path site, Path directory, JsonObject input, JsonObject expected)
      throws Exception {
    var jars = MemberPresentationFixture.compile(directory, scratch.resolve("pulse-components"));
    Files.copy(directory.resolve("site.ae"), site.resolve("site.ae"));
    MemberPresentationFixture.lock(site, jars, List.of("fixture.pulses"), NO_LIBRARIES);
    var design = Design.copy(directory.resolve("design.ae"), site);
    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newSingleThreadExecutor();
        var workspace = workspace(site, EditorInputs.NONE, new Workspace.Threads(timer, workers))) {
      Workspace.View view = start(workspace);
      assertClean(view);
      new MemberPresentationEditor(workspace, result(view), design)
          .checkCompletions(input, expected);
    }
  }

  private static void editor(
      Path site, JsonObject input, JsonValue expected, Map<String, byte[]> jars) throws Exception {
    Files.copy(BASE.resolve("site.ae"), site.resolve("site.ae"));
    MemberPresentationFixture.lock(site, jars, List.of(PRESENTATION), NO_LIBRARIES);
    // A cursor at a closing brace or right after a value is not in the blank block body.
    String source = Files.readString(BASE.resolve("profiles.ae")).replace("\n}", "\n  \n}");
    Path file = Files.writeString(site.resolve("profiles.ae"), source);
    var design = new Design(file.getFileName().toString(), source);

    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newSingleThreadExecutor();
        var workspace = workspace(site, EditorInputs.NONE, new Workspace.Threads(timer, workers))) {
      Workspace.View view = start(workspace);
      assertClean(view);
      assertEquals(
          expected, new MemberPresentationEditor(workspace, result(view), design).observe(input));
    }
  }

  private static Workspace.View compile(Path site, EditorInputs inputs) throws Exception {
    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newSingleThreadExecutor();
        var workspace = workspace(site, inputs, new Workspace.Threads(timer, workers))) {
      return start(workspace);
    }
  }

  private static EditorWorkspace workspace(
      Path site, EditorInputs inputs, Workspace.Threads threads) {
    var context = EditorContext.start(inputs);
    var config =
        new EditorWorkspace.Config(
            site,
            context,
            ENCODING,
            _ -> {},
            threads,
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    return new EditorWorkspace(config);
  }

  private static Workspace.View start(EditorWorkspace workspace) throws Exception {
    workspace.start();
    return workspace.currentView().get(COMPILE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
  }

  private static void assertClean(Workspace.View view) {
    assertEquals(List.of(), result(view).findings());
    assertTrue(view.bound().isPresent(), "the compile did not retain a checkpoint");
  }

  private static EditorResult result(Workspace.View view) {
    return assertInstanceOf(Workspace.Ready.class, view.stage()).result().result();
  }

  private static LspSession.Reply members(Workspace.View view, Design design, String name) {
    var query =
        new QueryParameters.Members(
            design.path(), design.position(design.element(name)), Optional.empty());
    return SnapshotRequests.members(view, ENCODING, query);
  }

  /// The fixture's symbolic snapshot is not the runtime hash of the real inputs.
  private static void assertIdentity(Workspace.View view, JsonObject reply) {
    String id = text(reply, "snapshot");
    assertTrue(id.matches("[0-9a-f]{64}"), "invalid checkpoint identity: " + id);
    assertEquals(view.bound().orElseThrow().id(), id);
  }

  static JsonObject success(LspSession.Reply reply) {
    return object(assertInstanceOf(LspSession.Success.class, reply, reply::toString).value());
  }

  private static JsonObject without(JsonObject value, String key) {
    var members = new LinkedHashMap<>(value.members());
    var removed = members.remove(key);
    assertTrue(removed != null, "missing " + key);
    return new JsonObject(members);
  }

  private static List<String> elements(JsonObject input) {
    var names = array(input, "elements").stream().map(MemberPresentationFixture::string).toList();
    assertFalse(names.isEmpty(), "no fixture element requests");
    return names;
  }

  /// The fixture source supplies request positions independently of the returned checkpoint.
  record Design(String path, String source) {
    static Design copy(Path fixture, Path site) throws IOException {
      Path file = Files.copy(fixture, site.resolve(fixture.getFileName()));
      return new Design(file.getFileName().toString(), Files.readString(file));
    }

    int element(String name) {
      var header = Pattern.compile("(?m)^[a-z_]+\\s+" + Pattern.quote(name) + "\\s*\\{");
      var match = header.matcher(source);
      assertTrue(match.find(), "no source element " + name);
      return match.start();
    }

    SourcePositions.Position position(int offset) {
      return new SourcePositions(source, ENCODING).atOffset(offset).orElseThrow();
    }
  }
}
