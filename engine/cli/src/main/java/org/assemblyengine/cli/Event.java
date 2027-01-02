package org.assemblyengine.cli;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.command.BuildCheck;
import org.assemblyengine.engine.command.ChunkGaps;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.command.ConversionOutcome;
import org.assemblyengine.engine.command.ConversionPreview;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.command.FormatMode;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.KitHeights;
import org.assemblyengine.engine.command.PruneRequest;
import org.assemblyengine.engine.command.Pruned;
import org.assemblyengine.engine.command.Queried;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.ScenePruned;
import org.assemblyengine.engine.command.ServerInfo;
import org.assemblyengine.engine.command.SharedPlanReport;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.layout.WorldView;

/// One event of a command's stream: started, progress, then exactly one of finished, refused or
/// failed; a sandbox apply's warnings come between the start and the rest. An event carries no
/// clock reading, duration, memory reading, host name or process id, and progress fires at work
/// counts.
///
/// The records are grouped by the command that emits them, in the order the commands appear in
/// [EventJson]: `ae fmt`, `fix`, `fetch`, `prune snapshots`, `prune scene`, `plan`, `apply`,
/// `rollback`, `check`, `index`, `render`, `assets build`, `info`, `query`, `receipt note`,
/// `explain`, `component add` and `component remove`, then the view of `ae render` that finished
/// without an image, the refusal and the failure.
sealed interface Event {
  /// A conversion preview, confirmation or recovery returns one complete canonical object.
  ///
  /// @param refusal what refused the operation as a whole, for the log, since the result can quote
  ///   a design
  record WorldConversion(
      JsonObject result, int createdFiles, long stagingBytes, Optional<WorldView.Invalid> refusal)
      implements Event {
    WorldConversion(ConversionOutcome outcome) {
      this(outcome.result(), 0, 0, outcome.refusal());
    }

    WorldConversion(ConversionPreview preview) {
      this(preview.result(), preview.createdFiles(), preview.stagingBytes(), preview.refusal());
    }

    /// Space is a local observation outside the canonical preview.
    boolean insufficientSpace() {
      return result.members().get("free_bytes") instanceof JsonInteger free
          && free.value() < stagingBytes;
    }

    /// Text includes local checks in its decision. JSON reports the Engine's status alone.
    boolean refused(Rendering rendering) {
      if (new JsonString("refused").equals(result.members().get("status"))) return true;
      if (rendering == Rendering.TEXT && insufficientSpace()) return true;
      return !refusals().isEmpty();
    }

    /// The refusals a preview lists, each with its path and its reason.
    List<JsonValue> refusals() {
      return result.members().get("preview") instanceof JsonObject preview
              && preview.members().get("refusals") instanceof JsonArray refusals
          ? refusals.elements()
          : List.of();
    }
  }

  /// The world settlement checks only recorded operations.
  record SettleStarted() implements Event {}

  /// Every recorded operation has settled.
  record Settled(boolean changed) implements Event {}

  /// `ae fmt` began, before it read anything.
  record Started(FormatMode mode) implements Event {}

  /// `ae fmt` has read `done` of `total` files.
  record Progress(int done, int total) implements Event {}

  /// `ae fmt` succeeded over `files` files and rewrote the ones listed.
  record Finished(int files, List<String> rewritten) implements Event {
    /// Copies the list.
    public Finished {
      rewritten = List.copyOf(rewritten);
    }
  }

  /// `ae fix` began, before it read anything.
  record FixStarted() implements Event {}

  /// `ae fix` succeeded over `files` files, rewrote the ones listed and applied `fixed` fixes.
  record FixFinished(int files, List<String> rewritten, int fixed) implements Event {
    /// Copies the list.
    public FixFinished {
      rewritten = List.copyOf(rewritten);
    }
  }

  /// `ae fetch` began, before it read anything. It fires progress for the tiles of a fetch of
  /// regions only, since any other fetch is one request.
  record FetchStarted(String kind, String server) implements Event {}

  /// `ae fetch snapshot --region` has a tile in the store: `done` of its `total` tiles are, this
  /// one included. The tile is stored from the stream, or `reused` when an earlier fetch stored it.
  /// A refetch of a tile asks for its box.
  record FetchProgress(Region tile, String path, int done, int total, boolean reused)
      implements Event {}

  /// `ae fetch` succeeded and stored the answer at a path relative to the site: of a fetch of
  /// regions, the manifest that lists its tiles.
  ///
  /// @param gaps the chunks of a fetched snapshot when some hold no blocks, which only the text
  ///   says
  record Stored(String path, Optional<ChunkGaps> gaps) implements Event {
    /// A stored file of which there is nothing more to say.
    Stored(String path) {
      this(path, Optional.empty());
    }
  }

  /// `ae prune snapshots` began, before it took a lock or read anything, with the request as the
  /// command line gave it. It fires no progress, since a prune is one pass over the store.
  record PruneStarted(PruneRequest request) implements Event {}

  /// `ae prune snapshots` succeeded: the files it removed, or with a dry run would have removed.
  record SnapshotsPruned(Pruned pruned) implements Event {}

  /// `ae prune scene` began, before it read anything. It fires no progress, since its work is one
  /// listing of the scene store.
  record ScenePruneStarted() implements Event {}

  /// `ae prune scene` succeeded: the files it removed, or with a dry run would have removed.
  record SceneFilesPruned(ScenePruned pruned) implements Event {}

  /// `ae plan` began, before it read anything, with the stored files it was told to plan against.
  /// It fires no progress, since a plan is one compile.
  record PlanStarted(DigestPrefix snapshot, DigestPrefix registry) implements Event {}

  /// The same finished or refused event as ordinary planning, with a checked assembly review. On
  /// success the review contains dimension, blocking, findings, unplanned_assemblies, take_outs,
  /// cells and proposals. The next command is outside the review. A refusal supplies the reason
  /// and, when available, the offending path instead of a plan ID.
  record SharedPlan(SharedPlanReport report) implements Event {}

  /// `ae plan` succeeded: the plan is in the site at a path relative to it, whether the run wrote
  /// it or found it already there. The findings are the plan's, downgraded ones and warnings
  /// included, and are empty when it has none. The text renderer reports the retained snapshot when
  /// it differs from the request. JSON clients read it from the manifest at the given path.
  ///
  /// @param unchanged the findings that say a finished element wrote nothing, one for each
  record Planned(
      String planId,
      String path,
      List<Finding> findings,
      Optional<Fingerprint> retainedSnapshot,
      Set<Finding> unchanged)
      implements Event {
    /// Copies the findings.
    public Planned {
      findings = List.copyOf(findings);
      unchanged = Collections.unmodifiableSet(new LinkedHashSet<>(unchanged));
    }

    /// The event for a reader that is given the number of finished elements, so the output does not
    /// grow with an assembly that has long been built.
    Planned counted() {
      var others = findings.stream().filter(finding -> !unchanged.contains(finding)).toList();
      return new Planned(planId, path, others, retainedSnapshot, unchanged);
    }
  }

  /// `ae apply` began, before it read anything, with the plan and the server it was told to apply
  /// to. It fires no progress: the engine waits on one transaction, and a count that the mod
  /// reports at a poll would make the stream depend on timing.
  record ApplyStarted(String planId, String server) implements Event {}

  /// A sandbox apply reports its comparison, or a rollback reports an exact fallback before
  /// submission. A run with no warning fires none.
  record Warned(List<Finding> findings) implements Event {
    /// Copies the findings.
    public Warned {
      findings = List.copyOf(findings);
    }
  }

  /// `ae apply` succeeded: the transaction is done, and its receipt is in the site at a path
  /// relative to it.
  record Applied(String planId, String receiptId, String path, long cells) implements Event {}

  /// `ae apply` of a plan made with `--stage` sent one stage of it and the transaction ended
  /// `done`: the stage's receipt is in the site at a path relative to it.
  record StageApplied(String planId, int stage, String receiptId, String path, long cells)
      implements Event {}

  /// `ae apply` of a plan made with `--stage` sent every stage that was not applied, and each ended
  /// `done`; `cells` is the count of cells it sent.
  record StagesApplied(String planId, long cells) implements Event {}

  /// `ae apply --dry-run` passed every check before the first write and changed nothing; `cells` is
  /// the count of the cells in the plan's units.
  record Rehearsed(String planId, long cells) implements Event {}

  /// `ae rollback` began, before it read anything, with the receipt and the server it was told to
  /// use. It fires no progress, for the reason `ae apply` fires none.
  record RollbackStarted(String receiptId, String server) implements Event {}

  /// A refusal with every later apply that still depends on the target.
  record RollbackBlocked(RollbackOutcome.Declined declined) implements Event {}

  /// A shared inverse stopped at a later change or refresh boundary.
  record SharedRollbackBlocked(RollbackOutcome.SharedBlocked blocked) implements Event {}

  /// `ae rollback` succeeded: the rollback receipt is in the site at a path relative to it, the
  /// receipt `rollsBack` is `rolled_back`, and `left` lists the cells that stayed as they are.
  record RolledBack(
      String receiptId,
      String rollsBack,
      String path,
      long cells,
      List<RollbackOutcome.LeftCell> left,
      RollbackOutcome.Soil soil)
      implements Event {
    /// Copies the cells left.
    public RolledBack {
      left = List.copyOf(left);
    }
  }

  /// `ae rollback --stage` rolled back one stage of a plan and its rollback receipt ended `done`:
  /// the rollback receipt of the stage receipt `rollsBack` is in the site at a path relative to it,
  /// and `left` lists the cells that stayed as they are.
  record StageRolledBack(
      int stage,
      String receiptId,
      String rollsBack,
      String path,
      long cells,
      List<RollbackOutcome.LeftCell> left,
      RollbackOutcome.Soil soil)
      implements Event {
    /// Preserve the original event shape for callers without a soil observation.
    StageRolledBack(
        int stage,
        String receiptId,
        String rollsBack,
        String path,
        long cells,
        List<RollbackOutcome.LeftCell> left) {
      this(stage, receiptId, rollsBack, path, cells, left, RollbackOutcome.Soil.ABSENT);
    }

    /// Copies the cells left.
    public StageRolledBack {
      left = List.copyOf(left);
    }
  }

  /// `ae rollback --stage` rolled back every `done` stage of the plan of the receipt `rollsBack`
  /// the command line names, and each ended `done`; `cells` is the count of cells it sent.
  record StagesRolledBack(String rollsBack, long cells) implements Event {}

  /// `ae check` began, before it read anything, with the receipt and the stored snapshot it was
  /// told to check against. It fires no progress, since a check is one comparison.
  record CheckStarted(String receiptId, DigestPrefix snapshot) implements Event {}

  /// `ae check` answered with a verdict about the receipt's build: landed, differs or not checked.
  /// Every verdict is an answer, so the command finishes with each.
  record Checked(String receiptId, BuildCheck result) implements Event {
    Verification verdict() {
      return result.verdict();
    }
  }

  /// `ae index verify` began, before it read anything. It fires no progress, since it reads one
  /// index.
  record VerifyStarted() implements Event {}

  /// `ae index verify` found that the index agrees with its contract: `files` chunk files that hold
  /// `records` records, and the manifest's `receipt`, empty for a site with no `index/`.
  record Verified(long files, Optional<String> receipt, long records) implements Event {}

  /// `ae index diff` began, before it read anything, with the stored snapshot it was told to judge
  /// against. It fires no progress, since a diff is one comparison.
  record DiffStarted(DigestPrefix snapshot) implements Event {}

  /// `ae index diff` answered with a verdict: agrees, drifted or not checked. Every verdict is an
  /// answer, so the command finishes with each.
  record Diffed(DiffOutcome verdict) implements Event {}

  /// `ae index accept-drift` began, before it read anything, with the stored snapshot it was told
  /// to judge against. It fires no progress, since an acceptance is one change.
  record AcceptStarted(DigestPrefix snapshot, Optional<String> assembly) implements Event {}

  /// An omitted or unknown assembly prevents selection before the lock is taken.
  record DriftChoice(String reason, List<String> commands) implements Event {}

  /// A refusal at a shared cell can accompany a successful retirement elsewhere.
  record Accepted(DriftAccepted result) implements Event {}

  /// `ae render` began, before it read anything, with the plan, image kind and view as the command
  /// line gave them. It fires no progress, since a render makes one image.
  record RenderStarted(String planId, ImageKind image, String view) implements Event {}

  /// `ae render` wrote its image, at a path relative to the site.
  record Rendered(String path) implements Event {}

  /// `ae assets build` began, before it read anything, with the game version and the archive path
  /// as the command line gave them. Its progress counts the sources of the command line.
  record AssetsStarted(String game, String out) implements Event {}

  /// `ae assets build` wrote the archive of `entries` entries at `path`, as the command line gave
  /// it, and `sha256` is the fingerprint of its bytes.
  record Built(int entries, String path, String sha256) implements Event {}

  /// `ae info` began, before it read anything, with the server as the command line names it. It
  /// fires no progress, since it asks one question.
  record InfoStarted(String server) implements Event {}

  /// `ae info` read the info of the server: its game, mod, protocol and dimensions.
  record Informed(ServerInfo info) implements Event {}

  /// `ae query` began, before it read anything, with the selector as the command line wrote it and
  /// the two corners of the box. It fires no progress, since it reads once.
  record QueryStarted(Form.Written snapshot, BoxQuery.Corner min, BoxQuery.Corner max)
      implements Event {}

  /// `ae query` read the box: its cells as runs along x.
  record QueryAnswered(Queried answer) implements Event {}

  /// A kit query started on this project-relative path.
  record HeightsStarted(String path) implements Event {}

  /// The written kit and any resolved heights.
  record HeightsAnswered(KitHeights result) implements Event {}

  /// `ae receipt note` began, before it read anything, with the plan the command line names. It
  /// fires no progress, since a note is one record.
  record NoteStarted(String planId) implements Event {}

  /// `ae receipt note` wrote the inspection record of the plan, at a path relative to the site.
  record Noted(String path, String planId) implements Event {}

  /// `ae explain` began, before it read the catalog, with the code the command line gives. It fires
  /// no progress, since an explanation is one lookup.
  record ExplainStarted(String code) implements Event {}

  /// `ae explain` found the code's entry in the catalog.
  record Explained(Catalog.Entry entry) implements Event {}

  /// `ae component add` of a component of the index began, before it read anything, with the id as
  /// the command line gave it. It fires no progress, since a run is a few requests that each wait
  /// on the host.
  record ComponentStarted(String id) implements Event {}

  /// `ae component add --file` began, before it read anything, with the paths as the command line
  /// wrote them. It fires no progress.
  record ComponentFilesStarted(List<String> files) implements Event {
    /// Copies the paths.
    public ComponentFilesStarted {
      files = List.copyOf(files);
    }
  }

  /// `ae component add` succeeded: what it did with each component and library.
  record ComponentsMet(ComponentsAdded done) implements Event {}

  /// `ae component remove` began, before it read anything, with the ids as the command line gave
  /// them. It fires no progress.
  record ComponentRemovalStarted(List<String> ids) implements Event {
    /// Copies the ids.
    public ComponentRemovalStarted {
      ids = List.copyOf(ids);
    }
  }

  /// `ae component remove` succeeded: what left the lock and what stays in the world.
  record ComponentsGone(ComponentsRemoved done) implements Event {}

  /// A standalone solve began with the requested element and solver.
  record SolveStarted(String element, String component, String solver) implements Event {}

  /// The solver reported its work so far.
  record SolveProgress(long done, OptionalLong total) implements Event {}

  /// The standalone solve completed with its retained result.
  record SolveFinished(JsonObject result) implements Event {}

  /// The standalone solve was refused, optionally after retaining a result.
  record SolveRefused(List<Finding> findings, Optional<JsonObject> result) implements Event {
    public SolveRefused {
      findings = List.copyOf(findings);
    }
  }

  /// The ordered review and all its conditions hold for the supplied inputs.
  record SolveApproved(Fingerprint fingerprint) implements Event {}

  /// A guarded review failed its first named condition or could not be verified.
  record SolveCheckRefused(String reason) implements Event {}

  /// A run that solves every pending element began.
  record StaleSolveStarted() implements Event {}

  /// The job of one element of a run that solves every pending element has its directory.
  record StaleSolveJob(String job, String element, String component, String solver)
      implements Event {}

  /// A run that solves every pending element ended with its review set, empty when nothing was
  /// pending.
  ///
  /// @param pending the elements that still need a solve once the set is accepted, in code point
  ///   order
  /// @param deferred jobs waiting on inputs made stale by earlier offers
  /// @param repeated whether the previous review left the same pending list on this capture
  /// @param unchecked the elements that may wait where the compile could not tell, which only the
  ///   text says, in code point order
  record StaleSolveFinished(
      List<Reviewed> review,
      List<String> pending,
      List<Deferred> deferred,
      boolean repeated,
      List<String> unchecked)
      implements Event {
    /// Copies the lists.
    public StaleSolveFinished {
      review = List.copyOf(review);
      pending = List.copyOf(pending);
      deferred = List.copyOf(deferred);
      unchecked = List.copyOf(unchecked);
    }

    /// A waiting job and the input that an earlier proposal made stale.
    public record Deferred(String element, String blockedBy) {}

    /// The saved result of the job of one element of the set.
    public record Reviewed(String element, JsonObject result) {}
  }

  /// A run that solves every pending element was refused, optionally after retaining the result of
  /// the job that ended it.
  ///
  /// @param alone the commands of an `ambiguous_solver` finding, empty for every other refusal
  record StaleSolveRefused(
      List<Finding> findings, Optional<JsonObject> result, List<StaleSchedule.Alone> alone)
      implements Event {
    /// Copies the lists.
    public StaleSolveRefused {
      findings = List.copyOf(findings);
      alone = List.copyOf(alone);
    }
  }

  /// `ae render` finished without an image because the view has no pose, with the finding that says
  /// why. The view is recorded as failed, which is no refusal.
  record ViewFailed(Finding finding) implements Event {}

  /// The command was refused, with the findings that say why.
  record Refused(List<Finding> findings) implements Event {
    /// Copies the findings.
    public Refused {
      findings = List.copyOf(findings);
    }
  }

  /// `ae plan` was refused because an element waits for a solve, with every finding the plan would
  /// have had, in their order.
  record WaitingForSolve(List<Finding> findings) implements Event {
    /// Copies the findings.
    public WaitingForSolve {
      findings = List.copyOf(findings);
    }
  }

  /// The command could not finish, for a reason that is not about the design.
  record Failed(Fault fault) implements Event {}

  /// What went wrong when a command fails: an engine fault, or an I/O failure at a path.
  sealed interface Fault {
    /// A broken invariant in the engine.
    record Engine(String invariant, String message) implements Fault {}

    /// A failure to read or write the file at a path, as the command line names it or relative to
    /// the site, or to reach the server at an address.
    ///
    /// @param missing what a person still has to set up, which only the text rendering writes
    record Io(String path, String message, Optional<EngineIoException.Setup> missing)
        implements Fault {
      /// A failure that no setup would prevent.
      Io(String path, String message) {
        this(path, message, Optional.empty());
      }
    }

    /// The exit status a command ends with when it fails this way.
    default ExitCode exitCode() {
      return switch (this) {
        case Engine _ -> ExitCode.ENGINE_FAULT;
        case Io _ -> ExitCode.IO;
      };
    }
  }
}
