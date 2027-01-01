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
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.StaleOrder;
import org.assemblyengine.serve.JobLedger;

/// Replays the same conditions before a guarded offer and again at acceptance. The caller supplies
/// the exclusion that keeps its checked site and buffers in place through commit.
final class SolveAcceptance {
  static final ScopedValue<Runnable> BEFORE_FINAL_CHECK = ScopedValue.newInstance();
  static final ScopedValue<Runnable> COMPONENT_CHECK = ScopedValue.newInstance();

  private SolveAcceptance() {}

  /// Checks every job against the state immediately before it, and its own answer against the state
  /// immediately after it. Only creation assertions must also hold on the final site.
  static Fingerprint check(Path site, EditorInputs inputs, SolveReviewRequest request)
      throws IOException {
    return check(JobPaths.original(site.toRealPath()), inputs, request);
  }

  /// Verify all operations against the selected root without writing the overlay.
  static Fingerprint check(JobPaths jobs, EditorInputs inputs, SolveReviewRequest request)
      throws IOException {
    var layout = jobs.layout();
    if (layout != null && layout.features().contains(WorldFormat.PUBLISHED_VALUES)) {
      return Engine.sharingPhysicalReplay(
          () -> Engine.recheckingOwnership(() -> approve(jobs, inputs, request)));
    }
    return Engine.sharingPhysicalReplay(() -> approve(jobs, inputs, request));
  }

  /// Keep the capture through the final disk and artifact checks, including the binding table.
  private static Fingerprint approve(JobPaths jobs, EditorInputs inputs, SolveReviewRequest request)
      throws IOException {
    var entries = SolveReview.read(jobs, request.offers());
    var changes = new SolveChanges(jobs, inputs, request.open());
    var result = replay(jobs, changes, entries);
    var layout = jobs.layout();
    if (layout != null) {
      boolean published = layout.features().contains(WorldFormat.PUBLISHED_VALUES);
      if (published && BEFORE_FINAL_CHECK.isBound()) BEFORE_FINAL_CHECK.get().run();
      var binding = BindingOffer.of(jobs, result, entries);
      for (var entry : entries) binding.verify(entry.job());
      if (published) {
        changes.verifyInputs(layout, entries);
        if (!entries.equals(SolveReview.read(jobs, request.offers()))) {
          throw new IllegalArgumentException("changed solve review during acceptance");
        }
      }
    }
    verifyComponents(jobs, result);
    return SolveGuard.claimed(request.offers().getFirst());
  }

  /// Each staged compile still reads the site and compares each saved answer against its inputs.
  private static EditorResult replay(
      JobPaths jobs, SolveChanges changes, List<SolveReview.Entry> entries) throws IOException {
    var layout = jobs.layout();
    if (layout != null && !WorldLayout.open(jobs.root()).features().equals(layout.features())) {
      throw new IllegalArgumentException("The required world features changed during review");
    }
    var current = changes.compile();
    // A binding-table guard also covers ordinary served offers. Only a continuing condition or
    // a batch requires whole-site admission. Every job still replays its exact captured problem.
    boolean guarded =
        entries.stream().anyMatch(entry -> SolveGuard.required(entry.evidence().acceptance()));
    boolean whole = guarded || entries.size() > 1;
    if (whole) SolveAdmission.check(current);
    for (var entry : entries) {
      current = checkJob(jobs, entry, changes, current, entries.size());
      if (whole) SolveAdmission.check(current);
    }
    var finalBinding = binding(current, entries.getFirst());
    checkPublishedValues(jobs, current, entries);
    for (var entry : entries) {
      if (entry.evidence().acceptance().members().get("links") instanceof JsonObject links) {
        DesignLinks.checkFinal(links, finalBinding);
      }
    }
    if (!guarded && jobs.layout() == null)
      throw new IllegalArgumentException("no guarded condition in the review");
    return current;
  }

  /// Count the live check even when the review already holds the matching fingerprints.
  private static void verifyComponents(JobPaths jobs, EditorResult result) throws IOException {
    if (COMPONENT_CHECK.isBound()) COMPONENT_CHECK.get().run();
    if (jobs.layout() == null) Engine.verifyGuardedComponents(jobs.root(), result);
    else Engine.verifyGuardedComponents(jobs.layout(), result);
  }

  /// Facts identify the element in the world, while the extension's saved answers use local names.
  private static EditorResult.SolvedBinding binding(EditorResult result, SolveReview.Entry entry)
      throws IOException {
    String owner = WorkerResult.text(entry.evidence().acceptance(), "element");
    return WorkerBinding.localBinding(Engine.guardedBinding(result), owner);
  }

  /// Validates the projection of the captured edit, including the exact answer it saves. A later
  /// job may legitimately put this answer out of date, so this check happens here.
  private static EditorResult checkJob(
      JobPaths jobs, SolveReview.Entry entry, SolveChanges changes, EditorResult before, int count)
      throws IOException {
    var evidence = entry.evidence();
    String target = WorkerResult.text(evidence.acceptance(), "element");
    try {
      var links = evidence.acceptance().members().get("links");
      var original = binding(before, entry);
      var protections = evidence.acceptance().members().get("protectionsForNewElement");
      if (protections != null
          && !protections.equals(Engine.newElementProtectionRows(original.constraints()))) {
        throw new IllegalArgumentException("changed protections for a new element");
      }
      if (evidence.acceptance().members().get("proposed") instanceof JsonObject projected) {
        WorkerProposed.check(jobs.root(), before, target, projected, changes.openTexts());
      }
      if (links instanceof JsonObject conditions) DesignLinks.checkBefore(conditions, original);
      CurrentCheck.verify(before, original, target, evidence.acceptance());
      SolveInputsProof.check(before, evidence);
      if (evidence.acceptance().members().get("ownership") instanceof JsonObject ownership) {
        var layout = jobs.layout();
        if (layout == null)
          Engine.verifyOwnership(jobs.root(), original, target, ownership, before.sources());
        else
          Engine.verifyOwnership(
              layout, original, layout.scope().local(target), ownership, before.sources());
      }
      changes.stage(entry, before, original);
      var after = changes.compile();
      if (evidence.acceptance().members().containsKey("publishedValues")) {
        ValueOrder.checkEdit(before, after, evidence.acceptance());
      }
      var edited = binding(after, entry);
      if (!evidence.after().members().isEmpty()) {
        var loop = StaleOrder.loopReason(original, edited);
        if (loop.isPresent()) throw new IllegalArgumentException(loop.orElseThrow());
      }
      var deferred = evidence.acceptance().members().get("deferred");
      if (deferred != null) {
        CurrentCheck.verifyDeferred(before, after, evidence.acceptance());
      }
      if (links instanceof JsonObject conditions) {
        DesignLinks.check(conditions, original, edited);
      }
      checkMembers(jobs, before, after, edited, evidence.acceptance(), count);
      return after;
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException(
          "solve " + target + " again. " + invalid.getMessage(), invalid);
    } catch (NoSuchElementException | IllegalStateException invalid) {
      throw new IllegalArgumentException("solve " + target + " again. Incomplete capture", invalid);
    }
  }

  /// A later job can invalidate a source used in an earlier proposal. Check the final binding.
  private static void checkPublishedValues(
      JobPaths jobs, EditorResult result, List<SolveReview.Entry> entries) throws IOException {
    var layout = jobs.layout();
    if (layout == null || !layout.features().contains(WorldFormat.PUBLISHED_VALUES)) return;
    var loops = ValueOrder.of(jobs, result).loops();
    if (!loops.isEmpty()) {
      throw new IllegalArgumentException("AE8029 cycle " + String.join(", ", loops.getFirst()));
    }
    for (var entry : entries) {
      var facts = entry.evidence().acceptance();
      if (!facts.members().containsKey("publishedValues")) continue;
      String target = WorkerResult.text(facts, "element");
      var element = SolveChanges.element(result, target);
      for (var file : WorkerResult.members(facts)) {
        String member = WorkerResult.text(file, "member");
        if (element.solved().get(member) != EditorResult.SolveState.CURRENT) {
          throw new IllegalArgumentException(target + " has changed published value inputs");
        }
      }
    }
  }

  /// Check every submitted member against the edited capture.
  private static void checkMembers(
      JobPaths jobs,
      EditorResult before,
      EditorResult after,
      EditorResult.SolvedBinding binding,
      JsonObject facts,
      int count) {
    String target = WorkerResult.text(facts, "element");
    var members = SolveChanges.element(after, target).solved();
    var proposed = WorkerResult.members(facts);
    for (var file : proposed) {
      String member = WorkerResult.text(file, "member");
      if (members.get(member) != EditorResult.SolveState.CURRENT
          && !ordinaryPending(jobs, facts, before, after, binding, member, count)) {
        throw new IllegalArgumentException(
            "the proposed " + member + " no longer matches its inputs");
      }
    }
  }

  /// An omitted sibling or an unchanged lowerer refusal can leave a valid submitted member pending.
  /// The envelope still has to match the edited capture, and the pending verdict stays visible.
  private static boolean ordinaryPending(
      JobPaths jobs,
      JsonObject facts,
      EditorResult before,
      EditorResult after,
      EditorResult.SolvedBinding binding,
      String member,
      int count) {
    String target = WorkerResult.text(facts, "element");
    var members = SolveChanges.element(after, target).solved();
    if (jobs.layout() == null
        || SolveGuard.required(facts)
        || members.get(member) != EditorResult.SolveState.STALE
        || members.containsValue(EditorResult.SolveState.INVALID)) return false;
    if (WorkerResult.members(facts).size() >= members.size()
        && (count != 1 || !unchangedPending(before, after, target, member))) return false;
    var capture = after.bound().orElseThrow().authoring().orElseThrow();
    String destination =
        WorkerBinding.visibleData(target, WorkerResult.destination(target, member));
    var source = capture.data().get(destination);
    return source != null
        && Engine.ordinaryMemberMatches(
            source.bytes(), binding, WorkerBinding.local(target), member);
  }

  /// A single ordinary proposal may retain the same stale finding, with no new blocker.
  private static boolean unchangedPending(
      EditorResult before, EditorResult after, String target, String member) {
    if (SolveChanges.element(before, target).solved().get(member) != EditorResult.SolveState.STALE)
      return false;
    var original = before.blocking().findings();
    var projected = after.blocking().findings();
    return original.containsAll(projected)
        && projected.stream()
            .anyMatch(finding ->
                finding instanceof Finding.Named named
                    && named.code() == Code.SOLVED_DATA
                    && named.cause() == Cause.STALE
                    && named.name().equals(target));
  }

  /// No result is persisted or sent to a client until all checks succeed.
  static List<JsonObject> offer(Path site, EditorInputs inputs, List<SolveReview.Draft> drafts)
      throws IOException {
    return offer(JobPaths.original(site.toRealPath()), inputs, drafts);
  }

  /// Use the front's ledger for the complete evidence set.
  static List<JsonObject> offer(JobPaths jobs, EditorInputs inputs, List<SolveReview.Draft> drafts)
      throws IOException {
    var results = SolveReview.seal(jobs, drafts);
    return prepare(jobs, inputs, new SolveReviewRequest(results, Map.of()));
  }

  /// Derive and stage one table from the checked final overlay, then seal the complete offer.
  static List<JsonObject> prepare(JobPaths jobs, EditorInputs inputs, SolveReviewRequest request)
      throws IOException {
    return Engine.sharingPhysicalReplay(() -> prepareReview(jobs, inputs, request));
  }

  /// Seal the offer inside the capture that checked its proposed binding.
  private static List<JsonObject> prepareReview(
      JobPaths jobs, EditorInputs inputs, SolveReviewRequest request) throws IOException {
    var entries = SolveReview.read(jobs, request.offers());
    var result = replay(jobs, new SolveChanges(jobs, inputs, request.open()), entries);
    verifyComponents(jobs, result);
    if (jobs.layout() == null) return request.offers();
    var binding = BindingOffer.of(jobs, result, entries);
    return SolveReview.withBindings(request.offers(), entries, binding);
  }

  /// If a condition fails after staging, replace the last job with a failure report only. The
  /// command still owns its directory and any earlier jobs under the same ledger.
  static JsonObject failed(Path site, JobLedger ledger, String id, String reason)
      throws IOException {
    return failed(JobPaths.original(site), ledger, id, reason);
  }

  /// Replace the failed result only inside the owner ledger's namespace.
  static JsonObject failed(JobPaths jobs, JobLedger ledger, String id, String reason)
      throws IOException {
    ledger.remove(id);
    var directory = Files.createDirectory(jobs.directory(id));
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
