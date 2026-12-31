package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.StaleOrder;
import org.assemblyengine.serve.JobLedger;

/// Replays the same conditions before a guarded offer and again at acceptance. The caller supplies
/// the exclusion that keeps its checked site and buffers in place through commit.
final class SolveAcceptance {
  private SolveAcceptance() {}

  /// Checks every job against the state immediately before it, and its own answer against the state
  /// immediately after it. Only creation assertions must also hold on the final site.
  static Fingerprint check(Path site, EditorInputs inputs, SolveReviewRequest request)
      throws IOException {
    return Engine.sharingPhysicalReplay(() -> replay(site, inputs, request));
  }

  /// Each staged compile still reads the site and compares each saved answer against its inputs.
  private static Fingerprint replay(Path site, EditorInputs inputs, SolveReviewRequest request)
      throws IOException {
    var entries = SolveReview.read(site, request.offers());
    var changes = new SolveChanges(site, inputs, request.open());
    var current = changes.compile();
    SolveAdmission.check(current);
    for (var entry : entries) {
      current = checkJob(site, entry, changes, current);
      SolveAdmission.check(current);
    }
    var finalBinding = Engine.guardedBinding(current);
    boolean guarded = false;
    for (var entry : entries) {
      if (entry.evidence().acceptance().members().get("links") instanceof JsonObject links) {
        DesignLinks.checkFinal(links, finalBinding);
      }
      if (SolveGuard.required(entry.evidence().acceptance())) guarded = true;
    }
    if (!guarded) throw new IllegalArgumentException("no guarded condition in the review");
    Engine.verifyGuardedComponents(site, current);
    return SolveGuard.claimed(request.offers().getFirst());
  }

  /// Validates the projection of the captured edit, including the exact answer it saves. A later
  /// job may legitimately put this answer out of date, so this check happens here.
  private static EditorResult checkJob(
      Path site, SolveReview.Entry entry, SolveChanges changes, EditorResult before)
      throws IOException {
    var evidence = entry.evidence();
    String target = WorkerResult.text(evidence.acceptance(), "element");
    try {
      var links = evidence.acceptance().members().get("links");
      var original = Engine.guardedBinding(before);
      var protections = evidence.acceptance().members().get("protectionsForNewElement");
      if (protections != null
          && !protections.equals(Engine.newElementProtectionRows(original.constraints()))) {
        throw new IllegalArgumentException("changed protections for a new element");
      }
      if (evidence.acceptance().members().get("proposed") instanceof JsonObject projected) {
        WorkerProposed.check(site, before, target, projected, changes.openTexts());
      }
      if (links instanceof JsonObject conditions) DesignLinks.checkBefore(conditions, original);
      CurrentCheck.verify(before, original, target, evidence.acceptance());
      SolveInputsProof.check(before, evidence);
      if (evidence.acceptance().members().get("ownership") instanceof JsonObject ownership) {
        Engine.verifyOwnership(site, original, target, ownership, before.sources());
      }
      changes.stage(entry, before, original);
      var after = changes.compile();
      var edited = Engine.guardedBinding(after);
      if (!evidence.after().members().isEmpty()) {
        var loop = StaleOrder.loopReason(original, edited);
        if (loop.isPresent()) throw new IllegalArgumentException(loop.orElseThrow());
      }
      var deferred = evidence.acceptance().members().get("deferred");
      if (deferred != null) {
        CurrentCheck.verifyDeferred(before, after, deferred);
      }
      if (links instanceof JsonObject conditions) {
        DesignLinks.check(conditions, original, edited);
      }
      var members = SolveChanges.element(after, target).solved();
      for (var file : WorkerResult.members(evidence.acceptance())) {
        String member = WorkerResult.text(file, "member");
        if (members.get(member) != EditorResult.SolveState.CURRENT) {
          throw new IllegalArgumentException(
              "the proposed " + member + " no longer matches its inputs");
        }
      }
      return after;
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException(
          "solve " + target + " again. " + invalid.getMessage(), invalid);
    } catch (NoSuchElementException | IllegalStateException invalid) {
      throw new IllegalArgumentException("solve " + target + " again. Incomplete capture", invalid);
    }
  }

  /// No result is persisted or sent to a client until all checks succeed.
  static List<JsonObject> offer(Path site, EditorInputs inputs, List<SolveReview.Draft> drafts)
      throws IOException {
    var results = SolveReview.seal(site, drafts);
    check(site, inputs, new SolveReviewRequest(results, Map.of()));
    return results;
  }

  /// If a condition fails after staging, replace the last job with a failure report only. The
  /// command still owns its directory and any earlier jobs under the same ledger.
  static JsonObject failed(Path site, JobLedger ledger, String id, String reason)
      throws IOException {
    ledger.remove(id);
    var directory = Files.createDirectory(site.resolve(".ae/jobs").resolve(id));
    var result =
        new JsonObject(
            Map.of(
                "job",
                new JsonString(id),
                "outcome",
                new JsonString("failed"),
                "files",
                new JsonArray(List.of()),
                "report",
                JobReport.wire(new JobEnd.Failed(reason)),
                "edit",
                JsonNull.NULL,
                "refused",
                JsonNull.NULL));
    StandaloneWorker.retain(directory, result);
    return result;
  }
}
