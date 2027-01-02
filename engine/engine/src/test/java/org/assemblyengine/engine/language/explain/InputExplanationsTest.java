package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;

/// The advice for an unreadable lock, a refused class scan, a component's invalid descriptor, a
/// library that cannot be used and a member that names no kit.
class InputExplanationsTest {
  private static final EditorResult.Status NOTHING_RAN =
      new EditorResult.Status(
          new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());

  @Test
  void invalidMembersInAComponentJarPointToItsDescriptorRules() {
    var finding =
        new Finding.Named(
            Code.LOCK_COMPONENT,
            Cause.INVALID_MEMBERS,
            new Place.WholeFile(".ae/components/" + "0".repeat(64) + ".jar"),
            "fixture.pulses");

    Explanation explanation = explain(finding);

    assertEquals(finding, explanation.finding());
    assertEquals(Explanation.Category.COMPONENT, explanation.category());
    assertTrue(explanation.steps().getFirst().text().contains("Fix `component.json`"));
    assertTrue(explanation.steps().getFirst().text().contains("`authoring` and `studio`"));
    assertTrue(explanation.references().contains("contracts/schemas/component.schema.json"));
  }

  @Test
  void aClassScanRefusalKeepsTheFindingReferenceAndAdvice() {
    var place = new Place.WholeFile(".ae/components/" + "0".repeat(64) + ".jar");
    String component = "fixture.pulses";
    var withoutReason =
        new Finding.Named(Code.LOCK_COMPONENT, Cause.UNLISTED_MEMBER, place, component);
    var finding =
        new Finding.Named(
            Code.LOCK_COMPONENT,
            Cause.UNLISTED_MEMBER,
            place,
            component,
            FindingCells.NONE,
            "unlisted_member in \"fixture.pulses.Entry\": \"java.lang.String.charAt:(I)C\"");

    Explanation original = explain(withoutReason);
    Explanation explanation = explain(finding);

    assertEquals(
        "The component fixture.pulses cannot be loaded: unlisted member: "
            + "unlisted member in \"fixture.pulses.Entry\": \"java.lang.String.charAt:(I)C\"",
        explanation.summary());
    assertEquals(Explanation.Category.COMPONENT, explanation.category());
    assertEquals(original.steps(), explanation.steps());
    assertEquals(original.details(), explanation.details());
    assertEquals(List.of("contracts/findings.json#AE8006"), explanation.references());
  }

  @Test
  void anUnmetRequirementKeepsTheSummaryAndTheLockReference() {
    Explanation explanation = explain(unmetRequirement());

    assertEquals(
        "The component example.widgets cannot be loaded: unknown requirement: it requires"
            + " example.gears, which the world does not lock, so add that component first",
        explanation.summary());
    assertEquals(Explanation.Category.COMPONENT, explanation.category());
    assertEquals(
        List.of("contracts/schemas/lock.schema.json", "contracts/findings.json#AE8006"),
        explanation.references());
  }

  @Test
  void anUnmetRequirementSaysToAddWhatIsMissing() {
    assertEquals(
        "Add each component that this one requires and the world does not lock, with `ae component"
            + " add`, then this one. A component that requires itself needs a fixed build from its"
            + " author.",
        explain(unmetRequirement()).steps().getFirst().text());
  }

  private static Finding unmetRequirement() {
    return Finding.Named.unmetRequirement(
        new Place.WholeFile(".ae/components/" + "0".repeat(64) + ".jar"),
        "example.widgets",
        "it requires example.gears, which the world does not lock, so add that component first");
  }

  @Test
  void invalidMembersInAeLockKeepTheLockAdvice() {
    var finding =
        new Finding.Plain(Code.LOCK_FILE, Cause.INVALID_MEMBERS, new Place.WholeFile("ae.lock"));

    Explanation explanation = explain(finding);

    assertEquals(finding, explanation.finding());
    assertEquals(Explanation.Category.ENVIRONMENT, explanation.category());
    assertEquals(
        "Fix `world.lock` so it is a JSON object of `components` and `libraries`.",
        explanation.steps().getFirst().text());
    assertTrue(explanation.references().contains("contracts/schemas/lock.schema.json"));
    assertTrue(
        explanation.references().stream()
            .noneMatch(reference -> reference.equals("contracts/schemas/component.schema.json")));
  }

  // A library is a directory named by its digest, so none of its causes has a jar to replace or a
  // lock to rewrite as JSON, and a change to its files is not kept by changing the digest alone.
  @Test
  void theAdviceForALibraryIsAboutItsDirectory() {
    Map<Cause, String> advice =
        Map.of(
            Cause.MISSING, "First remove any file, link or other entry",
            Cause.FINGERPRINT_MISMATCH, "Put back the exact files",
            Cause.NOT_A_FILE, "Remove the symbolic link",
            Cause.NO_LIBRARY_FILE, "Give the library a `library.json`",
            Cause.NOT_A_VALUE, "Give the library a `library.json`",
            Cause.INVALID_MEMBERS, "Give the library a `library.json`",
            Cause.NOT_LOCKED, "Lock each component its `library.json` lists");

    assertEquals(Set.copyOf(Code.LOCK_LIBRARY.causes()), advice.keySet());
    advice.forEach((cause, expected) -> {
      Explanation explanation = explain(library(cause));

      assertEquals(Explanation.Category.ENVIRONMENT, explanation.category(), cause.text());
      String first = explanation.steps().getFirst().text();
      assertTrue(first.contains(expected), cause.text() + ": " + first);
    });
  }

  // Without the version a newer one of the index is chosen, which the lock refuses, and an edited
  // copy beside the component's library has elements of the same names unless they are renamed.
  @Test
  void theAdviceThatRestoresALibraryNamesItsComponentAndItsVersion() {
    for (Cause cause : List.of(Cause.MISSING, Cause.FINGERPRINT_MISMATCH)) {
      String first = explain(library(cause)).steps().getFirst().text();

      assertTrue(
          first.contains("`ae component add fixture.pulses --distribution <file> --version"),
          first);
    }

    var steps = explain(library(Cause.FINGERPRINT_MISMATCH)).steps();
    assertTrue(steps.get(1).text().contains("give its elements other names"), steps.toString());
  }

  private static Finding library(Cause cause) {
    return new Finding.Named(
        Code.LOCK_LIBRARY,
        cause,
        new Place.WholeFile(".ae/libraries/" + "0".repeat(64)),
        "fixture.pulses");
  }

  @Test
  void aPathThatNamesNoKitIsToldWhatAKitFileIsCalled() {
    var finding =
        new Finding.Named(
            Code.DATA_FILE, Cause.NOT_A_KIT, new Place.Position("kits.ae", 2, 9), "kits/notes.txt");

    Explanation explanation = explain(finding);

    assertEquals(
        "`kits/notes.txt` is not a kit. This member names a kit, a file under `data/` whose name"
            + " ends in `.aekit`.",
        explanation.summary());
    assertEquals(
        "Name a kit file, whose name ends in `.aekit`.", explanation.steps().getFirst().text());
  }

  @Test
  void aPartOfALevelThatIsNotLoadedSaysWhichLevelsAre() {
    String reason = "It needs authoring API 0.3.0, and this ae loads 0.2.0 to 0.2.9.";

    Explanation explanation = explain(part(Cause.UNSUPPORTED_API, reason));

    assertTrue(explanation.summary().contains(reason), explanation::summary);
    assertTrue(explanation.steps().getFirst().text().startsWith("Update `ae`"));
  }

  @Test
  void aPartThatThrewWhileItLoadedSaysWhatItThrewAndThatNoDesignEditHelps() {
    String reason = "Loading it threw java.lang.NoSuchMethodError.";

    Explanation explanation = explain(part(Cause.INVALID_ENTRY, reason));

    assertTrue(explanation.summary().contains(reason), explanation::summary);
    assertTrue(
        explanation.steps().getFirst().text().contains("No change to a design file"),
        explanation.steps().getFirst()::text);
  }

  private static Finding part(Cause cause, String reason) {
    return new Finding.Named(
        Code.AUTHORING_PART,
        cause,
        new Place.WholeFile(".ae-world/components/" + "0".repeat(64) + ".jar"),
        "fixture.pulses",
        FindingCells.NONE,
        reason);
  }

  private static Explanation explain(Finding finding) {
    var result =
        new EditorResult(
            List.of(),
            Map.of(),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            NOTHING_RAN);

    return new Explainer(result).explain(finding);
  }
}
