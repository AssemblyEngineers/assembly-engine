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
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.editor.EditorInputs;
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

  @Test
  void worldJobKeepsItsProofAndArtifactsInTheFrontLedgerDirectory() throws IOException {
    var jobs = world();
    var draft = draft("a");
    String id = SolveGuard.id(draft.result());
    Files.createDirectories(jobs.directory(id));
    Files.writeString(jobs.directory(id).resolve("solution"), "sample");
    var members = new LinkedHashMap<>(draft.result().members());
    members.remove("refused");
    members.put("files", WorkerResult.files(jobs, id, WorkerResult.Retention.LIVE));
    var served = new JsonObject(members);
    var proof = SolveReview.retain(jobs, served, draft.evidence());
    var result = SolveReview.project(SolveEvidence.listing(served, jobs), proof);
    assertEquals(proof, SolveReview.read(jobs, List.of(result)).getFirst().job().evidence());
    assertEquals(
        new JsonArray(
            List.of(
                new JsonString(".ae-world/jobs/" + id + "/bindings.json"),
                new JsonString(".ae-world/jobs/" + id + "/evidence.json"),
                new JsonString(".ae-world/jobs/" + id + "/solution"))),
        result.members().get("files"));
    assertThrows(IOException.class, () -> SolveReview.read(site, List.of(result)));
  }

  /// A single ordinary member must carry the same operation as a member with solver conditions.
  @Test
  void requiresAWorldBindingEvenForAnOrdinaryJob() throws IOException {
    var jobs = world();
    var initial = SolveReview.seal(jobs, List.of(worldDraft(jobs, "a")));
    var entries = SolveReview.read(jobs, initial);
    var current = jobs.engine().compileForEditor(EditorInputs.NONE, Map.of());
    var binding = BindingOffer.of(jobs, current, entries);
    assertThrows(IllegalArgumentException.class, () -> binding.verify(entries.getFirst().job()));
    var sealed = SolveReview.withBindings(initial, entries, binding);
    var joined = SolveReview.read(jobs, sealed).getFirst().job();
    binding.verify(joined);
    assertEquals(entries.getFirst().job().edit(), BindingOffer.ordinary(joined.edit()));
    var table = site.resolve(".ae-world/bindings/bay.json");
    Files.createDirectories(table.getParent());
    Files.writeString(table, "{}");
    assertThrows(IllegalArgumentException.class, () -> BindingOffer.of(jobs, current, entries));
    Files.delete(table);
    BindingOffer.of(jobs, current, entries).verify(joined);
  }

  @Test
  void mixedReviewBindsEveryCopyAndRefusesChangedEvidence() throws IOException {
    var jobs = world();
    var initial = SolveReview.seal(jobs, List.of(worldDraft(jobs, "a"), worldDraft(jobs, "b")));
    var entries = SolveReview.read(jobs, initial);
    var current = jobs.engine().compileForEditor(EditorInputs.NONE, Map.of());
    var binding = BindingOffer.of(jobs, current, entries);
    var sealed = SolveReview.withBindings(initial, entries, binding);
    var joined = SolveReview.read(jobs, sealed);
    for (var entry : joined) {
      binding.verify(entry.job());
      assertEquals(
          "{}", Files.readString(jobs.directory(entry.job().id()).resolve("bindings.json")));
    }
    assertThrows(
        IllegalArgumentException.class, () -> SolveReview.read(jobs, List.of(sealed.getFirst())));
    var file = jobs.directory(joined.getLast().job().id()).resolve("bindings.json");
    Files.writeString(file, "{}\n");
    assertThrows(IllegalArgumentException.class, () -> binding.verify(joined.getLast().job()));
    Files.writeString(file, "{}");
    binding.verify(joined.getLast().job());
  }

  /// Establish an empty binding inventory with no existing table.
  private JobPaths world() throws IOException {
    Files.createDirectories(site.resolve("bay"));
    Files.createDirectories(site.resolve(".ae-world"));
    Files.writeString(site.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    return JobPaths.world(WorldLayout.open(site));
  }

  /// Supply the saved precondition recorded by a world job.
  private SolveReview.Draft worldDraft(JobPaths jobs, String name) throws IOException {
    var draft = draft(name);
    Files.createDirectories(jobs.directory(SolveGuard.id(draft.result())));
    var fields = new LinkedHashMap<>(draft.evidence().members());
    fields.put("inputs", new JsonObject(Map.of("solutionBindings", JsonNull.NULL)));
    return new SolveReview.Draft(draft.result(), new JsonObject(fields));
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
