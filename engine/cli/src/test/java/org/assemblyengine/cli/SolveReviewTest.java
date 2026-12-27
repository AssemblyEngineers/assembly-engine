package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The review is tested at the artifact boundary before the checks that compile the site.
class SolveReviewTest {
  @TempDir Path site;

  /// Each member retains the whole set's membership, even if only the last used a condition.
  @Test
  void refusesARecomputedSubsetAndChangedReviewMetadata() throws IOException {
    var first = draft("a");
    var second = draft("b");
    var results = SolveReview.seal(site, List.of(first, second));
    var entries = SolveReview.read(site, results);
    assertEquals(2, entries.size());
    var only =
        SolveReview.project(
            SolveEvidence.listing(first.result()), entries.getFirst().job().evidence());
    assertThrows(IllegalArgumentException.class, () -> SolveReview.read(site, List.of(only)));
    assertThrows(IllegalArgumentException.class, () -> SolveReview.read(site, results.reversed()));
    var changed = new LinkedHashMap<>(results.getFirst().members());
    changed.put("report", new JsonObject(Map.of("summary", new JsonString("different"))));
    var edited = List.of(new JsonObject(changed), results.getLast());
    assertThrows(IllegalArgumentException.class, () -> SolveReview.read(site, edited));
    assertEquals(entries, SolveReview.read(site, results));
  }

  /// An evidence read takes the same no-follow path as a solver's staged files.
  @Test
  void refusesMissingOrLinkedProofAndEvenAnExtraNewline() throws IOException {
    var results = SolveReview.seal(site, List.of(draft("a")));
    var evidence = site.resolve(".ae/jobs").resolve("a".repeat(64)).resolve("evidence.json");
    var bytes = Files.readAllBytes(evidence);
    Files.writeString(evidence, new String(bytes, java.nio.charset.StandardCharsets.UTF_8) + "\n");
    assertThrows(IllegalArgumentException.class, () -> SolveReview.read(site, results));
    Files.delete(evidence);
    assertThrows(IOException.class, () -> SolveReview.read(site, results));
    var other = Files.write(site.resolve("other"), bytes);
    Files.createSymbolicLink(evidence, other);
    assertThrows(IOException.class, () -> SolveReview.read(site, results));
  }

  /// A served result can be projected again with the same evidence.
  @Test
  void aSingleServedJobProjectsItsGuardAtTake() throws IOException {
    var draft = draft("a");
    var members = new LinkedHashMap<>(draft.result().members());
    members.remove("refused");
    var served = new JsonObject(members);
    var proof = SolveReview.retain(site, served, draft.evidence());
    var result = SolveReview.project(SolveEvidence.listing(served), proof);
    var entries = SolveReview.read(site, List.of(result));
    assertEquals(proof, entries.getFirst().job().evidence());
  }

  /// A minimal result for the grouping operation, with no actual solve.
  private SolveReview.Draft draft(String name) throws IOException {
    String id = name.repeat(64);
    Files.createDirectories(site.resolve(".ae/jobs").resolve(id));
    var change = new JsonObject(Map.of("kind", new JsonString("solvedFile")));
    var edit = new JsonObject(Map.of("documentChanges", new JsonArray(List.of(change))));
    var result =
        new JsonObject(
            Map.of(
                "job", new JsonString(id),
                "report", new JsonObject(Map.of()),
                "outcome", new JsonString("done"),
                "refused", JsonNull.NULL,
                "edit", edit,
                "files", new JsonArray(List.of())));
    var acceptance = new LinkedHashMap<String, JsonValue>();
    acceptance.put("element", new JsonString(name));
    if (name.equals("b")) acceptance.put("links", new JsonObject(Map.of()));
    var evidence =
        new JsonObject(
            Map.of(
                "acceptance", new JsonObject(acceptance),
                "inputs", new JsonObject(Map.of()),
                "after", new JsonObject(Map.of())));
    return new SolveReview.Draft(result, evidence);
  }
}
