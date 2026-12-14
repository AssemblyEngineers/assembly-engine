package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.engine.plan.SettingsCases;
import org.assemblyengine.engine.plan.SettingsCases.Component;
import org.assemblyengine.engine.plan.SettingsCases.Group;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the registration cases of the settings fixtures, those with a `kinds.txt` and no design
/// file, through the engine's registry: each component of a case registers its kinds, then its
/// groups in the order its `kinds.txt` writes them, in a [Recorder], and the refusals of all the
/// components are compared with the `findings.txt` of the case, in the order of code, cause and
/// name.
class SettingsRegistrationConformanceTest {
  @TestFactory
  Stream<DynamicTest> everyRegistrationCase() throws IOException {
    List<Path> cases = registrationCases();
    assertFalse(cases.isEmpty(), "the settings fixtures hold no registration case");

    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static List<Path> registrationCases() throws IOException {
    return SettingsCases.all().stream()
        .filter(directory -> !Files.exists(directory.resolve("design.ae")))
        .toList();
  }

  private static void run(Path directory) throws IOException {
    var refused = new ArrayList<Recorder.Refusal>();
    for (Component component : SettingsCases.components(directory)) {
      var recorder = new Recorder(component.segment());
      for (SettingsCases.Kind kind : component.kinds()) {
        recorder.elementKind(new ElementKind(new Name(kind.name())));
      }
      for (Group group : component.groups()) {
        recorder.settings(group.declaration());
      }
      refused.addAll(recorder.refused());

      // The first group of a component is registered unless the registry refused it.
      boolean refusedFirst =
          component.groups().stream()
              .findFirst()
              .map(first ->
                  recorder.refused().stream()
                      .anyMatch(refusal ->
                          refusal.kind().equals(first.name())
                              && refusal.cause()
                                  != org.assemblyengine.engine.core.Cause.DUPLICATE_GROUP))
              .orElse(false);
      assertEquals(
          !component.groups().isEmpty() && !refusedFirst,
          recorder.group().isPresent(),
          component.id());
    }

    refused.sort(Recorder.Refusal.ORDER);
    List<String> actual =
        refused.stream()
            .map(refusal ->
                refusal.code().text() + " " + refusal.cause().text() + " " + refusal.kind())
            .distinct()
            .toList();
    assertEquals(SettingsCases.lines(directory, "findings.txt"), actual);
  }
}
