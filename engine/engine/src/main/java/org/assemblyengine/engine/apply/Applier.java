package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.apply.server.LiveComparison;
import org.assemblyengine.engine.apply.server.ServerRules;
import org.assemblyengine.engine.apply.server.Submission;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.ApplyPreparation;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.ProtectionsFile;
import org.assemblyengine.engine.plan.cells.SharedCells;
import org.assemblyengine.engine.plan.directory.BlockFamily;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.store.NameMatch;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.ServersFile;
import org.assemblyengine.engine.sync.SyncAnswer;
import org.assemblyengine.engine.sync.SyncClient;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.ProtectionList;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Route;
import org.jspecify.annotations.Nullable;

/// Applies a validated plan to a sandbox or an inspected live server. One index lock covers
/// recovery of earlier receipts, ownership checks for the whole plan and each new receipt's merge.
/// A staged apply resumes after the target's contiguous prefix of completed stages. Each stage
/// checks its own confirmations and earlier supports before submission.
///
/// A dry run uses the receipt store as it stands and checks through the first pending request's
/// confirmations and supports. It sends only reads and writes no files.
public final class Applier {
  private static final String PROTECTIONS_PATH = "/v1/protections";

  private final Path site;
  private final ApplyHistory history;

  /// An applier for the site directory.
  public Applier(Path site) {
    this.site = site;
    history = new ApplyHistory(site);
  }

  /// A world apply holds the shared history lock from validation through the last commit.
  public Applier(WorldView layout) {
    site = layout.root();
    history = new ApplyHistory(layout);
  }

  /// Inputs shared across requests, including the live inspection record carried by each receipt.
  private record Run(
      PlanReading.Accepted plan,
      List<Family> families,
      String targetName,
      ApplyMode mode,
      Servers.Server server,
      Optional<byte[]> review,
      BiConsumer<String, ApplyOutcome.Sent> finished) {}

  /// A target with server info and the inspection evidence required for a live apply.
  private record Reached(Servers.Server server, Info info, Optional<byte[]> review) {}

  /// The store and its current receipts, under the index lock during a writing apply.
  private record Held(
      IndexFiles.@Nullable Lock lock,
      IndexFiles.@Nullable SharedLock shared,
      ReceiptStore store,
      List<StoredReceipt> receipts) {
    /// The same lock and store with later receipts.
    Held withReceipts(List<StoredReceipt> later) {
      return new Held(lock, shared, store, later);
    }
  }

  /// The whole-plan checks reused by each request. An absent first stage selects the whole plan.
  private record Preflight(
      OptionalInt firstStage,
      List<StoredReceipt.ConfirmChunk> releaseChunks,
      ProtectionsFile.Content protections,
      Answers.RegistryPayload registry) {}

  /// The selected request, the chunks containing records the plan releases, the registry used to
  /// order the rollback, and the supports including gravity dependencies from the block packs.
  private record Transaction(
      PlanReading.Request request,
      List<StoredReceipt.ConfirmChunk> releaseChunks,
      Registry registry,
      List<Position> supports,
      Map<Position, Content> observed) {}

  /// The external supports and changed preimages found before preparing the selected request.
  private record CheckedRequest(List<Position> supports, Map<Position, Content> observed) {}

  /// The new receipt after its ownership merge and the receipt list the next stage sees.
  private record Landed(StoredReceipt receipt, List<StoredReceipt> receipts) {}

  /// Applies the plan identified by a unique prefix to the named server. The server file is
  /// relative to the site. Sandbox comparison warnings reach `warned` before apply continues, even
  /// if a later check refuses the plan. A live target requires a valid inspection record.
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
    if (history.layout() != null && mode == ApplyMode.APPLY) {
      try (var lock = history.lock()) {
        return apply(prefix, serversFile, targetName, mode, warned, finished, lock);
      }
    }
    return apply(prefix, serversFile, targetName, mode, warned, finished, null);
  }

  /// Select the first pending stage from the checked history before contacting the server.
  ApplyOutcome applyShared(
      IndexFiles.SharedReadLock lock,
      SharedWriter.Selection selection,
      String serversFile,
      String targetName,
      ApplyMode mode,
      Consumer<List<Finding>> warned,
      BiConsumer<String, ApplyOutcome.Sent> finished)
      throws IOException {
    var world = lock.world();
    var pending = history.unsettled();
    if (pending.isPresent()) return refuse(pending.orElseThrow());
    var selected = selectPlan(selection.prefix());
    if (!(selected instanceof Outcome.Done<String>(var id))) return refused(selected);
    if (selection.expected().isPresent() && !selection.expected().orElseThrow().equals(id)) {
      return refuse(
          history.receipts().unreadablePlan(selection.expected().orElseThrow(), Cause.UNKNOWN));
    }
    if (PlanPaths.imported(world, id)) {
      return refuse(history.receipts().unreadablePlan(id, Cause.UNKNOWN));
    }
    var files = SharedCells.files(world, id, PlanReader.Location.PUBLISHED);
    var checked = SharedCells.checked(world, id, files);
    var plan = checked.plan();
    if (plan.blocking()) return refuse(planFinding(id, Cause.BLOCKING));
    if (checked.rows().stream().allMatch(row -> row.before().equals(row.after()))) {
      return refuse(planFinding(id, Cause.EMPTY));
    }

    var store = history.receipts();
    var read = store.checked();
    if (!(read instanceof Outcome.Done<List<StoredReceipt>>(var receipts))) return refused(read);
    var start = firstStage(plan, targetName, store, receipts);
    if (!(start instanceof Outcome.Done<OptionalInt>(var stage))) return refused(start);
    plan = Planner.preflightShared(lock, id, stage.orElse(0)).plan();

    var packs = ComponentRegistry.read(world);
    if (!(packs instanceof Outcome.Done<Families>(var blockPacks))) return refused(packs);
    var server = reach(plan, serversFile, targetName, warned);
    if (!(server instanceof Outcome.Done<Reached>(var reached))) return refused(server);
    var run =
        new Run(
            plan,
            blockPacks.families(),
            targetName,
            mode,
            reached.server(),
            reached.review(),
            finished);
    var writer = lock instanceof IndexFiles.SharedLock shared ? shared : null;
    var held = new Held(null, writer, store, receipts);
    var preflight = serverChecks(run, stage, List.of());
    if (!(preflight instanceof Outcome.Done<Preflight>(var passed))) return refused(preflight);
    return sendStages(run, reached.info(), held, passed);
  }

  /// An ordinary dry run takes no lock. A world writer already holds the lock before selection.
  private ApplyOutcome apply(
      DigestPrefix prefix,
      String serversFile,
      String targetName,
      ApplyMode mode,
      Consumer<List<Finding>> warned,
      BiConsumer<String, ApplyOutcome.Sent> finished,
      IndexFiles.@Nullable Lock held)
      throws EngineIoException {
    var pending = history.unsettled();
    if (pending.isPresent()) return refuse(pending.orElseThrow());
    Outcome<PlanReading.Accepted> read = readPlan(prefix);
    if (!(read instanceof Outcome.Done<PlanReading.Accepted>(var plan))) {
      return refused(read);
    }

    Outcome<Families> packs =
        history.layout() == null
            ? ComponentRegistry.read(site)
            : ComponentRegistry.read(history.layout());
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
      case APPLY -> settled(run, serversFile, reached.info(), held);
      case DRY_RUN -> unsettled(run, reached.info());
    };
  }

  /// Resolves the prefix before reading any block packs or contacting a server.
  private Outcome<PlanReading.Accepted> readPlan(DigestPrefix prefix) throws EngineIoException {
    return switch (selectPlan(prefix)) {
      case Outcome.Refused<String> refused -> refused.refusedAs();
      case Outcome.Done<String> selected -> verified(selected.value());
    };
  }

  /// Resolve a unique plan name before choosing the reader for its format.
  public Outcome<String> selectPlan(DigestPrefix prefix) throws EngineIoException {
    String typed = PlanReader.ID_PREFIX + prefix.digits();
    var store = history.receipts();
    return switch (history.layout() == null
        ? PlanReader.find(site, prefix)
        : PlanReader.find(history.layout(), prefix)) {
      case NameMatch.None _ -> refusal(store.unreadablePlan(typed, Cause.UNKNOWN));
      case NameMatch.Several _ -> refusal(store.unreadablePlan(typed, Cause.AMBIGUOUS));
      case NameMatch.One one -> new Outcome.Done<>(one.name());
    };
  }

  /// A validated plan is eligible here only if it has no blocking finding and writes cells or
  /// releases ownership. Confirmations alone do not qualify.
  private Outcome<PlanReading.Accepted> verified(String planId) throws EngineIoException {
    var store = history.receipts();
    if (history.layout() != null && PlanPaths.imported(history.layout(), planId)) {
      return refusal(store.unreadablePlan(planId, Cause.UNKNOWN));
    }
    return switch (store.readPlan(planId)) {
      case Reading.Refused(var refused) -> refusal(store.unreadablePlan(planId, refused.cause()));
      case Reading.Accepted(var plan) when plan.blocking() ->
          refusal(planFinding(planId, Cause.BLOCKING));
      case Reading.Accepted(var plan)
          when plan.cells().units().isEmpty() && plan.releases().names().isEmpty() ->
          refusal(planFinding(planId, Cause.EMPTY));
      case Reading.Accepted(var plan) -> new Outcome.Done<>(plan);
    };
  }

  /// Uses the configured server role to select sandbox comparison or live inspection.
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

  /// Delivers comparison warnings before returning the sandbox outcome, even on refusal.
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

  /// Checks inspection evidence before requesting live server info. The receipt keeps the evidence
  /// used for this apply.
  private Outcome<Reached> gate(PlanReading.Accepted plan, Servers.Server target)
      throws EngineIoException {
    return switch (history.layout() == null
        ? LiveGate.run(site, plan)
        : LiveGate.run(history.layout(), plan)) {
      case Outcome.Refused<byte[]> refused -> refused.refusedAs();
      case Outcome.Done<byte[]> passed ->
          Answers.info(target).map(info -> new Reached(target, info, Optional.of(passed.value())));
    };
  }

  /// Replays any pending index commit before reconciling receipts. The same lock covers recovery,
  /// the new apply's ownership checks and every merge it performs.
  private ApplyOutcome settled(
      Run run, String serversFile, Info info, IndexFiles.@Nullable Lock held)
      throws EngineIoException {
    if (held != null) return settledUnderLock(run, serversFile, info, held);
    try (IndexFiles.Lock lock = history.lock()) {
      return settledUnderLock(run, serversFile, info, lock);
    }
  }

  /// A stopped transaction must be reconciled before any new receipt can be allocated.
  private ApplyOutcome settledUnderLock(
      Run run, String serversFile, Info info, IndexFiles.Lock lock) throws EngineIoException {
    var store = history.receipts();
    Outcome<List<StoredReceipt>> settled = IndexFiles.settled(lock, site, store);
    if (!(settled instanceof Outcome.Done<List<StoredReceipt>>(var receipts))) {
      return refused(settled);
    }

    Outcome<Reconciler.Settled> reconciled =
        new Reconciler(history, lock, store, serversFile).run(receipts);
    if (!(reconciled instanceof Outcome.Done<Reconciler.Settled>(var done))) {
      return refused(reconciled);
    }
    // Cells of an earlier transaction are still in the world, so the user decides about them
    // before anything more is sent. The receipt is settled, and the next apply goes on.
    if (!done.notPutBack().isEmpty()) {
      return new ApplyOutcome.Refused(done.notPutBack());
    }

    Info latest = done.infos().getOrDefault(run.targetName(), info);
    return stages(run, latest, new Held(lock, null, store, done.receipts()));
  }

  /// Validates the dry run's receipt view without taking the lock or replaying pending work.
  private ApplyOutcome unsettled(Run run, Info info) throws EngineIoException {
    var store = history.receipts();
    Outcome<List<StoredReceipt>> read = store.checked();
    if (!(read instanceof Outcome.Done<List<StoredReceipt>>(var receipts))) {
      return refused(read);
    }

    return stages(run, info, new Held(null, null, store, receipts));
  }

  /// Shares one whole-plan preflight across all selected requests in this run.
  private ApplyOutcome stages(Run run, Info info, Held held) throws EngineIoException {
    Outcome<Preflight> checked = preflight(run, held);
    if (!(checked instanceof Outcome.Done<Preflight>(var preflight))) {
      return refused(checked);
    }

    try {
      return sendStages(run, info, held, preflight);
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(held.store().directory(), "applying the plan", failure);
    }
  }

  /// Checks the whole plan before fidelity sampling, publication or submission for this apply.
  /// Earlier receipt recovery can already have changed the local store and index.
  private Outcome<Preflight> preflight(Run run, Held held) throws EngineIoException {
    Outcome<OptionalInt> start =
        firstStage(run.plan(), run.targetName(), held.store(), held.receipts());
    if (!(start instanceof Outcome.Done<OptionalInt>(var stage))) {
      return new Outcome.Refused<>(Refusals.findings(start));
    }

    Outcome<List<StoredReceipt.ConfirmChunk>> owned = owned(run.plan(), stage, held.receipts());
    if (!(owned instanceof Outcome.Done<List<StoredReceipt.ConfirmChunk>>(var releaseChunks))) {
      return new Outcome.Refused<>(Refusals.findings(owned));
    }

    return serverChecks(run, stage, releaseChunks);
  }

  /// Shared plans derive release chunks from the checked index during receipt preparation.
  private Outcome<Preflight> serverChecks(
      Run run, OptionalInt stage, List<StoredReceipt.ConfirmChunk> releaseChunks)
      throws EngineIoException {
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

  /// Resumes at the first unapplied stage after validating the target's stage receipts. An applied
  /// stage after a gap prevents resume. Zero stages select a whole-plan request, even when an empty
  /// `stages.json` is present.
  private Outcome<OptionalInt> firstStage(
      PlanReading.Accepted plan,
      String targetName,
      ReceiptStore store,
      List<StoredReceipt> receipts)
      throws EngineIoException {
    if (plan.staging().isEmpty() || plan.cells().units().isEmpty()) {
      return new Outcome.Done<>(OptionalInt.empty());
    }

    var mismatch = StageProgress.firstRequestMismatch(store, plan, targetName, receipts);
    if (mismatch.isPresent()) {
      return refusal(Reconciler.reconcileFinding(store, mismatch.get(), Cause.WRONG_PLAN));
    }

    var layout = history.layout();
    var active =
        layout != null && layout.features().contains(WorldFormat.SHARED_CLAIMS)
            ? StageProgress.surviving(receipts)
            : receipts;
    StageProgress progress =
        StageProgress.of(plan.planId(), targetName, plan.staging().get().stages().size(), active);
    if (progress.firstUnapplied() == progress.applied().size()) {
      return refusal(planFinding(plan.planId(), Cause.APPLIED));
    }
    if (progress.appliedPastUnapplied()) {
      return refusal(planFinding(plan.planId(), Cause.STAGE_ORDER));
    }

    return new Outcome.Done<>(OptionalInt.of(progress.firstUnapplied()));
  }

  /// Checks the whole plan against current ownership before any transaction can land. Releases can
  /// reach beyond the written or adopted cells, so they require reading the index across the plan's
  /// dimension. The receipt preserves those extra chunk locations.
  private Outcome<List<StoredReceipt.ConfirmChunk>> owned(
      PlanReading.Accepted plan, OptionalInt firstStage, List<StoredReceipt> receipts)
      throws EngineIoException {
    if (!Chunk.directories(plan.dimension())) {
      return refusal(planFinding(plan.planId(), Cause.DIMENSION_PATH));
    }

    return switch (readIndexPart(receipts, plan)) {
      case Reading.Refused<IndexView> refused -> refusal(refused.refusal().finding(Code.INDEX));
      case Reading.Accepted<IndexView> index
          when !IndexChange.rolesAgree(index.value().manifest(), plan.declared()) ->
          refusal(planFinding(plan.planId(), Cause.ROLE_CHANGED));
      case Reading.Accepted<IndexView> index when IndexChange.releasedSince(index.value(), plan) ->
          refusal(planFinding(plan.planId(), Cause.RELEASED_SINCE));
      case Reading.Accepted<IndexView> index when IndexChange.touchesForeign(index.value(), plan) ->
          refusal(planFinding(plan.planId(), Cause.OWNED));
      case Reading.Accepted<IndexView> index when touchesClaimed(index.value(), plan, firstStage) ->
          refusal(planFinding(plan.planId(), Cause.CLAIMED));
      case Reading.Accepted<IndexView> index ->
          new Outcome.Done<>(ReceiptPlan.releaseChunks(index.value(), plan.releases()));
    };
  }

  /// The whole plan is checked before the first request. When resuming after stage zero, pending
  /// writes cannot rely on releases that only stage zero can make.
  static boolean touchesClaimed(
      IndexView index, PlanReading.Accepted plan, OptionalInt firstStage) {
    Map<Position, String> scopedWrites = plan.cells().scopedWrites();
    List<String> releases = plan.releases().names();
    if (!index.claimedCells(scopedWrites, releases).isEmpty()) {
      return true;
    }
    if (firstStage.orElse(0) == 0 || releases.isEmpty()) {
      return false;
    }

    Set<Position> occupied = index.claimedCells(scopedWrites, List.of());
    if (occupied.isEmpty()) {
      return false;
    }
    int stages = plan.staging().orElseThrow().stages().size();
    for (int stage = firstStage.getAsInt(); stage < stages; stage++) {
      if (plan.stageUnits(stage).stream()
          .flatMap(List::stream)
          .map(Cell::at)
          .anyMatch(occupied::contains)) {
        return true;
      }
    }
    return false;
  }

  /// The partial read of the plan's chunks, and for a plan with releases every chunk file of its
  /// dimension, which is where the records its releases retire are.
  private Reading<IndexView> readIndexPart(List<StoredReceipt> receipts, PlanReading.Accepted plan)
      throws EngineIoException {
    return plan.releases().names().isEmpty()
        ? history.part(receipts, IndexChange.chunks(plan))
        : history.partWithDimension(receipts, IndexChange.chunks(plan), plan.dimension());
  }

  /// Uses the site's stored protections for both the write check and the list sent to the server.
  private Outcome<ProtectionsFile.Content> protections(PlanReading.Accepted plan)
      throws EngineIoException {
    return switch (history.layout() == null
        ? ProtectionsFile.read(site)
        : ProtectionsFile.read(history.layout())) {
      case Reading.Refused<ProtectionsFile.Content> refused ->
          refusal(
              new Finding.Plain(
                  Code.APPLY_PROTECTIONS,
                  refused.refusal().cause(),
                  new Place.WholeFile(
                      history.layout() == null
                          ? ProtectionsFile.PATH
                          : ".ae-world/protections.json")));
      case Reading.Accepted<ProtectionsFile.Content> file
          when writesInto(plan, file.value().boxes()) ->
          refusal(planFinding(plan.planId(), Cause.PROTECTED));
      case Reading.Accepted<ProtectionsFile.Content> file -> new Outcome.Done<>(file.value());
    };
  }

  /// Protection boxes constrain writes in the plan's dimension. Confirmations adopt in place.
  private static boolean writesInto(PlanReading.Accepted plan, List<Box> boxes) {
    return plan.cells().units().stream()
        .flatMap(List::stream)
        .anyMatch(
            cell -> boxes.stream().anyMatch(box -> box.contains(plan.dimension(), cell.at())));
  }

  /// Checks registry compatibility for the whole plan before any request is prepared.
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

  /// Compatibility depends on the registered families of the blocks used by the plan. Game versions
  /// and unrelated registry entries can differ.
  private List<Finding> changedFamilies(
      PlanReading.Accepted plan, SortedSet<String> blocks, Map<String, BlockFamily> server) {
    var findings = new ArrayList<Finding>();
    var place =
        new Place.WholeFile(
            history.layout() == null
                ? PlanPaths.directory(plan.planId())
                : PlanPaths.directory(history.layout(), plan.planId()));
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

  /// Checks each selected request against the live cells before sampling fidelity or preparing its
  /// receipt. The first request publishes protections, including on resume. Later requests refresh
  /// server info for expiry. The next stage starts only after the current stage merges.
  private ApplyOutcome sendStages(Run run, Info start, Held first, Preflight preflight)
      throws IOException {
    PlanReading.Accepted plan = run.plan();
    boolean withoutUnits = plan.cells().units().isEmpty();
    var sent = new ArrayList<ApplyOutcome.Sent>();
    Info info = start;
    Held held = first;
    OptionalInt stage = preflight.firstStage();
    String directory =
        history.layout() == null
            ? PlanPaths.directory(plan.planId())
            : PlanPaths.directory(history.layout(), plan.planId());
    var supports = new RequestSupports(run.families(), plan, stage, directory);

    while (true) {
      PlanReading.Request request = plan.request(stage).orElseThrow();
      var checked = checkRequest(run, request, info, directory, supports);
      if (!(checked instanceof Outcome.Done<CheckedRequest>(var reads))) {
        return stopped(plan, sent, Refusals.findings(checked));
      }

      if (run.mode() == ApplyMode.DRY_RUN) {
        long cells = plan.cells().units().stream().mapToLong(List::size).sum();
        return new ApplyOutcome.Rehearsed(plan.planId(), cells);
      }

      if (!withoutUnits) {
        Outcome<Optional<Info>> sampled = sample(run, request, preflight);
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
          return indexOnly(run, held, request, preflight.releaseChunks());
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
              request,
              preflight.releaseChunks(),
              preflight.registry().registry(),
              reads.supports(),
              reads.observed());
      Outcome<Landed> sending = send(run, info, held, transaction);
      if (!(sending instanceof Outcome.Done<Landed>(var landed))) {
        return stopped(plan, sent, Refusals.findings(sending));
      }

      StoredReceipt receipt = landed.receipt();
      String path = held.store().directory() + "/" + receipt.id();
      long cells = receipt.request().cellCount();
      OptionalInt stageNumber = request.stageNumber();
      if (stageNumber.isEmpty()) {
        return new ApplyOutcome.Applied(plan.planId(), receipt.id(), path, cells);
      }

      var done = new ApplyOutcome.Sent(stageNumber.getAsInt(), receipt.id(), path, cells);
      sent.add(done);
      run.finished().accept(plan.planId(), done);
      int following = stageNumber.getAsInt() + 1;
      if (following == plan.staging().orElseThrow().stages().size()) {
        return new ApplyOutcome.Staged(plan.planId(), sent, List.of());
      }

      supports.landed(request.cells().units());
      stage = OptionalInt.of(following);
      held = held.withReceipts(landed.receipts());
      var shared = held.shared();
      if (shared != null) Planner.preflightShared(shared, plan.planId(), following);
    }
  }

  /// Check live confirmations, earlier supports and eligible preimages before preparing a receipt.
  private static Outcome<CheckedRequest> checkRequest(
      Run run, PlanReading.Request request, Info info, String directory, RequestSupports supports)
      throws EngineIoException {
    Map<String, Mask> masks = readMasks(run.families(), request, info);
    List<Finding> refusals = ConfirmRead.check(request, run.server(), masks, directory);
    if (!refusals.isEmpty()) return new Outcome.Refused<>(refusals);

    List<Position> external = supports.external(request);
    refusals = supports.checkEarlier(run.server(), request, external, masks);
    if (!refusals.isEmpty()) return new Outcome.Refused<>(refusals);
    return WriteRead.check(request, run.server(), masks, directory)
        .map(observed -> new CheckedRequest(external, observed));
  }

  /// The masks that the reads before a request compare under. A server that takes `predicted` is
  /// not asked to compare those properties, and the game may have worked them out again since an
  /// earlier stage wrote them, as when a later write of a run of walls lowers a post, so the reads
  /// leave them out as the request does. For any other server the packs' masks hold.
  private static Map<String, Mask> readMasks(
      List<Family> declared, PlanReading.Request request, Info info) {
    var form = RequestMasks.Form.of(info);

    return form == RequestMasks.Form.PREDICTING
        ? Fidelity.masks(declared, request.cells().units(), form)
        : Fidelity.masks(declared);
  }

  /// Samples fidelity for the selected request. If sampling ran, its server info refreshes the tick
  /// and protection version used for the first request of the run.
  private Outcome<Optional<Info>> sample(Run run, PlanReading.Request request, Preflight preflight)
      throws EngineIoException {
    return Fidelity.run(
        site,
        history.layout(),
        request,
        run.server(),
        preflight.registry().registry(),
        preflight.registry().families(),
        run.families());
  }

  /// Records a release and any accompanying adoptions under the index lock after server checks and
  /// protection publication. With no write units, the receipt can complete and merge without a
  /// world transaction or a transaction result.
  private ApplyOutcome indexOnly(
      Run run,
      Held held,
      PlanReading.Request request,
      List<StoredReceipt.ConfirmChunk> releaseChunks)
      throws IOException {
    ReceiptStore store = held.store();
    var shared = held.shared();
    if (shared != null) {
      var receipt =
          Planner.refreshShared(
              shared, request.planId(), run.targetName(), new ReceiptStore.Review(run.review()));
      if (receipt.isEmpty()) return refuse(planFinding(request.planId(), Cause.EMPTY));
      var id = receipt.orElseThrow().id();
      return new ApplyOutcome.Applied(request.planId(), id, store.directory() + "/" + id, 0);
    }
    StoredReceipt prepared =
        store.prepareIndexOnly(
            new ReceiptStore.IndexOnlyInputs(
                request.planId(),
                run.targetName(),
                request.dimension(),
                ReceiptPlan.confirmChunks(request),
                releaseChunks),
            new ReceiptStore.Review(run.review()));

    StoredReceipt completed =
        store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));

    var current = new ArrayList<>(held.receipts());
    current.add(completed);
    return switch (merge(held, current, completed, request)) {
      case Outcome.Refused<List<StoredReceipt>> refused ->
          new ApplyOutcome.Refused(refused.findings());
      case Outcome.Done<List<StoredReceipt>> _ ->
          new ApplyOutcome.Applied(
              request.planId(), prepared.id(), held.store().directory() + "/" + prepared.id(), 0);
    };
  }

  /// Publishes the complete site list with the next protection version. Receipt preparation waits
  /// for the server to echo the exact list.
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

  /// Persists the request before submission and records the chunk locations, external supports and
  /// undo order that rollback needs without the plan directory. Only a request that carries
  /// releases records release chunks.
  private StoredReceipt prepareReceipt(
      Run run, Held held, Transaction transaction, ApplyPreparation preparation)
      throws EngineIoException {
    ReceiptStore store = held.store();
    PlanReading.Request request = transaction.request();
    var inputs = preparation.inputs(request, transaction.releaseChunks(), transaction.supports());
    var builder = preparation.builder(request);

    if (request.stageNumber().isPresent()) {
      return store.prepareStage(
          inputs, request.stageNumber().getAsInt(), preparation.review(), builder);
    }
    if (run.review().isPresent()) {
      return store.prepareLive(inputs, run.review().orElseThrow(), builder);
    }
    return store.prepare(inputs, builder);
  }

  /// Sends the durable request once. An indeterminate submission leaves its receipt `prepared` for
  /// lookup. A completed transaction whose merge is interrupted leaves a `done` receipt to recover
  /// without resubmitting the request.
  private Outcome<Landed> send(Run run, Info info, Held held, Transaction transaction)
      throws IOException {
    var preparation =
        new ApplyPreparation(
            run.targetName(),
            info.tick() + ServerRules.EXPIRY_TICKS,
            RequestMasks.Form.of(info),
            transaction.registry(),
            run.families(),
            new ReceiptStore.Review(run.review()),
            transaction.observed());
    var shared = held.shared();
    if (shared != null) {
      var request = transaction.request();
      return SharedWriter.send(
              shared, request.planId(), request.stageNumber(), preparation, run.server())
          .map(receipt -> new Landed(receipt, held.receipts()));
    }
    StoredReceipt prepared = prepareReceipt(run, held, transaction, preparation);
    byte[] request = held.store().requestBytes(prepared);

    return switch (Submission.run(
        run.server(), prepared, request, Info.Profile.LEGACY, held.store().directory())) {
      case Submission.Result.Open open -> new Outcome.Refused<>(open.findings());
      case Submission.Result.Ended ended -> completed(run, held, prepared, ended, transaction);
    };
  }

  /// Completes the receipt with the end the transaction had and merges it when it is done. The
  /// stage landed only when the end gave no finding and the merge was not refused.
  private Outcome<Landed> completed(
      Run run,
      Held held,
      StoredReceipt prepared,
      Submission.Result.Ended ended,
      Transaction transaction)
      throws EngineIoException {
    StoredReceipt completed = held.store().complete(prepared, ended.status());
    var findings =
        new ArrayList<>(
            WriteRead.settled(
                run.server(), transaction.request().dimension(), completed, ended.findings()));
    List<StoredReceipt> merged = held.receipts();
    if (completed.status() instanceof StoredReceipt.Status.Done) {
      var current = new ArrayList<>(held.receipts());
      current.add(completed);
      switch (merge(held, current, completed, transaction.request())) {
        case Outcome.Refused<List<StoredReceipt>> refused -> findings.addAll(refused.findings());
        case Outcome.Done<List<StoredReceipt>> made -> merged = made.value();
      }
    }

    if (!findings.isEmpty()) {
      return new Outcome.Refused<>(findings);
    }

    return new Outcome.Done<>(new Landed(completed, merged));
  }

  /// The end of a run that has a stage it did not finish: a refusal when it sent no stage, and
  /// otherwise the stages it sent and what stopped it.
  private static ApplyOutcome stopped(
      PlanReading.Accepted plan, List<ApplyOutcome.Sent> sent, List<Finding> findings) {
    return sent.isEmpty()
        ? new ApplyOutcome.Refused(findings)
        : new ApplyOutcome.Staged(plan.planId(), sent, findings);
  }

  /// Merges the receipt's selected ownership changes under the lock used for preflight. The
  /// selected request must still satisfy the scoped-role invariant on the view being committed.
  private Outcome<List<StoredReceipt>> merge(
      Held held, List<StoredReceipt> receipts, StoredReceipt applied, PlanReading.Request request)
      throws EngineIoException {
    return switch (history.part(receipts, IndexChange.chunks(request, applied))) {
      case Reading.Refused<IndexView> refused ->
          new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
      case Reading.Accepted<IndexView> index
          when IndexChange.conflictsWithScopedWrites(index.value(), request) ->
          refusal(Reconciler.reconcileFinding(held.store(), applied, Cause.WRONG_PLAN));
      case Reading.Accepted<IndexView> index ->
          new Outcome.Done<>(
              List.copyOf(
                  IndexFiles.commit(
                      Objects.requireNonNull(held.lock()),
                      site,
                      held.store(),
                      receipts,
                      IndexChange.merge(index.value(), applied, request))));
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

  /// A plan refusal is placed at the selected plan directory.
  private Finding planFinding(String planId, Cause cause) {
    var place =
        new Place.WholeFile(
            history.layout() == null
                ? PlanPaths.directory(planId)
                : PlanPaths.directory(history.layout(), planId));
    return new Finding.Named(Code.PLAN_APPLY, cause, place, planId);
  }
}
