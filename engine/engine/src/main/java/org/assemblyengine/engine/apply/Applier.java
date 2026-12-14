package org.assemblyengine.engine.apply;

import java.net.HttpURLConnection;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.apply.server.LiveComparison;
import org.assemblyengine.engine.apply.server.ServerRules;
import org.assemblyengine.engine.apply.server.Submission;
import org.assemblyengine.engine.core.ApplyMode;
import org.assemblyengine.engine.core.ApplyOutcome;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.ProtectionsFile;
import org.assemblyengine.engine.plan.RollbackOrder;
import org.assemblyengine.engine.plan.directory.BlockFamily;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.store.NameMatch;
import org.assemblyengine.engine.store.Servers;
import org.assemblyengine.engine.store.ServersFile;
import org.assemblyengine.engine.store.SyncAnswer;
import org.assemblyengine.engine.store.SyncClient;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.ProtectionList;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Applies a plan to a server: the apply pipeline. Its steps run in this order, and the first
/// refusal ends the run before anything later changes the server:
///
/// 1. `readPlan` reads and verifies the plan, and refuses a blocking plan and one that neither
///    writes nor releases a cell. The site's block pack data is then read once, for the request
///    masks, gravity supports and the families that step 7 samples.
/// 2. `reach` finds the server. A sandbox is compared with its live servers by [LiveComparison],
///    whose warnings are handed to the caller as soon as the comparison ends, before the rest of
///    the run; a server not marked as a sandbox goes through the live gate, which needs an
///    inspection record whose renders are unchanged. Either way the server's info is read.
/// 3. `settled` takes the index lock, which the apply holds until it ends, reads the receipt store
///    and settles each receipt left without `index`. `preflight` then finds, with `firstStage`,
///    where a plan made with `--stage` stands.
/// 4. `owned` refuses what would stop the merge into the ownership index, or what the merge would
///    record over another element's cell. `protections` then refuses a cell inside a protected box.
/// 5. `registry` asks the server for its registry and refuses a block whose family differs from the
///    plan's.
/// 6. `sendStages` rereads the current stage's `confirm` cells and any supports written by earlier
///    stages, and refuses the stage when the world no longer holds the expected content. A dry run
///    ends here.
/// 7. `sendStages` samples each payload family that has no fidelity record.
/// 8. `publish` publishes the site's protection list before the first transaction of the run.
/// 9. `send` prepares the receipt and sends the transaction.
/// 10. `send` also waits for the transaction to end, completes the receipt and merges a `done`
///     receipt into the index under the same lock.
///
/// A dry run runs the steps before step 7 and stops there: it sends only reads and changes no file,
/// so it takes no lock, settles no receipt (`unsettled`) and writes no inspection record.
///
/// A plan made with `--stage` is sent one stage to a transaction, from the first stage that is not
/// applied, under one hold of the index lock. The checks that decide whether the plan may be
/// applied at all run once, for the whole plan, before the first request of the run; what goes into
/// a stage's request and receipt, its `confirm` reread and its fidelity sampling come from the
/// stage's own cells. Its support reread also uses writes from earlier stages.
public final class Applier {
  private static final String PROTECTIONS_PATH = "/v1/protections";

  private final Path site;

  /// An applier for the site directory.
  public Applier(Path site) {
    this.site = site;
  }

  /// The inputs shared by the stages: the plan, the site's block pack families, the server and its
  /// name, the apply mode, the live gate's record that the receipt keeps, and the progress
  /// callback.
  private record Run(
      PlanReading.Accepted plan,
      List<Family> families,
      String targetName,
      ApplyMode mode,
      Servers.Server server,
      Optional<byte[]> review,
      BiConsumer<String, ApplyOutcome.Sent> finished) {}

  /// What step 2 gives the run: the server applied to, the first info received from it, and the
  /// record a live apply's gate read.
  private record Reached(Servers.Server server, Info info, Optional<byte[]> review) {}

  /// What the steps after step 3 hold: the index lock, which a dry run does not take, the store,
  /// and its receipts as reconciliation left them, or as the last stage of the run left them.
  private record Held(
      Optional<IndexFiles.Lock> lock, ReceiptStore store, List<StoredReceipt> receipts) {
    /// The same lock and store with later receipts.
    Held withReceipts(List<StoredReceipt> later) {
      return new Held(lock, store, later);
    }
  }

  /// What steps 3 to 5 learned that the steps after them use: the stage the run starts at, empty
  /// for a plan made without `--stage`; the chunks that hold the records the plan's releases
  /// retire; the protections file of the site; and the registry the server answered with and the
  /// identity it gives each block of the plan.
  private record Preflight(
      OptionalInt stage,
      List<StoredReceipt.ConfirmChunk> releaseChunks,
      ProtectionsFile.Content protections,
      Answers.RegistryPayload registry) {}

  /// What one transaction of a run carries: the plan as that transaction sends it, which is the
  /// stage's view for a plan made with `--stage` and the whole plan otherwise, the stage's index
  /// for a plan made with `--stage`, and the chunks that hold the records the whole plan's releases
  /// retire, the registry the server answered with for ordering the rollback, and the positions
  /// outside the request that its writes depend on.
  private record Transaction(
      PlanReading.Accepted plan,
      OptionalInt stage,
      List<StoredReceipt.ConfirmChunk> releaseChunks,
      Registry registry,
      List<Position> supports) {}

  /// A stage whose transaction ended `done` and was merged, and the receipts of the store as that
  /// left them.
  private record Landed(ApplyOutcome.Sent stage, List<StoredReceipt> receipts) {}

  /// Applies the plan that the prefix of its id names to the server `targetName` of the
  /// `servers.json` at the path `serversFile`, which is relative to the site. A target marked as a
  /// sandbox is applied to after comparing its settings with those of its live servers in the same
  /// file, and `warned` is called with the comparison's warnings, when it has any, as soon as the
  /// comparison ends and before the apply goes on, so that they are seen whether the apply
  /// finishes, is refused or fails. Any other target is applied to only through the live gate. A
  /// prefix that more than one plan has is refused before anything else, as is one that no plan
  /// has.
  public ApplyOutcome apply(
      DigestPrefix prefix,
      String serversFile,
      String targetName,
      ApplyMode mode,
      Consumer<List<Finding>> warned)
      throws EngineIoException {
    return apply(prefix, serversFile, targetName, mode, warned, (_, _) -> {});
  }

  /// Applies the plan and hands over each newly applied stage after its index merge, while the
  /// index lock still covers that stage and before any work on the next stage.
  public ApplyOutcome apply(
      DigestPrefix prefix,
      String serversFile,
      String targetName,
      ApplyMode mode,
      Consumer<List<Finding>> warned,
      BiConsumer<String, ApplyOutcome.Sent> finished)
      throws EngineIoException {
    Outcome<PlanReading.Accepted> read = readPlan(prefix);
    if (!(read instanceof Outcome.Done<PlanReading.Accepted>(var plan))) {
      return refused(read);
    }

    Outcome<Families> packs = ComponentRegistry.read(site);
    if (!(packs instanceof Outcome.Done<Families>(var blockPacks))) {
      return refused(packs);
    }

    Outcome<Reached> server = reach(plan, serversFile, targetName, warned);
    if (!(server instanceof Outcome.Done<Reached>(var reached))) {
      return refused(server);
    }

    var run =
        new Run(
            plan,
            blockPacks.families(),
            targetName,
            mode,
            reached.server(),
            reached.review(),
            finished);
    return switch (mode) {
      case APPLY -> settled(run, serversFile, reached.info());
      case DRY_RUN -> unsettled(run, reached.info());
    };
  }

  /// Step 1: finds the plan the prefix names, reads and verifies it, and refuses a blocking one and
  /// one that holds no unit.
  private Outcome<PlanReading.Accepted> readPlan(DigestPrefix prefix) throws EngineIoException {
    String typed = PlanReader.ID_PREFIX + prefix.digits();
    return switch (PlanReader.find(site, prefix)) {
      case NameMatch.None _ -> refusal(PlanReader.unreadable(typed, Cause.UNKNOWN));
      case NameMatch.Several _ -> refusal(PlanReader.unreadable(typed, Cause.AMBIGUOUS));
      case NameMatch.One one -> verified(one.name());
    };
  }

  /// Reads and verifies the plan with the id.
  private Outcome<PlanReading.Accepted> verified(String planId) throws EngineIoException {
    return switch (PlanReader.read(site, planId)) {
      case Reading.Refused(var refused) -> refusal(PlanReader.unreadable(planId, refused.cause()));
      case Reading.Accepted(var plan) when plan.blocking() ->
          refusal(planFinding(planId, Cause.BLOCKING));
      // A request holds at least one unit, so a plan with none and nothing to release has no
      // receipt to write. One that releases is applied as an index-only receipt.
      case Reading.Accepted(var plan)
          when plan.cells().units().isEmpty() && plan.releases().names().isEmpty() ->
          refusal(planFinding(planId, Cause.EMPTY));
      case Reading.Accepted(var plan) -> new Outcome.Done<>(plan);
    };
  }

  /// Step 2: a target marked as a sandbox is compared with its live servers, and any other target
  /// goes through the live gate.
  private Outcome<Reached> reach(
      PlanReading.Accepted plan,
      String serversFile,
      String targetName,
      Consumer<List<Finding>> warned)
      throws EngineIoException {
    return switch (ServersFile.find(site, serversFile, targetName)) {
      case Outcome.Refused<ServersFile.Selected> refused -> refused.refusedAs();
      case Outcome.Done<ServersFile.Selected> selected when selected.value().server().sandbox() ->
          compareWithLive(targetName, selected.value(), warned);
      case Outcome.Done<ServersFile.Selected> selected -> gate(plan, selected.value().server());
    };
  }

  /// Step 2 for a sandbox: its settings are compared with those of its live servers, which only
  /// warns, and the apply goes on with no inspection record. The warnings are handed over before
  /// anything else happens, so that a refusal or a failure later cannot lose them.
  private Outcome<Reached> compareWithLive(
      String targetName, ServersFile.Selected selected, Consumer<List<Finding>> warned)
      throws EngineIoException {
    Servers.Server sandbox = selected.server();
    LiveComparison.Compared compared = LiveComparison.run(targetName, sandbox, selected.servers());
    if (!compared.warnings().isEmpty()) {
      warned.accept(compared.warnings());
    }

    return compared.sandbox().map(info -> new Reached(sandbox, info, Optional.empty()));
  }

  /// Step 2 for a live target: the live gate, then the target's info, with no settings to compare,
  /// and the inspection record the gate read.
  private Outcome<Reached> gate(PlanReading.Accepted plan, Servers.Server target)
      throws EngineIoException {
    return switch (LiveGate.run(site, plan)) {
      case Outcome.Refused<byte[]> refused -> refused.refusedAs();
      case Outcome.Done<byte[]> passed ->
          Answers.info(target).map(info -> new Reached(target, info, Optional.of(passed.value())));
    };
  }

  /// Step 3: takes the index lock once step 2 has accepted the plan and holds it until the apply
  /// ends, reads the receipt store, completes a pending change, and reconciles each receipt left
  /// without `index` before anything else reads the index or the store. A process takes the lock
  /// once: the merge after the transaction uses the lock taken here.
  private ApplyOutcome settled(Run run, String serversFile, Info info) throws EngineIoException {
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      var store = new ReceiptStore(site);
      Outcome<List<StoredReceipt>> settled = IndexFiles.settled(lock, site, store);
      if (!(settled instanceof Outcome.Done<List<StoredReceipt>>(var receipts))) {
        return refused(settled);
      }

      Outcome<Reconciler.Settled> reconciled =
          new Reconciler(site, lock, store, serversFile).run(receipts);
      if (!(reconciled instanceof Outcome.Done<Reconciler.Settled>(var done))) {
        return refused(reconciled);
      }

      Info latest = done.infos().getOrDefault(run.targetName(), info);
      return stages(run, latest, new Held(Optional.of(lock), store, done.receipts()));
    }
  }

  /// Step 3 of a dry run: the receipts as the store holds them, with no lock held. A dry run
  /// changes no file, so it settles nothing: it reads the store as it is and goes on.
  private ApplyOutcome unsettled(Run run, Info info) throws EngineIoException {
    var store = new ReceiptStore(site);
    Outcome<List<StoredReceipt>> read = store.checked();
    if (!(read instanceof Outcome.Done<List<StoredReceipt>>(var receipts))) {
      return refused(read);
    }

    return stages(run, info, new Held(Optional.empty(), store, receipts));
  }

  /// Steps 3 to 5 once, for the whole plan, then steps 6 to 10 for each stage of the plan.
  private ApplyOutcome stages(Run run, Info info, Held held) throws EngineIoException {
    Outcome<Preflight> checked = preflight(run, held);
    if (!(checked instanceof Outcome.Done<Preflight>(var preflight))) {
      return refused(checked);
    }

    return sendStages(run, info, held, preflight);
  }

  /// Steps 3 to 5 for the whole plan, before the first request that changes the server: where its
  /// stages stand, what the ownership index and the protections file refuse, and what the server's
  /// registry refuses. A refusal sends nothing, so it leaves the server and the store as they were.
  private Outcome<Preflight> preflight(Run run, Held held) throws EngineIoException {
    Outcome<OptionalInt> start = firstStage(run, held);
    if (!(start instanceof Outcome.Done<OptionalInt>(var stage))) {
      return new Outcome.Refused<>(Refusals.findings(start));
    }

    Outcome<List<StoredReceipt.ConfirmChunk>> owned = owned(run.plan(), held.receipts());
    if (!(owned instanceof Outcome.Done<List<StoredReceipt.ConfirmChunk>>(var releaseChunks))) {
      return new Outcome.Refused<>(Refusals.findings(owned));
    }

    Outcome<ProtectionsFile.Content> unprotected = protections(run.plan());
    if (!(unprotected instanceof Outcome.Done<ProtectionsFile.Content>(var file))) {
      return new Outcome.Refused<>(Refusals.findings(unprotected));
    }

    Outcome<Answers.RegistryPayload> registered = registry(run);
    if (!(registered instanceof Outcome.Done<Answers.RegistryPayload>(var payload))) {
      return new Outcome.Refused<>(Refusals.findings(registered));
    }

    return new Outcome.Done<>(new Preflight(stage, releaseChunks, file, payload));
  }

  /// For a plan made with `--stage`: finds where its stages stand in the receipts as reconciliation
  /// left them, refuses a plan in which a stage after the first one that is not applied is applied
  /// and one in which every stage is applied, and gives the first stage that is not applied. A plan
  /// made without `--stage` has no stage.
  private static Outcome<OptionalInt> firstStage(Run run, Held held) throws EngineIoException {
    PlanReading.Accepted plan = run.plan();
    // A plan with no unit has no stage to send, staged or not: it is applied as an index-only
    // receipt, not refused as having every stage applied.
    if (plan.staging().isEmpty() || plan.cells().units().isEmpty()) {
      return new Outcome.Done<>(OptionalInt.empty());
    }

    var mismatch =
        StageProgress.firstRequestMismatch(held.store(), plan, run.targetName(), held.receipts());
    if (mismatch.isPresent()) {
      return refusal(Reconciler.reconcileFinding(mismatch.get(), Cause.WRONG_PLAN));
    }

    StageProgress progress =
        StageProgress.of(
            plan.planId(), run.targetName(), plan.staging().get().stages().size(), held.receipts());
    if (progress.firstUnapplied() == progress.applied().size()) {
      return refusal(planFinding(plan.planId(), Cause.APPLIED));
    }
    if (progress.appliedPastUnapplied()) {
      return refusal(planFinding(plan.planId(), Cause.STAGE_ORDER));
    }

    return new Outcome.Done<>(OptionalInt.of(progress.firstUnapplied()));
  }

  /// Step 4, its ownership half: refuses what would stop the merge into the ownership index after
  /// the world changed, or what the merge would record over another element's cell, and otherwise
  /// gives the chunks that hold the records the plan's releases retire. The checks run in this
  /// order:
  ///
  /// 1. a dimension that cannot be directories of the index;
  /// 2. a part of the index that the reader refuses;
  /// 3. a role the index holds with another class or scoped flag;
  /// 4. a record the plan's releases retire since the plan was made;
  /// 5. a cell the plan writes or adopts that the index holds for an element the plan neither names
  ///    nor releases, unless a scoped claim of the plan retains the record;
  /// 6. a scoped claim on a cell that holds the active claim of another scoped role.
  ///
  /// The index read is the one reconciliation left, under the lock step 3 took. A plan with
  /// releases reads every chunk file of its dimension, and the chunks that hold the records it
  /// releases go into the receipt. A live apply runs these checks after the gate and the target's
  /// info, since the index merges a done live apply as it does a sandbox one.
  private Outcome<List<StoredReceipt.ConfirmChunk>> owned(
      PlanReading.Accepted plan, List<StoredReceipt> receipts) throws EngineIoException {
    if (!Chunk.directories(plan.dimension())) {
      return refusal(planFinding(plan.planId(), Cause.DIMENSION_PATH));
    }

    return switch (readIndexPart(receipts, plan)) {
      case Reading.Refused<IndexView> refused -> refusal(refused.refusal().finding(Code.INDEX));
      case Reading.Accepted<IndexView> index
          when !IndexChange.rolesAgree(index.value().manifest(), plan) ->
          refusal(planFinding(plan.planId(), Cause.ROLE_CHANGED));
      case Reading.Accepted<IndexView> index when IndexChange.releasedSince(index.value(), plan) ->
          refusal(planFinding(plan.planId(), Cause.RELEASED_SINCE));
      case Reading.Accepted<IndexView> index when IndexChange.touchesForeign(index.value(), plan) ->
          refusal(planFinding(plan.planId(), Cause.OWNED));
      case Reading.Accepted<IndexView> index when IndexChange.touchesClaimed(index.value(), plan) ->
          refusal(planFinding(plan.planId(), Cause.CLAIMED));
      case Reading.Accepted<IndexView> index ->
          new Outcome.Done<>(releaseChunks(index.value(), plan));
    };
  }

  /// The partial read of the plan's chunks, and for a plan with releases every chunk file of its
  /// dimension, which is where the records its releases retire are.
  private Reading<IndexView> readIndexPart(List<StoredReceipt> receipts, PlanReading.Accepted plan)
      throws EngineIoException {
    return plan.releases().names().isEmpty()
        ? IndexReader.part(site, receipts, IndexChange.chunks(plan))
        : IndexReader.partWithDimension(site, receipts, IndexChange.chunks(plan), plan.dimension());
  }

  /// The chunks that hold a live record of an element the plan releases, once each, ascending by
  /// `cx` and then `cz`, which the receipt keeps as `release_chunks`.
  private static List<StoredReceipt.ConfirmChunk> releaseChunks(
      IndexView view, PlanReading.Accepted plan) {
    return view.releasedChunks(plan.releases().names()).stream()
        .map(chunk -> new StoredReceipt.ConfirmChunk(chunk.cx(), chunk.cz()))
        .toList();
  }

  /// Step 4, its protections half, after its ownership half in `owned`: reads the site's
  /// `.ae/protections.json`, never the design, and refuses a file it cannot trust as `AE6012` and a
  /// plan with a cell inside one of its boxes as `AE5002` `protected`, before anything is sent that
  /// changes the server. It asks the server nothing, so it runs before the registry request of step
  /// 5. Both a live apply and a sandbox apply run it after the checks of the ownership index.
  private Outcome<ProtectionsFile.Content> protections(PlanReading.Accepted plan)
      throws EngineIoException {
    return switch (ProtectionsFile.read(site)) {
      case Reading.Refused<ProtectionsFile.Content> refused ->
          refusal(
              new Finding.Plain(
                  Code.APPLY_PROTECTIONS,
                  refused.refusal().cause(),
                  new Place.WholeFile(ProtectionsFile.PATH)));
      case Reading.Accepted<ProtectionsFile.Content> file
          when writesInto(plan, file.value().boxes()) ->
          refusal(planFinding(plan.planId(), Cause.PROTECTED));
      case Reading.Accepted<ProtectionsFile.Content> file -> new Outcome.Done<>(file.value());
    };
  }

  /// Whether a cell of the plan lies in one of the boxes.
  private static boolean writesInto(PlanReading.Accepted plan, List<Box> boxes) {
    return plan.cells().units().stream()
        .flatMap(List::stream)
        .anyMatch(
            cell -> boxes.stream().anyMatch(box -> box.contains(plan.dimension(), cell.at())));
  }

  /// Step 5: the server applied to must register each block of the plan as the plan's
  /// `registry.json` does. It is asked after the infos, so a plan the settings refuse sends no
  /// registry request, and before the protection list is published and the receipt is prepared, so
  /// a refused plan changes nothing on the server and writes no receipt.
  private Outcome<Answers.RegistryPayload> registry(Run run) throws EngineIoException {
    PlanReading.Accepted plan = run.plan();
    SortedSet<String> blocks = plan.blocks();
    Outcome<Answers.RegistryPayload> answered = Answers.registry(run.server(), blocks);
    if (!(answered instanceof Outcome.Done<Answers.RegistryPayload>(var payload))) {
      return answered;
    }

    List<Finding> changed = changedFamilies(plan, blocks, payload.families());
    return changed.isEmpty() ? answered : new Outcome.Refused<>(changed);
  }

  /// A finding for each block of the plan that the plan or the server gives no family, or whose two
  /// families differ, in the code point order of the block ids. Nothing else of the two registries
  /// is compared, so another game version or other mods do not refuse a plan whose blocks are
  /// registered as the plan has them.
  private static List<Finding> changedFamilies(
      PlanReading.Accepted plan, SortedSet<String> blocks, Map<String, BlockFamily> server) {
    var findings = new ArrayList<Finding>();
    var place = new Place.WholeFile(PlanPaths.directory(plan.planId()));
    for (String block : blocks) {
      BlockFamily planned = plan.families().get(block);
      BlockFamily current = server.get(block);
      if (planned == null || current == null) {
        findings.add(new Finding.Named(Code.FAMILY, Cause.UNLISTED_BLOCK, place, block));
      } else if (!planned.equals(current)) {
        findings.add(new Finding.Named(Code.FAMILY, Cause.DIFFERS, place, block));
      }
    }

    return List.copyOf(findings);
  }

  /// Steps 6 to 10 for each stage of the plan, one transaction for each: the whole plan is the one
  /// stage of a plan made without `--stage`. A stage that ended `done` and was merged is followed
  /// by the next stage of the plan under the same lock, if there is one, and the run stops at the
  /// first stage that does not end `done`. A dry run ends at step 6 of the first stage.
  ///
  /// Step 6: the server applied to must still hold each cell the stage adopts and each external
  /// support written by an earlier stage. The reads come after registry validation and before
  /// payload sampling, protection publication and receipt preparation for this stage. A dry run
  /// ends here, so it sends no request that changes the server and writes no file.
  ///
  /// Step 7: samples each payload family of the stage that has no fidelity record, and refuses the
  /// plan when one does not pass. When a sample ran, steps 8 and 9 use the info asked for after it,
  /// so the protection version and the tick are the server's latest.
  ///
  /// Step 8: the first stage of a run publishes the site's protection list. A stage after the first
  /// asks the server for its info again instead, since its request expires 600 ticks after the tick
  /// of a later info than the last stage's. A plan with releases and no unit then ends with an
  /// index-only receipt, since there is nothing to sample at step 7 and no transaction to send.
  private ApplyOutcome sendStages(Run run, Info start, Held first, Preflight preflight)
      throws EngineIoException {
    PlanReading.Accepted plan = run.plan();
    boolean withoutUnits = plan.cells().units().isEmpty();
    Map<String, Mask> masks = Fidelity.masks(run.families());
    var sent = new ArrayList<ApplyOutcome.Sent>();
    Info info = start;
    Held held = first;
    OptionalInt stage = preflight.stage();
    var supports = new RequestSupports(run.families(), plan, stage);

    while (true) {
      PlanReading.Accepted stagePlan = stage.isPresent() ? plan.stage(stage.getAsInt()) : plan;
      List<Finding> refusals = ConfirmRead.check(stagePlan, run.server(), masks);
      if (!refusals.isEmpty()) {
        return stopped(plan, sent, refusals);
      }

      List<Position> external = supports.external(stagePlan);
      refusals = supports.checkEarlier(run.server(), stagePlan, external, masks);
      if (!refusals.isEmpty()) {
        return stopped(plan, sent, refusals);
      }

      if (run.mode() == ApplyMode.DRY_RUN) {
        long cells = plan.cells().units().stream().mapToLong(List::size).sum();
        return new ApplyOutcome.Rehearsed(plan.planId(), cells);
      }

      if (!withoutUnits) {
        Outcome<Optional<Info>> sampled = sample(run, stagePlan, preflight);
        if (!(sampled instanceof Outcome.Done<Optional<Info>>(var sampledInfo))) {
          return stopped(plan, sent, Refusals.findings(sampled));
        }

        info = sampledInfo.orElse(info);
      }

      if (sent.isEmpty()) {
        Optional<Finding> refusal = publish(run.server(), preflight.protections(), info);
        if (refusal.isPresent()) {
          return refuse(refusal.get());
        }

        if (withoutUnits) {
          return indexOnly(run, held, preflight.releaseChunks());
        }
      } else {
        Outcome<Info> asked = Answers.info(run.server());
        if (!(asked instanceof Outcome.Done<Info>(var later))) {
          return stopped(plan, sent, Refusals.findings(asked));
        }

        info = later;
      }

      var transaction =
          new Transaction(
              stagePlan,
              stage,
              preflight.releaseChunks(),
              preflight.registry().registry(),
              external);
      Outcome<Landed> sending = send(run, info, held, transaction);
      if (!(sending instanceof Outcome.Done<Landed>(var landed))) {
        return stopped(plan, sent, Refusals.findings(sending));
      }

      ApplyOutcome.Sent done = landed.stage();
      if (stage.isEmpty()) {
        return new ApplyOutcome.Applied(plan.planId(), done.receiptId(), done.path(), done.cells());
      }

      sent.add(done);
      run.finished().accept(plan.planId(), done);
      int following = stage.getAsInt() + 1;
      if (following == plan.staging().orElseThrow().stages().size()) {
        return new ApplyOutcome.Staged(plan.planId(), sent, List.of());
      }

      supports.landed(stagePlan.cells().units());
      stage = OptionalInt.of(following);
      held = held.withReceipts(landed.receipts());
    }
  }

  /// Step 7 for a stage: samples each payload family of the stage that has no fidelity record.
  private Outcome<Optional<Info>> sample(
      Run run, PlanReading.Accepted stagePlan, Preflight preflight) throws EngineIoException {
    return Fidelity.run(
        site,
        stagePlan,
        run.server(),
        preflight.registry().registry(),
        preflight.registry().families(),
        run.families());
  }

  /// Steps 9 and 10 for a plan with releases and no unit: it writes no cell, so there is nothing to
  /// sample at step 7 and no transaction to send, but its site's protection list was published at
  /// step 8 just before, since the plan can still change it. The receipt is prepared with no
  /// request, made `done` at once and merged into the index under the lock step 3 took. The server
  /// was asked for its info, its registry and the snapshots of the `confirm` re-read, and was sent
  /// the list.
  private ApplyOutcome indexOnly(Run run, Held held, List<StoredReceipt.ConfirmChunk> releaseChunks)
      throws EngineIoException {
    PlanReading.Accepted plan = run.plan();
    ReceiptStore store = held.store();
    StoredReceipt prepared =
        store.prepareIndexOnly(
            new ReceiptStore.IndexOnlyInputs(
                plan.planId(),
                run.targetName(),
                plan.dimension(),
                confirmChunks(plan),
                releaseChunks),
            new ReceiptStore.Review(run.review()));

    StoredReceipt completed =
        store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));

    var current = new ArrayList<>(held.receipts());
    current.add(completed);
    return switch (merge(held, current, completed, plan)) {
      case Outcome.Refused<List<StoredReceipt>> refused ->
          new ApplyOutcome.Refused(refused.findings());
      case Outcome.Done<List<StoredReceipt>> _ ->
          new ApplyOutcome.Applied(
              plan.planId(), prepared.id(), ReceiptStore.RECEIPTS + "/" + prepared.id(), 0);
    };
  }

  /// Step 8: publishes the site's complete protection list, named by the `site` of the protections
  /// file, with a version one greater than the one the last info of the server applied to reported,
  /// and goes on only when the server answers 200 with the list it was sent. A refusal is the
  /// site's list or the server's transactions having changed since its info was read, or the mod
  /// not accepting the list, and no receipt is prepared.
  private Optional<Finding> publish(Servers.Server server, ProtectionsFile.Content file, Info info)
      throws EngineIoException {
    byte[] list =
        new ProtectionList(file.site(), file.boxes(), info.protectionVersion() + 1).toBytes();
    SyncAnswer answer = SyncClient.put(server, PROTECTIONS_PATH, list);
    if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
      return Optional.of(Answers.readRefusal(Route.PUT_PROTECTIONS, answer, Place.NONE));
    }
    if (!Arrays.equals(answer.body(), list)) {
      return Optional.of(new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, Place.NONE));
    }

    return Optional.empty();
  }

  /// Writes the receipt of the stage, or of the whole plan, in the state `prepared`. It records the
  /// name of the server applied to, the supports outside its request that a later rollback must not
  /// remove, and the order in which a rollback sends the units of its request, which only the plan
  /// can give. A live apply's receipt keeps the record the gate read, and a sandbox apply's keeps
  /// none. Only the view of stage 0 names releases, so a later stage keeps no release chunks, and
  /// neither does a run resumed after stage 0.
  private StoredReceipt prepareReceipt(Run run, Info info, Held held, Transaction transaction)
      throws EngineIoException {
    ReceiptStore store = held.store();
    PlanReading.Accepted plan = transaction.plan();
    Map<String, Mask> masks = Fidelity.masks(run.families());
    ReceiptStore.RequestBuilder builder =
        id -> request(plan, masks, id, info.tick() + ServerRules.EXPIRY_TICKS);
    List<StoredReceipt.ConfirmChunk> released =
        plan.releases().names().isEmpty() ? List.of() : transaction.releaseChunks();
    List<Integer> order =
        RollbackOrder.of(plan.cells().units(), transaction.registry(), run.families());
    var inputs =
        new ReceiptStore.ApplyInputs(
            plan.planId(),
            run.targetName(),
            confirmChunks(plan),
            released,
            transaction.supports(),
            Optional.of(order));

    if (transaction.stage().isPresent()) {
      return store.prepareStage(
          inputs, transaction.stage().getAsInt(), new ReceiptStore.Review(run.review()), builder);
    }
    if (run.review().isPresent()) {
      return store.prepareLive(inputs, run.review().orElseThrow(), builder);
    }
    return store.prepare(inputs, builder);
  }

  /// The request of an apply receipt: every unit of the plan, expecting what the plan found and
  /// writing what it sets, with the mask of each family the site declares.
  private static TransactionRequest request(
      PlanReading.Accepted plan, Map<String, Mask> masks, String id, long lastTick) {
    return new TransactionRequest(
        plan.planId() + ":" + id, plan.dimension(), lastTick, masks, plan.cells().units());
  }

  /// The chunks of the plan's confirm cells, once each, ascending by `cx` and then `cz`, which the
  /// receipt keeps so that a rollback, which reads no plan, finds the records the merge adds at
  /// them.
  private static List<StoredReceipt.ConfirmChunk> confirmChunks(PlanReading.Accepted plan) {
    var chunks =
        new TreeSet<StoredReceipt.ConfirmChunk>(
            Comparator.comparingLong(StoredReceipt.ConfirmChunk::cx)
                .thenComparingLong(StoredReceipt.ConfirmChunk::cz));
    for (PlanReading.Confirm confirm : plan.cells().confirms()) {
      Chunk chunk = Chunk.of(plan.dimension(), confirm.at());
      chunks.add(new StoredReceipt.ConfirmChunk(chunk.cx(), chunk.cz()));
    }

    return List.copyOf(chunks);
  }

  /// Steps 9 and 10: prepares the receipt, sends the transaction, waits for it to end and completes
  /// the receipt, then merges a done receipt into the index. The receipt's id is allocated under
  /// the lock step 3 took. A failure to reach the server after the receipt is prepared leaves it
  /// `prepared`, since the key's fate is then unknown, for the next apply to reconcile. The plan is
  /// the stage's view for a stage receipt, so only the cells of its units are merged.
  private Outcome<Landed> send(Run run, Info info, Held held, Transaction transaction)
      throws EngineIoException {
    StoredReceipt prepared = prepareReceipt(run, info, held, transaction);
    byte[] request = held.store().requestBytes(prepared);

    return switch (Submission.run(run.server(), prepared, request)) {
      case Submission.Result.Open open -> new Outcome.Refused<>(open.findings());
      case Submission.Result.Ended ended -> completed(held, prepared, ended, transaction);
    };
  }

  /// Completes the receipt with the end the transaction had and merges it when it is done. The
  /// stage landed only when the end gave no finding and the merge was not refused.
  private Outcome<Landed> completed(
      Held held, StoredReceipt prepared, Submission.Result.Ended ended, Transaction transaction)
      throws EngineIoException {
    StoredReceipt completed = held.store().complete(prepared, ended.status());
    var findings = new ArrayList<>(ended.findings());
    List<StoredReceipt> merged = held.receipts();
    if (completed.status() instanceof StoredReceipt.Status.Done) {
      var current = new ArrayList<>(held.receipts());
      current.add(completed);
      switch (merge(held, current, completed, transaction.plan())) {
        case Outcome.Refused<List<StoredReceipt>> refused -> findings.addAll(refused.findings());
        case Outcome.Done<List<StoredReceipt>> made -> merged = made.value();
      }
    }

    if (!findings.isEmpty()) {
      return new Outcome.Refused<>(findings);
    }

    var done =
        new ApplyOutcome.Sent(
            transaction.stage().orElse(0),
            prepared.id(),
            ReceiptStore.RECEIPTS + "/" + prepared.id(),
            prepared.request().cellCount());
    return new Outcome.Done<>(new Landed(done, merged));
  }

  /// The end of a run that has a stage it did not finish: a refusal when it sent no stage, and
  /// otherwise the stages it sent and what stopped it.
  private static ApplyOutcome stopped(
      PlanReading.Accepted plan, List<ApplyOutcome.Sent> sent, List<Finding> findings) {
    return sent.isEmpty()
        ? new ApplyOutcome.Refused(findings)
        : new ApplyOutcome.Staged(plan.planId(), sent, findings);
  }

  /// Merges the done receipt into the index under the lock step 3 took. The plan is the stage's
  /// view for a stage receipt, so only the cells of its units are merged.
  private Outcome<List<StoredReceipt>> merge(
      Held held, List<StoredReceipt> receipts, StoredReceipt applied, PlanReading.Accepted plan)
      throws EngineIoException {
    return switch (IndexReader.part(site, receipts, IndexChange.chunks(plan, applied))) {
      case Reading.Refused<IndexView> refused ->
          new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
      case Reading.Accepted<IndexView> index ->
          new Outcome.Done<>(
              List.copyOf(
                  IndexFiles.commit(
                      held.lock().orElseThrow(),
                      site,
                      held.store(),
                      receipts,
                      IndexChange.merge(index.value(), applied, plan))));
    };
  }

  /// The refusal an outcome that was not done comes to.
  private static ApplyOutcome refused(Outcome<?> outcome) {
    return new ApplyOutcome.Refused(Refusals.findings(outcome));
  }

  private static ApplyOutcome refuse(Finding finding) {
    return new ApplyOutcome.Refused(List.of(finding));
  }

  private static <T> Outcome<T> refusal(Finding finding) {
    return new Outcome.Refused<>(List.of(finding));
  }

  private static Finding planFinding(String planId, Cause cause) {
    var place = new Place.WholeFile(PlanPaths.directory(planId));
    return new Finding.Named(Code.PLAN_APPLY, cause, place, planId);
  }
}
