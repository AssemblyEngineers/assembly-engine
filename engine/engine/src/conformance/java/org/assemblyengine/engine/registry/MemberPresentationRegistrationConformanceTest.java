package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.engine.MemberPresentationCases;
import org.assemblyengine.engine.MemberPresentationCases.Owner;
import org.assemblyengine.engine.schema.Tree;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Compares each attempted registration's first refusal with its catalog code, cause and subject.
class MemberPresentationRegistrationConformanceTest {
  @TestFactory
  Stream<DynamicTest> everyRegistrationCase() throws IOException {
    var catalog =
        MemberPresentationFixtures.read(MemberPresentationFixtures.base("components.json"));
    var tests = new ArrayList<DynamicTest>();
    for (Path directory : MemberPresentationCases.discover(Owner.REGISTRATION)) {
      collect(directory, catalog, tests);
    }
    return tests.stream();
  }

  @Test
  void aWholeNumberDefaultDoesNotHideTheNextInvalidChoice(@TempDir Path scratch)
      throws IOException {
    var catalog =
        MemberPresentationFixtures.read(MemberPresentationFixtures.base("components.json"));
    Path attempt = scratch.resolve("input.json");
    Files.writeString(
        attempt,
        """
        {"members":[{"name":"grade","facts":{"default":"2"}},
                    {"name":"mode","facts":{"default":"Hold"}}]}
        """);

    compare(
        catalog,
        MemberPresentationFixtures.read(attempt),
        "AE8014 invalid_member_default fixture.presentation.jar profile.mode");
  }

  private static void collect(Path directory, Tree catalog, List<DynamicTest> tests)
      throws IOException {
    String name = directory.getFileName().toString();
    var inputs = MemberPresentationFixtures.read(directory.resolve("input.json")).array();
    var findings = Files.readAllLines(directory.resolve("findings.txt"));
    assertFalse(inputs.isEmpty(), name + " has no registration attempts");
    assertEquals(inputs.size(), findings.size(), name + " needs one finding per attempt");

    for (int i = 0; i < inputs.size(); i++) {
      Tree input = inputs.get(i);
      String expected = findings.get(i);
      tests.add(
          dynamicTest(
              name + "/" + input.member("id").string(), () -> compare(catalog, input, expected)));
    }
  }

  private static void compare(Tree catalog, Tree input, String expected) {
    var attempt = MemberPresentationFixtures.attempt(catalog, input);
    var recorder =
        attempt.register(_ -> {
          throw new AssertionError("registration must not run the lowerer");
        });
    List<String> actual =
        recorder.refused().stream()
            .map(refusal ->
                refusal.code().text()
                    + " "
                    + refusal.cause().text()
                    + " "
                    + attempt.component()
                    + ".jar "
                    + refusal.kind())
            .toList();

    assertEquals(List.of(expected), actual);
    assertTrue(recorder.accepted().isEmpty(), "an invalid kind was registered");
  }
}
