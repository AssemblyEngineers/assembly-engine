package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.engine.language.LocalNameKinds;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the registration cases of the local names fixtures, those with a `kinds.txt` and no design
/// file: each kind and group of a case is registered in a [Recorder] and the refusals are compared
/// with the `findings.txt` of the case.
class LocalNamesRegistrationConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "local-names");

  @TestFactory
  Stream<DynamicTest> everyRegistrationCase() throws IOException {
    List<Path> cases = registrationCases();
    assertFalse(cases.isEmpty(), "the local names fixtures hold no registration case");

    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  @Test
  void aPartKindDeclaresNamesAsAnElementKindDoes() throws IOException {
    var declared = LocalNameKinds.read(FIXTURES.resolve("base/kinds.txt"));
    var recorder = new Recorder("fixture");

    recorder.partKind(
        new PartKind(new Name("fitting"), declared.kinds().get("structure_type"), _ -> Map.of()));

    assertEquals(List.of(), List.copyOf(recorder.refused()));
  }

  @Test
  void aPartKindThatRefersToAScopeNothingDefinesIsRefused() {
    var scope = new Name("guide");
    var recorder = new Recorder("fixture");

    recorder.partKind(
        new PartKind(
            new Name("fitting"),
            List.of(
                Member.refersToName(new Name("main"), scope),
                Member.openName(new Name("other"), scope)),
            _ -> Map.of()));

    assertEquals(
        List.of("undefined_scope fitting"),
        recorder.refused().stream()
            .map(refusal -> refusal.cause().text() + " " + refusal.kind())
            .toList());
  }

  @Test
  void anUndefinedScopeIsRefusedBeforeADefaultIsChecked() {
    var count = new Member(new Name("count"), Member.Type.INTEGER);
    var main = Member.refersToName(new Name("main"), new Name("guide"));
    var word = MemberPresentation.builder().defaultValue("north").build();
    var presentation =
        new MemberPresentation.Kind(List.of(count.withPresentation(word)), List.of());

    // The default is one the kind would be refused for without the reference.
    assertEquals(
        List.of("invalid_member_default route.count"), refusals(presentation, List.of(count)));
    assertEquals(List.of("undefined_scope route"), refusals(presentation, List.of(count, main)));
  }

  /// What a recorder refuses of one element kind, once registration ends.
  private static List<String> refusals(MemberPresentation.Kind presentation, List<Member> members) {
    var recorder = new Recorder("fixture");
    recorder.elementKind(
        new ElementKind(new Name("route"), members, List.of(), List.of(), _ -> List.of())
            .withPresentation(presentation));
    recorder.close();
    return recorder.refused().stream()
        .map(refusal -> refusal.cause().text() + " " + refusal.kind())
        .toList();
  }

  private static List<Path> registrationCases() throws IOException {
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      return entries
          .filter(Files::isDirectory)
          .filter(directory -> Files.exists(directory.resolve("kinds.txt")))
          .filter(directory -> !directory.getFileName().toString().equals("base"))
          .sorted()
          .toList();
    }
  }

  private static void run(Path directory) throws IOException {
    var declared = LocalNameKinds.read(directory.resolve("kinds.txt"));
    var recorder = new Recorder("fixture");
    declared
        .groups()
        .forEach(
            (name, members) -> recorder.settings(new SettingsDeclaration(new Name(name), members)));
    declared
        .kinds()
        .forEach((name, members) ->
            recorder.elementKind(
                new ElementKind(
                    new Name(name),
                    members,
                    declared.features().getOrDefault(name, List.of()),
                    List.of(),
                    _ -> List.of())));

    List<String> actual =
        recorder.refused().stream()
            .map(refusal ->
                refusal.code().text() + " " + refusal.cause().text() + " " + refusal.kind())
            .toList();
    Path findings = directory.resolve("findings.txt");
    List<String> expected =
        Files.exists(findings) ? Files.readAllLines(findings, StandardCharsets.UTF_8) : List.of();
    assertEquals(expected, actual);

    // A kind with no refusal is registered.
    declared
        .kinds()
        .keySet()
        .forEach(name -> {
          boolean refused = actual.stream().anyMatch(line -> line.endsWith(" " + name));
          assertEquals(!refused, recorder.accepted().containsKey(name), name);
        });
  }
}
