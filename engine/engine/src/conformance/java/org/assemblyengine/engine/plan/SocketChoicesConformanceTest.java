package org.assemblyengine.engine.plan;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fixture.sockets.choices.DefaultNote;
import fixture.sockets.choices.Note;
import fixture.sockets.first.First;
import fixture.sockets.second.Second;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.language.MemberPrinter;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.SocketSite;
import org.assemblyengine.engine.store.RegistryFiles;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Bind against real component archives and refresh the captured declarations after a lock change.
class SocketChoicesConformanceTest {
  private static final String SITE = """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0,0,0] max = [9,9,9] }
        uses = ["sample.notes"]
      }
      """;
  private static final List<String> OWNER = List.of("sample.music");
  private static final Place.Position START = new Place.Position("design.ae", 1, 1);
  @TempDir Path root;

  @Test
  void theSameWrittenWordSurvivesAnEarlierOfferAndIsRejectedAfterRemoval() throws Exception {
    var design = fixture("design.ae");
    var one = load(true, false);
    var both = load(true, true);
    var other = load(false, true);
    var empty = load(false, false);
    assertEquals(List.of(), inspect(one, design));
    assertEquals(List.of(), inspect(both, design));
    assertEquals(List.of("a_1"), completions(one));
    assertEquals(List.of("a2", "a_1"), completions(both));
    assertEquals(List.of("a2"), completions(other));
    assertEquals(List.of(), completions(empty));
    unavailable(other, design, "a_1", "a2", "sample.second");
    unavailable(empty, design, "a_1", "No component offers a word yet");
    unavailable(both, fixture("unsupported.ae"), "missing", "sample.first", "sample.second");
    unavailable(both, "settings music { tone = missing }", "missing", "sample.first");
    unavailable(both, "note one { tone = a_1 rows = [{ voice = missing }] }",
        "missing", "sample.second");
  }

  @Test
  void editedWordsMustComeFromTheCurrentBatchInEitherDirection() throws Exception {
    var both = load(true, true);
    var original = fixture("design.ae");
    var changed = assertInstanceOf(MemberEdit.Edited.class, edit(both, original, "a2")).block();
    assertEquals(List.of(), inspect(both, changed));
    var restored = assertInstanceOf(MemberEdit.Edited.class, edit(both, changed, "a_1")).block();
    assertEquals(List.of(), inspect(both, restored));
    assertInstanceOf(MemberEdit.InvalidValue.class, edit(load(true, false), original, "a2"));
    assertInstanceOf(MemberEdit.InvalidValue.class, edit(load(false, false), original, "a_1"));
  }

  @Test
  void aDefaultRequiresAnOfferedWordAndADirectDependencyOnItsProvider() throws Exception {
    var missing = assertInstanceOf(Outcome.Refused.class, register(DefaultNote.class, OWNER, false, false));
    var unrelated = assertInstanceOf(Outcome.Refused.class, register(DefaultNote.class, OWNER, true, false));
    assertTrue(missing.findings().getFirst().message().contains("a_1"));
    assertTrue(unrelated.findings().getFirst().message().contains("sample.first"));
    assertInstanceOf(Outcome.Done.class,
        register(DefaultNote.class, List.of("sample.music", "sample.first"), true, false));
  }

  @Test
  void theSavedContextKeepsOnlyTheSocketIdentityAndTheEffectiveSetting() throws Exception {
    var before = binding(load(true, false));
    var after = binding(load(true, true));
    byte[] context = SolvedContext.of(before, "one", "solution");
    assertArrayEquals(context, SolvedContext.of(after, "one", "solution"));
    String saved = new String(context, UTF_8);
    assertTrue(saved.contains("\"owner\":\"sample.music\""));
    assertTrue(saved.contains("\"a_1\""));
    assertFalse(saved.contains("sample.first"));
    var envelope = SolvedData.read(SolvedData.write(context, new byte[] {1})).orElseThrow();
    assertTrue(SolvedContext.matches(after, "one", "solution", envelope));
  }

  private static EditorResult.SolvedBinding binding(Loaded loaded) {
    var value = new EditorResult.Value(new JsonString("a_1"), START, START);
    var members = Map.of("tone", value);
    var element = new EditorResult.Element("one", "note", "sample.notes", START, START, START,
        START, Optional.empty(), Optional.empty(), members);
    var setting = new EditorResult.Setting("music", "sample.notes", START, START, members);
    var constraints = new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 9, 9, 9), Map.of());
    return new EditorResult.SolvedBinding(metadata(loaded), List.of("sample.notes"), constraints,
        List.of(element), List.of(setting), _ -> new byte[32], Map.of(), Set.of("one"), _ -> new byte[32]);
  }

  private static MemberEdit edit(Loaded loaded, String design, String word) {
    var kind = metadata(loaded).kinds().stream().filter(item -> item.name().equals("note"))
        .findFirst().orElseThrow();
    var declarations = Map.of("tone", MemberEdit.Declaration.of(kind, "tone"));
    return MemberPrinter.proposal("design.ae", design.getBytes(UTF_8), START, declarations,
        Map.of("tone", word), List.of(), Map.of(), Map.of());
  }

  private static List<String> completions(Loaded loaded) {
    String design = "note one { tone = ";
    var sources = Map.of("site.ae", new EditorResult.Source(SITE.getBytes(UTF_8)),
        "design.ae", new EditorResult.Source(design.getBytes(UTF_8)));
    var status = new EditorResult.Status(new EditorResult.Stored.Unselected(),
        new EditorResult.Stored.Unselected(), List.of());
    var result = new EditorResult(List.of(), sources, List.of(), Optional.empty(),
        Optional.of(metadata(loaded)), Optional.empty(), status);
    var answers = new EditorQueries(result).completion("design.ae", design.length());
    var kind = metadata(loaded).kinds().stream().filter(item -> item.name().equals("note"))
        .findFirst().orElseThrow();
    var socket = SocketFacts.from(kind.presentation().member("tone").facts()).orElseThrow();
    for (var answer : answers) {
      var provider = socket.providers().get(new Name(answer.label()));
      assertTrue(answer.info().orElseThrow().description().orElseThrow().contains(provider));
    }
    return answers.stream().map(EditorQuery.Completion::label).toList();
  }

  private static EditorResult.Metadata metadata(Loaded loaded) {
    return EditorProjection.metadata(loaded, List.of());
  }

  private static void unavailable(Loaded loaded, String design, String word, String... details) {
    var finding = inspect(loaded, design).stream().filter(item -> item.code().text().equals("AE2500"))
        .findFirst().orElseThrow();
    assertEquals(design.indexOf(word) + 1, assertInstanceOf(Place.Position.class, finding.place()).column());
    assertTrue(finding.message().contains(word));
    assertTrue(finding.message().contains("sample.music"));
    assertTrue(finding.message().contains("tone"));
    for (var detail : details) assertTrue(finding.message().contains(detail), finding.message());
  }

  private static List<Finding> inspect(Loaded loaded, String design) {
    var files = Map.of("site.ae", SITE.getBytes(UTF_8), "design.ae", design.getBytes(UTF_8));
    return SiteCheck.inspect(files, loaded.kinds(), _ -> false).findings();
  }

  private static String fixture(String file) throws IOException {
    return Files.readString(Path.of(System.getProperty("assembly.fixtureRoot"), "socket-choices", file));
  }

  private Loaded load(boolean first, boolean second) throws Exception {
    var result = register(Note.class, OWNER, first, second);
    return (Loaded) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
  }

  private Outcome<Loaded> register(Class<?> entry, List<String> requires, boolean first, boolean second)
      throws Exception {
    var site = new SocketSite(RegistryFiles.original(root));
    site.music();
    site.addAtLevel("0.5.41", "sample.notes", entry, requires, List.of());
    if (first) site.add("sample.first", First.class, OWNER, List.of());
    if (second) site.add("sample.second", Second.class, OWNER, List.of());
    site.lock();
    return ComponentRegistry.load(root);
  }
}
