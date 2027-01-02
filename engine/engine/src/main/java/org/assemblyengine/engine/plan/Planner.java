package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.conversion.evidence.ConversionInventory;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.editor.EditorCapture;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.engine.editor.StoredResolution;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.ownership.OriginalHistory;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.ownership.RecordedContent;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.cells.ClaimCoverage;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.ClaimPlan;
import org.assemblyengine.engine.plan.cells.CoverageProof;
import org.assemblyengine.engine.plan.cells.HistoryInventory;
import org.assemblyengine.engine.plan.cells.RecipeCodec;
import org.assemblyengine.engine.plan.cells.SharedCells;
import org.assemblyengine.engine.plan.cells.SharedRefresh;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.lower.KitView;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.LockedJars;
import org.assemblyengine.engine.registry.LockedLibraries;
import org.assemblyengine.engine.solve.BuilderQueries;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoreLocks;
import org.assemblyengine.engine.store.StoredFindings;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.jspecify.annotations.Nullable;

/// Compiles a site against a stored snapshot, or a manifest and its tiles, and a stored registry
/// dump, and publishes the plan in the site's `.ae/plans/`. It reads the site, the stored files,
/// the components and block packs the site locks, the receipt store and the ownership index, and
/// contacts no server. A plan it publishes holds the snapshot store's plan lock from before the
/// snapshot is selected until the plan is in place, so no prune removes the snapshot it reads
/// before a plan names it; an editor compile publishes nothing and takes no lock. It writes the
/// site's protections file beside the plans. The families the load gives carry the default payloads
/// and the connection rules the cells are planned with.
///
/// A compile runs these steps in order: load the components and block packs, compile the site
/// against their element kinds, lower the extension elements, plan the cells, read the ownership
/// index for releases and conflicting claims, plan the cells again if claims must be held, evaluate
/// rules and reports, order and stage the write cells, and apply the site's downgrades. That gives
/// a [CompiledPlan], which holds every finding and no bytes. An editor compile stops there;
/// publication goes on to serialize and hash the plan.
public final class Planner {
  private static final ScopedValue<List<Runnable>> OWNERSHIP_CHECKS = ScopedValue.newInstance();

  /// Only acceptance of an opted-in world needs to retain and repeat the observed answers.
  public static <T, X extends Throwable> T recheckingOwnership(
      ScopedValue.CallableOp<T, X> operation) throws X {
    var checks = new ArrayList<Runnable>();
    var result = ScopedValue.where(OWNERSHIP_CHECKS, checks).call(operation);
    checks.forEach(Runnable::run);
    return result;
  }

  /// Keep a check only during a guarded acceptance.
  public static void onOwnershipCheck(Runnable check) {
    if (OWNERSHIP_CHECKS.isBound()) OWNERSHIP_CHECKS.get().add(check);
  }

  static boolean checkingOwnership() {
    return OWNERSHIP_CHECKS.isBound();
  }

  /// The mask of a block that names nothing the game owns.
  private static final Mask NO_MASK = new Mask(List.of(), List.of(), List.of());

  private final Path site;
  private final @Nullable WorldView layout;
  private final String engineBuild;
  private final ComponentRegistry.Session editorComponents;
  private final SnapshotCache editorSnapshots;
  private final @Nullable Consumer<EditorResult> sharedFindings;
  private Map<String, byte[]> proposed = Map.of();
  private boolean fullHistory;

  /// A planner for the site directory, run by the engine build `engineBuild`
  /// ([EngineBuild#current]).
  public Planner(Path site, String engineBuild) {
    this(site, engineBuild, new ComponentRegistry.Session());
  }

  /// A planner sharing captured component inputs with other editor compiles.
  Planner(Path site, String engineBuild, ComponentRegistry.Session editorComponents) {
    this(site, engineBuild, editorComponents, new SnapshotCache());
  }

  /// A planner sharing captured component inputs and the last loaded snapshot with other editor
  /// compiles.
  public Planner(
      Path site,
      String engineBuild,
      ComponentRegistry.Session editorComponents,
      SnapshotCache editorSnapshots) {
    this.site = site;
    this.layout = null;
    this.sharedFindings = null;
    this.engineBuild = engineBuild;
    this.editorComponents = editorComponents;
    this.editorSnapshots = editorSnapshots;
  }

  /// A world compile shares editor caches only after checking the selected root and assembly.
  public Planner(
      WorldView layout,
      String engineBuild,
      ComponentRegistry.Session editorComponents,
      SnapshotCache editorSnapshots) {
    this(layout, engineBuild, editorComponents, editorSnapshots, null);
  }

  /// Only a shared command needs diagnostic evidence from the original comparison.
  Planner(
      WorldView layout,
      String engineBuild,
      ComponentRegistry.Session editorComponents,
      SnapshotCache editorSnapshots,
      @Nullable Consumer<EditorResult> sharedFindings) {
    this.sharedFindings = sharedFindings;
    this.site = layout.root();
    this.layout = layout;
    this.engineBuild = engineBuild;
    this.editorComponents = editorComponents;
    this.editorSnapshots = editorSnapshots;
  }

  /// Has editor compiles read these solved files in place of those on disk, as the site would hold
  /// them once proposals are accepted.
  public Planner proposing(Map<String, byte[]> solved) {
    proposed = Map.copyOf(solved);
    return this;
  }

  /// Reuse the acting plan's selected world inputs for every candidate. The design and solved files
  /// are captured afresh for each assembly, without a solve or an ownership projection.
  public static ClaimDesign readClaimDesign(
      OpenedWorld view, DigestPrefix snapshot, DigestPrefix registry)
      throws EngineIoException, ClaimDesign.Refusal {
    var inputs = StoredInputs.load(new SnapshotStore(view), snapshot, registry);
    if (inputs instanceof Outcome.Refused<StoredInputs.Loaded> refused) {
      throw unproved(view, refused);
    }
    var stored = ((Outcome.Done<StoredInputs.Loaded>) inputs).value();
    try (var inspection = new ComponentRegistry.Session().inspect(view)) {
      var compiling = claimInputs(view, snapshot, stored, inspection);
      return new Planner(
              view, EngineBuild.current(), new ComponentRegistry.Session(), new SnapshotCache())
          .readClaimDesign(view, compiling);
    }
  }

  /// Keep the lock and jar fingerprints of the load that supplied the registrations.
  private static Compiling claimInputs(
      OpenedWorld view,
      DigestPrefix snapshot,
      StoredInputs.Loaded stored,
      ComponentRegistry.Inspection inspection)
      throws ClaimDesign.Refusal {
    var components = inspection.outcome();
    if (components instanceof Outcome.Refused<Loaded> refused) throw unproved(view, refused);
    var loaded = ((Outcome.Done<Loaded>) components).value();
    var merges = ComponentRegistry.checkMerges(loaded.families(), stored.registry());
    if (!merges.isEmpty()) throw unproved(view, new Outcome.Refused<>(merges));
    return new Compiling(
        snapshot,
        stored,
        loaded,
        OptionalInt.empty(),
        Map.of(),
        CompileMode.EDITOR,
        EditorProjection.registryInputs(inspection, "world.lock"));
  }

  /// Preserve all original findings for a command that can display them separately.
  private static ClaimDesign.Refusal unproved(OpenedWorld view, Outcome.Refused<?> refused) {
    var finding = refused.findings().getFirst();
    return new ClaimDesign.Refusal(
        "AE4407 " + view.assembly() + " " + finding.place() + " " + finding.message(),
        refused.findings());
  }

  /// Bind the selected candidate's own sources and lower only against the selected snapshot.
  ClaimDesign readClaimDesign(OpenedWorld view, Compiling compiling)
      throws EngineIoException, ClaimDesign.Refusal {
    return readClaimDesign(view, compiling, new StoreReads(view));
  }

  /// A candidate reads its own design against the acting comparison's checked world history.
  private ClaimDesign readClaimDesign(OpenedWorld view, Compiling compiling, StoreReads reads)
      throws EngineIoException, ClaimDesign.Refusal {
    var capture = captureClaims(view, compiling);
    var source = capture.source();
    var compiled = capture.site();
    var components = compiling.components();
    var binding = solvedBinding(source.inspection(), source.metadata(), compiled, components, view);
    var data = namedData(compiled, source.data());
    var proof = SolutionBindings.check(view, compiled, binding, source.data());
    var checked =
        prepare(
            compiling,
            planSource(view, compiled, data, compiling.stored(), proof),
            data,
            binding,
            reads,
            proof,
            source.kits());
    return lower(
            compiling,
            compiled,
            checked,
            declarationsOf(components.families()),
            new GroupSettings(components.settings(), compiled.settings()))
        .requireFresh(view)
        .captured(capture.inputs());
  }

  /// The checked site and the complete inventory from which it was bound.
  private record ClaimCapture(
      Site site,
      InspectedSources source,
      ClaimDesign.Inputs inputs,
      SiteDirectory.Capture designs) {}

  /// Fingerprint the same design and data inventory that supplied the checked headers, kits and
  /// bindings. A missing binding table is evidence too, even when no solver needs it today.
  private ClaimCapture captureClaims(OpenedWorld view, Compiling compiling)
      throws EngineIoException, ClaimDesign.Refusal {
    var stored = compiling.stored();
    if (!view.dimension().equals(stored.snapshot().dimension())) {
      throw new ClaimDesign.Refusal("AE4407 " + view.assembly() + " snapshot dimension differs.");
    }
    var components = compiling.components();
    var libraries = List.copyOf(components.kinds().libraries().keySet());
    var designs = SiteDirectory.captureDesigns(view, libraries);
    var files = SolutionBindings.capture(view, SiteDirectory.captureData(view, libraries));
    var source = inspectSources(compiling, designs, files);
    if (!source.data().keySet().equals(files.bytes().keySet())) {
      throw new ClaimDesign.Refusal(
          "AE4407 " + view.assembly() + " data changed while reading the design.");
    }
    var inspection = source.inspection();
    if (inspection.outcome() instanceof Outcome.Refused<Site> refused) {
      var consumer = sharedFindings;
      if (consumer != null) {
        var result =
            new SiteCompilation(
                refused.refusedAs(),
                Map.of(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
        consumer.accept(EditorProjection.of(compilation(compiling, designs, source, result), view));
      }
      for (var finding : refused.findings()) {
        if (finding.code() == Code.DATA_FILE
            && finding instanceof Finding.Named named
            && (SolvedFiles.reserved(named.name())
                || SolvedFiles.reserved("data/" + named.name()))) {
          throw ClaimDesign.missingSolution(
              view, "Solve the elements using " + named.name() + ".", refused.findings());
        }
      }
      throw unproved(view, refused);
    }
    var compiled = ((Outcome.Done<Site>) inspection.outcome()).value();
    var inputs = new ArrayList<>(source.inputs().orElseThrow());
    var table = SolutionBindings.path(view);
    if (!files.bytes().containsKey(table)) {
      inputs.add(new EditorResult.Input("data", table, Optional.empty()));
      inputs.sort(
          java.util.Comparator.comparing(EditorResult.Input::kind, CodePointOrder.INSTANCE)
              .thenComparing(EditorResult.Input::path, CodePointOrder.INSTANCE));
    }
    return new ClaimCapture(
        compiled, source, new ClaimDesign.Inputs(inputs, files.solved()), designs);
  }

  /// The protection share comes from today's design. Only history can establish earlier ownership.
  record Activation(
      ProtectionShares protections,
      SharedRefresh.Activation ownership,
      ClaimDesign.Inputs inputs) {}

  /// Preview checks existing locks without creating a publication or ownership store.
  static Activation prepareActivation(OpenedWorld opened) throws IOException {
    return ActivationPublication.previewRead(opened, () -> checkedActivation(opened, () -> {}));
  }

  /// Both preview and confirmation use the same check while holding the writer locks.
  static Activation checkedActivation(OpenedWorld opened, Runnable historyChecked)
      throws IOException {
    var views = OpenedWorld.readAll(opened.root());
    if (views.size() != 1 || !views.getFirst().assembly().equals(opened.assembly())) {
      throw new ClaimDesign.Refusal("AE4407 Expected one existing assembly for activation.");
    }
    var acting = views.getFirst();
    OpenedWorld.requireWritable(acting);
    if (PendingOperation.readAll(views).isPresent()
        || !Files.notExists(acting.root().resolve(PlanPaths.pending(acting)))
        || !Files.notExists(acting.root().resolve(SharedPublication.PENDING))
        || !Files.notExists(acting.root().resolve(ProtectionShareFile.PATH))) {
      throw new ClaimDesign.Refusal("AE4407 Settle the world before preparing activation.");
    }
    return HistoryReads.sharing(
        acting,
        () -> {
          // The enabled reader requires the conversion inventory even for an empty import.
          if (acting.origin().isPresent() && ConversionInventory.read(acting).isEmpty()) {
            throw new ClaimDesign.Refusal(
                ".ae-world/conversion.json", "Missing or invalid conversion inventory.");
          }
          var reads = new StoreReads(acting, StoreReads.IndexMode.WHOLE);
          var history = checkedHistory(acting, reads);
          var index = checkedIndex(acting, reads, history);
          var ownership = SharedRefresh.prepareActivation(acting, index, history);
          historyChecked.run();
          return checkedActivationDesign(acting, ownership);
        });
  }

  /// Binding fixes every protection box and allowance before lowering or solved-state checks.
  private static Activation checkedActivationDesign(
      OpenedWorld acting, SharedRefresh.Activation ownership)
      throws EngineIoException, ClaimDesign.Refusal {
    try (var components = new ComponentRegistry.Session().inspect(acting)) {
      if (components.outcome() instanceof Outcome.Refused<Loaded> refused) {
        throw activationFailure(acting, Map.of(), refused.findings());
      }
      var loaded = ((Outcome.Done<Loaded>) components.outcome()).value();
      var kinds = loaded.kinds();
      var libraries = List.copyOf(kinds.libraries().keySet());
      var designs = SiteDirectory.captureDesigns(acting, libraries);
      var data = SiteDirectory.captureData(acting, libraries);
      var binding =
          SiteCheck.inspect(
              acting, designs.effective(), kinds, data.bytes()::containsKey, data.solved());
      var checked =
          SiteKits.read(
              acting.root(),
              binding,
              data.bytes(),
              null,
              declarationsOf(loaded.families()),
              acting);
      if (checked.inspection().outcome() instanceof Outcome.Refused<Site> refused) {
        throw activationFailure(acting, designs.effective(), refused.findings());
      }
      var inputs =
          EditorProjection.inputs(
              designs,
              EditorProjection.registryInputs(components, "world.lock"),
              List.of(),
              EditorProjection.visibleData(acting, checked.data()),
              Set.of());
      var protections = ProtectionShares.seed(acting.assembly(), checked.inspection().outcome());
      return new Activation(
          ((Outcome.Done<ProtectionShares>) protections).value(),
          ownership,
          new ClaimDesign.Inputs(inputs, data.solved()));
    }
  }

  /// A refusal names the enclosing protection even when binding could not produce its box.
  private static ClaimDesign.Refusal activationFailure(
      OpenedWorld acting, Map<String, byte[]> designs, List<Finding> findings) {
    var message = new StringBuilder("AE4407 ").append(acting.assembly());
    for (var finding : findings) {
      message.append(" ").append(finding.place()).append(" ");
      SiteCheck.protectionAt(designs, finding.place())
          .ifPresent(name -> message.append("Protection ").append(name).append(". "));
      message.append(finding.code().text()).append(" ").append(finding.message());
    }
    message
        .append(" Run ae plan --assembly ")
        .append(acting.assembly())
        .append(" --snapshot <hash> --registry <hash>.");
    return new ClaimDesign.Refusal(message.toString(), findings);
  }

  /// Keep the local placement, closed footprint and checked comparison together for review. No plan
  /// or protection file is published here.
  record SharedPlan(
      CompiledPlan local,
      ClaimCoverage.Projection coverage,
      ClaimPlan claims,
      List<List<WriteCell>> units,
      List<String> unplannedCandidates) {
    /// The manifest combines both sets of findings.
    boolean blocking() {
      return local.blocking() || claims.blocked();
    }

    /// Only the locked comparison can supply shared cells and their write order.
    PlanFiles.Built files() {
      return local.sharedFiles(claims, units);
    }
  }

  /// Use the existing world and snapshot locks in writer order. The retained layout selects the
  /// assembly only. Every header used for the comparison must come from this locked read.
  SharedPlan planShared(DigestPrefix snapshot, DigestPrefix registry) throws IOException {
    return lockedShared(snapshot, registry, OptionalInt.empty(), comparison -> comparison);
  }

  /// Stage the shared writes only after the locked comparison has resolved every winner.
  SharedPlan planShared(DigestPrefix snapshot, DigestPrefix registry, int maxCells)
      throws IOException {
    return lockedShared(snapshot, registry, OptionalInt.of(maxCells), comparison -> comparison);
  }

  /// Keep the world and snapshot locks through publication of this exact comparison.
  String publishShared(DigestPrefix snapshot, DigestPrefix registry, FileDurability durability)
      throws IOException {
    return publishShared(snapshot, registry, OptionalInt.empty(), () -> {}, durability)
        .plan()
        .planId();
  }

  /// Publish a staged comparison under the same locks as an unstaged one.
  String publishShared(
      DigestPrefix snapshot, DigestPrefix registry, int maxCells, FileDurability durability)
      throws IOException {
    return publishShared(snapshot, registry, OptionalInt.of(maxCells), () -> {}, durability)
        .plan()
        .planId();
  }

  /// The report must describe the comparison that supplied the published bytes, even on renewal.
  record PublishedShared(Planned plan, SharedPlan comparison) {}

  /// Keep the comparison for review without reopening the assembly or selecting inputs again.
  PublishedShared publishShared(
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      Runnable beforeWrite,
      FileDurability durability)
      throws IOException {
    return lockedShared(
        snapshot,
        registry,
        stage,
        comparison -> {
          var publisher = new PlanPublisher(comparison.claims().acting(), durability);
          return new PublishedShared(publisher.publishShared(comparison, beforeWrite), comparison);
        });
  }

  /// Finish a comparison before dropping either planning lock.
  @FunctionalInterface
  private interface ComparisonWork<T> {
    /// Use the exact comparison supplied by this run.
    T finish(SharedPlan comparison) throws IOException;
  }

  /// A preview must not create first locks. Recheck their absence after the comparison.
  SharedPlan previewShared(DigestPrefix snapshot, DigestPrefix registry, OptionalInt stage)
      throws IOException {
    var opened = sharedAssembly();
    requireShared(opened);
    return ActivationPublication.previewRead(
        opened,
        () ->
            reopenShared(
                opened,
                comparisonWork(
                    snapshot, registry, stage, SharedPublication::read, comparison -> comparison)));
  }

  /// Only a shared world can supply the assembly selected by the caller.
  private OpenedWorld sharedAssembly() throws ClaimDesign.Refusal {
    if (!(layout instanceof OpenedWorld opened)) {
      throw new ClaimDesign.Refusal(
          "AE4407 Expected an assembly in a world with multiple assemblies.");
    }
    return opened;
  }

  /// Keep publication outside the history cache so reuse always sees the stored files.
  private <T> T lockedShared(
      DigestPrefix snapshot, DigestPrefix registry, OptionalInt stage, ComparisonWork<T> work)
      throws IOException {
    return withSharedLocks(
        sharedAssembly(),
        comparisonWork(snapshot, registry, stage, SharedPublication::readCommitted, work));
  }

  /// Preview already holds the publication lock or will recheck its absence. Ordinary planning
  /// needs a separate committed read before it can publish.
  @FunctionalInterface
  private interface PublicationRead {
    /// Read the shares under the caller's lock discipline.
    ProtectionShares read(SharedPublication publication) throws IOException;
  }

  /// Preview and publication compile the same inputs under their respective locks.
  private <T> SharedWork<T> comparisonWork(
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      PublicationRead publication,
      ComparisonWork<T> work) {
    return (views, acting) -> {
      var planner = comparisonPlanner(acting);
      planner.fullHistory = fullHistory;
      var comparison =
          HistoryReads.planning(
              acting,
              () -> planner.compileShared(views, acting, snapshot, registry, stage, publication));
      return work.finish(comparison);
    };
  }

  /// Compare selection and full replay against the same shared inputs in tests.
  Planner fullHistoryForTest() {
    var planner =
        new Planner(Objects.requireNonNull(layout), engineBuild, editorComponents, editorSnapshots);
    planner.fullHistory = true;
    return planner;
  }

  /// Recheck the directory before trusting its sibling. Only the checked rows select candidates.
  static SharedCells.Checked readShared(OpenedWorld opened, String id) throws IOException {
    return withSharedLocks(
        opened, (views, acting) -> readSharedLocked(views, acting, id, OptionalInt.empty()));
  }

  /// Check the selected request, including an offline change, under the same exclusive world lock
  /// as planning. The result describes this read only. A writer must keep the lock through commit.
  static SharedCells.Checked preflightShared(OpenedWorld opened, String id, int stage)
      throws IOException {
    return withSharedLocks(opened, (views, acting) -> preflightShared(views, acting, id, stage));
  }

  /// The apply caller retains the world lock across server checks and receipt preparation.
  public static SharedCells.Checked preflightShared(
      IndexFiles.SharedReadLock lock, String id, int stage) throws IOException {
    return reopenShared(
        lock.world(),
        (views, acting) -> {
          try (var _ =
              lock instanceof IndexFiles.SharedLock
                  ? StoreLocks.sharedPlan(acting)
                  : StoreLocks.previewPlan(acting)) {
            return preflightShared(views, acting, id, stage);
          }
        });
  }

  /// Compare the selected rows with the full history while the caller pins the world and snapshot.
  private static SharedCells.Checked preflightShared(
      List<OpenedWorld> views, OpenedWorld acting, String id, int stage) throws IOException {
    return HistoryReads.sharing(
        acting,
        () -> {
          var checked = readSharedLocked(views, acting, id, OptionalInt.of(stage));
          if (checked.plan().blocking()) {
            throw new ClaimDesign.Refusal("AE4407 " + id + " The plan blocks apply.");
          }
          var reads = new StoreReads(acting, StoreReads.IndexMode.WHOLE);
          var history = checkedHistory(acting, reads);
          var index = checkedIndex(acting, reads, history);
          SharedCells.checkCurrent(acting, checked, index, history, stage);
          return checked;
        });
  }

  /// Keep the same world lock across the second design read and the offline decision.
  static Optional<StoredReceipt> refreshShared(
      OpenedWorld opened, String id, String server, FileDurability durability) throws IOException {
    try (var lock = IndexFiles.sharedLock(opened, durability)) {
      return refreshShared(lock, id, server, new ReceiptStore.Review(Optional.empty()));
    }
  }

  /// Recheck the offline decision under the caller's lock and retain its live inspection.
  public static Optional<StoredReceipt> refreshShared(
      IndexFiles.SharedLock lock, String id, String server, ReceiptStore.Review review)
      throws IOException {
    return withSharedWorld(
        lock.world(),
        (views, acting) -> {
          var checked = readSharedLocked(views, acting, id, OptionalInt.of(0));
          var reads = new StoreReads(acting, StoreReads.IndexMode.WHOLE);
          var history = checkedHistory(acting, reads);
          var index = checkedIndex(acting, reads, history);
          var change = SharedRefresh.prepare(acting, checked, index, history, server, review);
          return change.isEmpty()
              ? Optional.empty()
              : Optional.of(lock.commit(change.orElseThrow(), new SharedRefresh()));
        });
  }

  /// Keep the lock from the second coverage read through publication of the prepared directory.
  static StoredReceipt prepareSharedWrite(
      OpenedWorld opened, String id, OptionalInt stage, ApplyPreparation preparation)
      throws IOException {
    try (var lock = IndexFiles.sharedLock(opened, FileDurability.SYSTEM)) {
      return prepareSharedWrite(lock, id, stage, preparation);
    }
  }

  /// The sender retains the world lock beyond the lifetime of the snapshot and publication reads.
  public static StoredReceipt prepareSharedWrite(
      IndexFiles.SharedLock lock, String id, OptionalInt stage, ApplyPreparation preparation)
      throws IOException {
    return withSharedWorld(
        lock.world(), (views, acting) -> prepareSharedWrite(views, acting, id, stage, preparation));
  }

  /// Allocate the transaction key only after the selected request and its prior claims agree.
  private static StoredReceipt prepareSharedWrite(
      List<OpenedWorld> views,
      OpenedWorld acting,
      String id,
      OptionalInt stage,
      ApplyPreparation preparation)
      throws IOException {
    var checked = readSharedLocked(views, acting, id, OptionalInt.of(stage.orElse(0)));
    var reads = new StoreReads(acting, StoreReads.IndexMode.WHOLE);
    var history = checkedHistory(acting, reads);
    var index = checkedIndex(acting, reads, history);
    var request =
        checked
            .plan()
            .request(stage)
            .orElseThrow(
                () -> new ClaimDesign.Refusal("AE4407 " + id + " Expected a checked write stage."));
    var evidence =
        SharedCells.writeEvidence(
            acting, checked, index, history, stage, preparation.units(request));
    var releases = ReceiptPlan.releaseChunks(index.in(acting.dimension()), request.releases());
    var inputs = preparation.inputs(request, releases, preparation.supports(request));
    return new ReceiptStore(acting)
        .prepareSharedWrite(
            inputs, stage, preparation.review(), preparation.builder(request), evidence);
  }

  /// Reopen the durable result or the all-skipped proposal against the index before publishing.
  public static StoredReceipt publishSharedWrite(IndexFiles.SharedLock lock, StoredReceipt done)
      throws IOException {
    var acting = lock.world();
    var reads = new StoreReads(acting, StoreReads.IndexMode.WHOLE);
    var history = checkedHistory(acting, reads);
    if (history.isEmpty() || !history.getLast().equals(done)) {
      throw new ClaimDesign.Refusal(done.id(), "Expected the durable result.");
    }
    var index = checkedIndex(acting, reads, history);
    return lock.commit(SharedRefresh.write(acting, index, history, done), new SharedRefresh());
  }

  /// Recovery needs only the world identity, the receipt chain and the journal.
  static void recoverSharedRefresh(OpenedWorld opened) throws IOException {
    try (var lock = IndexFiles.sharedLock(opened, FileDurability.SYSTEM)) {
      var sent = lock.recover(new SharedRefresh());
      if (sent.isPresent()) {
        throw new ClaimDesign.Refusal(
            sent.orElseThrow().id(), "Settle the sent transaction first.");
      }
    }
  }

  /// Both callers hold the world and snapshot locks while reading the publication.
  private static SharedCells.Checked readSharedLocked(
      List<OpenedWorld> views, OpenedWorld acting, String id, OptionalInt stage)
      throws IOException {
    requireSettled(views);
    try (var _ = StoreLocks.readPublication(acting)) {
      var published = new SharedPublication(acting, FileDurability.SYSTEM).read();
      var files = SharedCells.files(acting, id, PlanReader.Location.PUBLISHED);
      var checked = SharedCells.checked(acting, id, files);
      var positions = new TreeSet<Position>();
      for (var row : checked.rows()) positions.add(row.at());
      verifyCoverage(acting, PlanFiles.manifest(files), positions, views);
      var units = checked.plan().cells().units();
      if (stage.isPresent()) {
        int selected = stage.getAsInt();
        int count = checked.plan().staging().map(split -> split.stages().size()).orElse(0);
        if (selected < 0 || selected >= Math.max(1, count)) {
          throw new ClaimDesign.Refusal("AE4407 " + id + " Invalid stage " + selected + ".");
        }
        if (count > 0) units = checked.plan().stageUnits(selected);
      }
      var writes =
          units.stream()
              .flatMap(List::stream)
              .map(cell -> cell.at())
              .collect(Collectors.toCollection(LinkedHashSet::new));
      published.checkWrites(acting, checked.rows(), writes, Map.of());
      return checked;
    }
  }

  /// Recheck the current inputs without loading extensions or solving any candidate.
  static void verifyCoverage(
      OpenedWorld acting, byte[] manifest, Set<Position> positions, List<OpenedWorld> views)
      throws IOException {
    CoverageProof.verify(
        acting,
        manifest,
        positions,
        views,
        (view, plan, missing) -> ClaimInputs.read(view, plan.snapshot(), plan.registry(), missing));
  }

  /// Use the same world and snapshot lock order for compilation and disk checks.
  @FunctionalInterface
  private interface SharedWork<T> {
    /// Select from the views reopened while holding the world lock.
    T run(List<OpenedWorld> views, OpenedWorld acting) throws IOException;
  }

  /// Reopen all headers under the world lock before pinning this assembly's inputs.
  private static <T> T withSharedLocks(OpenedWorld opened, SharedWork<T> work) throws IOException {
    requireShared(opened);
    try (var _ = IndexFiles.planningLock(opened)) {
      return withSharedWorld(opened, work);
    }
  }

  /// Select a fresh view under the caller's exclusive world lock.
  private static <T> T withSharedWorld(OpenedWorld opened, SharedWork<T> work) throws IOException {
    return reopenShared(
        opened,
        (views, acting) -> {
          try (var _ = StoreLocks.sharedPlan(acting)) {
            return work.run(views, acting);
          }
        });
  }

  /// Refuse the wrong format before acquiring a writer lock.
  private static void requireShared(OpenedWorld opened) throws ClaimDesign.Refusal {
    if (!opened.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new ClaimDesign.Refusal(
          "AE4407 Expected an assembly in a world with multiple assemblies.");
    }
  }

  /// Reopen the inventory inside the caller's lock interval before using the selected assembly.
  private static <T> T reopenShared(OpenedWorld opened, SharedWork<T> work) throws IOException {
    var views = OpenedWorld.readAll(opened.root());
    var acting =
        views.stream()
            .filter(view -> view.assembly().equals(opened.assembly()))
            .findFirst()
            .orElseThrow(() ->
                new ClaimDesign.Refusal("AE4407 Missing assembly " + opened.assembly() + "."));
    if (!acting.world().equals(opened.world())
        || !acting.features().equals(opened.features())
        || !acting.dimension().equals(opened.dimension())) {
      throw new ClaimDesign.Refusal("AE4407 The world changed. Reopen " + acting.assembly() + ".");
    }
    return work.run(views, acting);
  }

  /// A plan check and a new comparison both need a settled world. During compilation the receipt
  /// scan shares its reads with the ownership and claim checks.
  private static void requireSettled(List<OpenedWorld> views) throws IOException {
    Optional<PendingOperation> pending;
    try {
      pending = PendingOperation.readAll(views);
    } catch (PendingOperation.InvalidReceipt invalid) {
      // The settlement reader includes the path in its message for callers without a file field.
      var path = invalid.path();
      throw new ClaimDesign.Refusal(path, invalid.reason().substring(path.length() + 1));
    } catch (NoSuchFileException missing) {
      var path = Path.of(Objects.requireNonNull(missing.getFile()));
      throw new ClaimDesign.Refusal(
          SiteDirectory.relative(views.getFirst().root(), path), "Missing history evidence.");
    }
    if (pending.isPresent()) {
      throw new ClaimDesign.Refusal(
          "AE4407 " + pending.orElseThrow().path() + " requires ae world settle.");
    }
  }

  /// Select the snapshot and registrations once. A candidate binds its own files against those
  /// inputs, without a foreign solve or a second selection by prefix.
  private SharedPlan compileShared(
      List<OpenedWorld> views,
      OpenedWorld acting,
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      PublicationRead publication)
      throws IOException {
    var history = ClaimCoverage.planning(acting);
    if (fullHistory) history.full();
    var published = publication.read(new SharedPublication(acting, FileDurability.SYSTEM));
    var inputs = StoredInputs.load(new SnapshotStore(acting), snapshot, registry);
    if (inputs instanceof Outcome.Refused<StoredInputs.Loaded> refused)
      throw unproved(acting, refused);
    var stored = ((Outcome.Done<StoredInputs.Loaded>) inputs).value();
    try (var inspection = editorComponents.inspect(acting)) {
      var compiling = claimInputs(acting, snapshot, stored, inspection);
      var capture = captureClaims(acting, compiling);
      var source = capture.source();
      var compiled = capture.site();
      var binding =
          solvedBinding(
              source.inspection(), source.metadata(), compiled, compiling.components(), acting);
      var reads = new StoreReads(acting, history);
      var prepared =
          prepareCells(compiling, compiled, source.data(), source.kits(), binding, reads);
      var families = declarationsOf(compiling.components().families());
      var design =
          lower(
                  compiling,
                  compiled,
                  prepared.checked(),
                  families,
                  prepared.declared().rules().settings())
              .requireFresh(acting)
              .captured(capture.inputs());
      var candidates = new TreeMap<String, ProtectionShare>(CodePointOrder.INSTANCE);
      candidates.put(acting.assembly(), ProtectionShare.from(acting.assembly(), compiled));
      var projection =
          history.project(
              views,
              design,
              view -> {
                var candidate = comparisonPlanner(view).readClaimDesign(view, compiling, reads);
                candidates.put(
                    view.assembly(),
                    ProtectionShare.from(view.assembly(), candidate.input().site()));
                return candidate;
              });
      var claims = ClaimPlan.compare(projection, design, history.index());
      var writes =
          claims.cells().stream()
              .filter(WriteCell.class::isInstance)
              .map(cell -> Coordinates.toSync(cell.at()))
              .collect(Collectors.toCollection(LinkedHashSet::new));
      published.checkWrites(acting, claims.rows(), writes, candidates);
      var placement = placeDesign(compiling, compiled, prepared, design, claims.restored());
      HistoryReads.finishPlanning();
      var result = planOutcome(compiling, prepared.source(), placement);
      captureSharedFindings(acting, compiling, capture, placement, result);
      if (result instanceof Outcome.Refused<CompiledPlan> refused) throw unproved(acting, refused);
      var units = sharedOrder(stored, families, claims);
      if (stage.isPresent()) {
        if (stage.getAsInt() < Staging.MIN_CELLS || stage.getAsInt() > Staging.MAX_CELLS) {
          throw new ClaimDesign.Refusal("AE5260 Invalid maximum stage size.");
        }
        var split = Staging.split(stage.getAsInt(), units);
        if (split instanceof Outcome.Refused<Staging> refused) {
          var finding = refused.findings().getFirst();
          throw new ClaimDesign.Refusal("AE5260 " + finding.message(), refused.findings());
        }
        claims = claims.staged(((Outcome.Done<Staging>) split).value(), units, stored.registry());
      }
      return new SharedPlan(
          ((Outcome.Done<CompiledPlan>) result).value(),
          projection,
          claims,
          units,
          published.unplannedCandidates(candidates.keySet()));
    } catch (UncheckedIOException failure) {
      throw failure.getCause();
    }
  }

  /// The locked assembly and its candidates have separate component inputs but report to the same
  /// command.
  private Planner comparisonPlanner(OpenedWorld view) {
    return new Planner(
        view, engineBuild, new ComponentRegistry.Session(), new SnapshotCache(), sharedFindings);
  }

  /// Retain the actual placement diagnostics, including downgrades, without lowering again.
  private void captureSharedFindings(
      OpenedWorld acting,
      Compiling compiling,
      ClaimCapture capture,
      Placement placement,
      Outcome<CompiledPlan> result) {
    var consumer = sharedFindings;
    if (consumer == null) return;
    if (result instanceof Outcome.Done<CompiledPlan> done && done.value().findings().isEmpty())
      return;
    var evidence =
        new SiteCompilation(
            result,
            placement.solved(),
            Optional.of(capture.site()),
            placement.lowered(),
            Optional.empty(),
            Optional.empty());
    var compiled = compilation(compiling, capture.designs(), capture.source(), evidence);
    consumer.accept(EditorProjection.of(compiled, acting));
  }

  /// Preserve the failing companion path when ownership and history disagree.
  private static List<StoredReceipt> checkedHistory(OpenedWorld acting, StoreReads reads)
      throws IOException {
    var receipts = reads.checked();
    if (receipts instanceof Outcome.Refused<List<StoredReceipt>> refused)
      throw unproved(acting, refused);
    return ((Outcome.Done<List<StoredReceipt>>) receipts).value();
  }

  /// A shared comparison needs the whole index, including positions outside the plan.
  private static IndexView checkedIndex(
      OpenedWorld acting, StoreReads reads, List<StoredReceipt> history) throws IOException {
    var ownership = reads.sharedIndex(acting, history);
    if (ownership instanceof Reading.Refused<IndexView> refused) {
      var reason = refused.refusal();
      throw new ClaimDesign.Refusal(
          "AE4407 " + reason.file().orElse(IndexReader.directory(acting)) + " " + reason.reason());
    }
    var index = ((Reading.Accepted<IndexView>) ownership).value();
    if (index.manifest().heads().isPresent())
      HistoryInventory.verifyChecked(acting, index, history, null);
    return index;
  }

  /// A release can expose a foreign block or restore the original outside today's bounds.
  private static List<List<WriteCell>> sharedOrder(
      StoredInputs.Loaded stored, FamilyDeclarations families, ClaimPlan claims)
      throws ClaimDesign.Refusal {
    var snapshot = stored.snapshot();
    var capture =
        new WriteOrder.Capture(
            snapshot.minY() + snapshot.height() - 1, WorldFaults.view(snapshot)::read);
    var writes =
        claims.cells().stream()
            .filter(WriteCell.class::isInstance)
            .map(WriteCell.class::cast)
            .toList();
    return switch (WriteOrder.of(
        writes, stored.registry(), fallingBlocks(families.physics()), capture)) {
      case WriteOrder.Result.Ordered(var units) -> units;
      case WriteOrder.Result.Refused(var cause, var support) ->
          throw new ClaimDesign.Refusal("AE4407 " + support.at() + " " + cause.text());
    };
  }

  /// The designs and data files of an editor compile, with the text of each open kit and any
  /// proposed solved files in place of those on disk.
  private SiteDirectory.Opened editorSources(List<String> libraries, Map<String, byte[]> buffers)
      throws EngineIoException {
    var opened =
        layout == null
            ? SiteDirectory.captureOpen(site, libraries, buffers)
            : SiteDirectory.captureOpen(layout, libraries, buffers);
    var data = opened.data().with(proposed);
    return new SiteDirectory.Opened(
        opened.designs(), layout == null ? data : SolutionBindings.capture(layout, data));
  }

  /// Plans the site against the stored snapshot and the stored registry dump the prefixes name,
  /// with the components and block packs its `ae.lock` locks. A stored file that cannot be used, a
  /// load with a finding, including a finding of the block pack data, or a finding of the language
  /// stages, refuses the plan and writes nothing: the first leaves no cell content to plan from,
  /// the second no element kinds to bind against and no payload, and the third no site, so no model
  /// hash. A receipt store or a part of the ownership index that its reader refuses refuses the
  /// plan too, as does a write order that would take support away too early. A finding of a single
  /// element's cells, an element that cannot be lowered, or a stored snapshot of another dimension
  /// than the site's, is published with a plan that blocks. Once its elements are lowered, a plan
  /// in which an element waits for a solve is refused instead, with every finding of its cells, and
  /// nothing is written, whatever the ownership index or the write order would have refused.
  ///
  /// A lowerer that fails in any other way ends the plan by throwing, before anything is written.
  /// The plan is made without `--stage`, so it has no `stages.json`.
  public Outcome<Planned> plan(DigestPrefix snapshot, DigestPrefix registry)
      throws EngineIoException {
    return plan(snapshot, registry, () -> {});
  }

  /// Plans the site as [#plan(DigestPrefix, DigestPrefix)] does, and runs `beforeWrite` once, on
  /// the calling thread, after the compile and before the first file is written. A compile that
  /// refuses or throws never runs it.
  public Outcome<Planned> plan(DigestPrefix snapshot, DigestPrefix registry, Runnable beforeWrite)
      throws EngineIoException {
    // The lock comes before the snapshot is selected, and a plan that is written stands whatever
    // its release does.
    return planUnderLock(() -> compile(snapshot, registry), beforeWrite);
  }

  /// Plans the site as [#plan(DigestPrefix, DigestPrefix)] does, made with `--stage` and the most
  /// cells of a stage given by `stage`. Such a plan has a `stages.json`, unless a unit fits in no
  /// stage, which refuses the plan with `AE5260` and writes nothing. A plan in which an element
  /// waits for a solve is refused as the plan without `--stage` is, before it is split.
  public Outcome<Planned> plan(DigestPrefix snapshot, DigestPrefix registry, int stage)
      throws EngineIoException {
    return plan(snapshot, registry, stage, () -> {});
  }

  /// Plans the site as [#plan(DigestPrefix, DigestPrefix, int)] does, and runs `beforeWrite` as
  /// [#plan(DigestPrefix, DigestPrefix, Runnable)] does.
  public Outcome<Planned> plan(
      DigestPrefix snapshot, DigestPrefix registry, int stage, Runnable beforeWrite)
      throws EngineIoException {
    return planUnderLock(() -> compile(snapshot, registry, stage), beforeWrite);
  }

  /// Project the already compiled plan for the caller, without a second read or compile.
  public Outcome<Planned> plan(
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      Runnable beforeWrite,
      Consumer<EditorResult> capture)
      throws EngineIoException {
    return planUnderLock(
        () -> {
          var store = layout == null ? new SnapshotStore(site) : new SnapshotStore(layout);
          var selection =
              StoredInputs.select(
                  store, new EditorInputs(Optional.of(snapshot), Optional.of(registry)));
          var compiled = compileSelected(snapshot, stage, selection);
          if (compiled.outcome() instanceof Outcome.Refused<CompiledPlan>
              || !((Outcome.Done<CompiledPlan>) compiled.outcome()).value().findings().isEmpty()) {
            capture.accept(
                EditorProjection.of(
                    compiled,
                    EditorStatus.planned(selection, compiled),
                    selection,
                    layout,
                    missingDataInventory(compiled)));
          }
          return compiled.outcome();
        },
        beforeWrite);
  }

  /// Only a refused data reference needs the editor's candidate names. Keep the ordinary plan's
  /// reads and decisions intact, and never read unrelated file contents to explain a refusal.
  private List<String> missingDataInventory(Compilation compiled) {
    if (!(compiled.outcome() instanceof Outcome.Refused<CompiledPlan> refused)
        || refused.findings().stream()
            .noneMatch(f -> f.code() == Code.DATA_FILE && f.cause() == Cause.MISSING)) {
      return List.of();
    }
    var libraries = List.copyOf(compiled.metadata().orElseThrow().libraries().keySet());
    try {
      var paths =
          SiteDirectory.dataPaths(site, layout == null ? site : layout.assemblyRoot(), libraries);
      paths.addAll(compiled.data().orElseThrow().keySet());
      return paths.stream()
          .map(this::visiblePath)
          .distinct()
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (EngineIoException unavailable) {
      // An incomplete listing cannot establish a unique correction. Keep the original refusal.
      return List.of();
    }
  }

  /// Read both selectors once, retaining which input refused even if neither could be loaded.
  private Compilation compileSelected(
      DigestPrefix snapshot, OptionalInt stage, StoredInputs.Selection selection)
      throws EngineIoException {
    if (selection.loaded().isEmpty()) return refused(selection.findings());
    var loaded = selection.loaded().orElseThrow();
    if (stage.isPresent()) return components(snapshot, loaded, stage.getAsInt());
    return components(
        snapshot,
        loaded,
        Map.of(),
        CompileMode.PLAN,
        new Sources(loadComponents(), List.of(), null));
  }

  /// Delay reading the selected inputs until the shared history is known to be settled.
  @FunctionalInterface
  private interface PlanWork {
    /// Compile the selected snapshot and registry with the requested staging.
    Outcome<CompiledPlan> compile() throws EngineIoException;
  }

  /// World planning and publication take the ownership lock before the snapshot lock. Editor and
  /// solve reads bypass this writer preflight.
  private Outcome<Planned> planUnderLock(PlanWork work, Runnable beforeWrite)
      throws EngineIoException {
    var world = layout;
    if (world == null) {
      try (StoreLocks.Hold lock = StoreLocks.plan(site)) {
        return lock.keeping(publish(work.compile(), beforeWrite));
      }
    }
    // A retained writer must refuse an edited dimension before creating even the lock files.
    var headers = SiteDirectory.captureHeaders(world, Map.of());
    if (headers.dimension(world).filter(d -> !world.dimension().equals(d)).isPresent()) {
      return changedDimension(world);
    }
    try (var _ = IndexFiles.lock(world);
        var lock = StoreLocks.plan(world)) {
      var pending = PendingOperation.preflight(world);
      if (pending.isPresent()) return new Outcome.Refused<>(List.of(pending.orElseThrow()));
      return lock.keeping(publish(work.compile(), beforeWrite));
    }
  }

  /// Report the assembly that needs to be reopened before planning.
  private static Outcome<Planned> changedDimension(WorldView layout) {
    return new Outcome.Refused<>(
        List.of(
            new Finding.Plain(
                Code.SYNTAX,
                Cause.UNEXPECTED_CHARACTER,
                new Place.WholeFile(layout.assembly() + "/assembly.ae"),
                "The assembly dimension changed. Reopen the world before planning.")));
  }

  /// Produces the bytes of a successful compile and publishes them, and forwards any refusal. The
  /// bytes are produced before `beforeWrite` runs, so a fault in producing them never runs it.
  private Outcome<Planned> publish(Outcome<CompiledPlan> compiled, Runnable beforeWrite)
      throws EngineIoException {
    return switch (compiled) {
      case Outcome.Refused<CompiledPlan> refused -> refused.refusedAs();
      case Outcome.Done<CompiledPlan> done -> {
        // The header can change between the writer preflight and the actual design capture.
        if (layout != null && !layout.dimension().equals(done.value().site().dimension())) {
          yield changedDimension(layout);
        }
        PlanFiles.Built files = done.value().files();
        byte[] protections = ProtectionsFile.of(done.value().site());
        beforeWrite.run();
        var publisher = layout == null ? new PlanPublisher(site) : new PlanPublisher(layout);
        var planned = publisher.publish(files, protections);
        yield new Outcome.Done<>(planned.withUnchanged(done.value().unchanged()));
      }
    };
  }

  /// The ordinary outcome and the source metadata retained once binding succeeds.
  record Compilation(
      Outcome<CompiledPlan> outcome,
      Optional<List<SiteCheck.BoundElement>> elements,
      Map<String, Map<String, SolveState>> solved,
      List<EditorResult.Setting> settings,
      Optional<Site> site,
      Optional<List<Lowered>> lowered,
      Optional<SiteDirectory.Capture> designs,
      Optional<StoredInputs.Loaded> stored,
      Optional<Map<String, byte[]>> data,
      Optional<Map<String, List<EditorCells.Cell>>> cells,
      Optional<LazyDesign> design,
      Optional<List<EditorResult.Input>> inputs,
      Optional<EditorResult.Metadata> metadata,
      List<EditorResult.Input> registryInputs,
      Optional<EditorResult.RegisteredLoad> registeredLoad,
      Optional<FamilyDeclarations> families) {}

  /// Compiles the site as [#plan(DigestPrefix, DigestPrefix)] does, and writes nothing: no plan and
  /// no protections.
  Outcome<CompiledPlan> compile(DigestPrefix snapshot, DigestPrefix registry)
      throws EngineIoException {
    return compile(snapshot, registry, Map.of());
  }

  /// Compiles against effective design bytes, without writing the buffers or the plan.
  Outcome<CompiledPlan> compile(
      DigestPrefix snapshot, DigestPrefix registry, Map<String, byte[]> buffers)
      throws EngineIoException {
    return compile(snapshot, registry, buffers, CompileMode.PLAN).outcome();
  }

  /// Compiles without publishing and retains a successful binding even on a later refusal.
  Compilation compileForEditor(
      DigestPrefix snapshot, DigestPrefix registry, Map<String, byte[]> buffers)
      throws EngineIoException {
    return compile(snapshot, registry, buffers, CompileMode.EDITOR);
  }

  /// Compiles without publishing and projects the retained inputs and bound elements for an editor.
  public EditorResult editor(
      DigestPrefix snapshot, DigestPrefix registry, Map<String, byte[]> buffers)
      throws EngineIoException {
    return editor(new EditorInputs(Optional.of(snapshot), Optional.of(registry)), buffers);
  }

  /// Compiles for an editor with whichever stored files are selected and usable.
  ///
  /// When both stored files are selected and read, the compile is the one `ae plan` makes, and its
  /// findings are the plan's. Otherwise it runs every check that needs no stored snapshot: the
  /// components, binding, the reads of the bound elements, and the registry merges when a registry
  /// dump was read. The findings of a selected file that cannot be read come first, and that file
  /// counts as unavailable to the checks that need it, rather than being replaced by another.
  public EditorResult editor(EditorInputs selected, Map<String, byte[]> buffers)
      throws EngineIoException {
    var captured = new LinkedHashMap<String, byte[]>();
    buffers.forEach((path, bytes) -> captured.put(path, bytes.clone()));
    try (ComponentRegistry.Inspection inspection = inspectComponents()) {
      var sources = editorSources(inspection, captured);
      var selection = StoredInputs.select(editorStore(sources.opened(), captured), selected);
      return editor(selection, captured, sources);
    }
  }

  /// Run the checks available for this selection and project the same captured files in either
  /// case.
  private EditorResult editor(
      StoredInputs.Selection selection, Map<String, byte[]> captured, Sources sources)
      throws EngineIoException {
    var registry = selection.registryInput().map(StoredInputs.RegistryInput::registry).orElse(null);
    Optional<StoredInputs.Loaded> loaded = selection.loaded();
    if (loaded.isPresent()) {
      Compilation compilation =
          components(
              selection.snapshot().orElseThrow().selector(),
              loaded.orElseThrow(),
              captured,
              CompileMode.EDITOR,
              sources);
      EditorResult planned =
          EditorProjection.of(
              compilation, EditorStatus.planned(selection, compilation), selection, layout);
      return OpenKits.read(
          site,
          layout,
          planned,
          captured,
          visibleData(compilation.data().orElse(Map.of())),
          registry,
          compilation.families().orElse(null));
    }
    SourceOnly checked = sourceOnly(selection, sources);
    return OpenKits.read(
        site,
        layout,
        EditorProjection.of(checked, selection, layout),
        captured,
        visibleData(checked.captured().data().orElse(Map.of())),
        registry,
        checked.families().orElse(null));
  }

  /// Reads what an editor compile of the buffers with the selected stored files would read, without
  /// loading a component: the designs with the buffers overlaid and their disk bytes, the lock and
  /// the jars it names, the data files and the selected stored files that can be read. The
  /// libraries are those the lock names, which is what a load keeps when it reads the same lock.
  public EditorCapture capture(EditorInputs selected, Map<String, byte[]> buffers)
      throws EngineIoException {
    var captured = new LinkedHashMap<String, byte[]>();
    buffers.forEach((path, bytes) -> captured.put(path, bytes.clone()));
    List<String> libraries =
        (layout == null ? LockedLibraries.paths(site) : LockedLibraries.paths(layout))
            .orElse(List.of());
    var opened = editorSources(libraries, captured);
    var designs = opened.designs();
    var data = opened.data().bytes();
    List<EditorResult.Input> registryInputs =
        layout == null
            ? EditorProjection.registryInputs(LockedJars.read(site))
            : EditorProjection.registryInputs(LockedJars.read(layout), "world.lock");
    StoredInputs.Selection selection = StoredInputs.select(editorStore(opened, captured), selected);
    List<EditorResult.Input> inputs =
        EditorProjection.inputs(
            designs,
            registryInputs,
            EditorProjection.stored(selection),
            visibleData(data),
            Set.of());
    EditorResult parsed = EditorProjection.parsed(designs, registryInputs, inputs);
    return new EditorCapture(
        inputs, OpenKits.unjudged(site, layout, parsed, captured, visibleData(data)));
  }

  /// Judges a selector of a stored file of a kind without compiling, by the rules of `ae plan`.
  public static StoredResolution resolve(Path site, StoredKind kind, DigestPrefix selector)
      throws EngineIoException {
    return StoredInputs.resolve(site, kind, selector);
  }

  /// Judge a selector in the shared world store without opening a writer.
  public static StoredResolution resolve(WorldView layout, StoredKind kind, DigestPrefix selector)
      throws EngineIoException {
    return StoredInputs.resolve(layout, kind, selector, Map.of());
  }

  /// Resolve a snapshot without loading a component or selecting any other input.
  public static StoredResolution resolveSnapshot(
      WorldView layout, DigestPrefix selector, Map<String, byte[]> buffers)
      throws EngineIoException {
    return StoredInputs.resolve(layout, StoredKind.SNAPSHOT, selector, buffers);
  }

  /// A refused load leaves no designs to bind, but the header still governs snapshot selection.
  private SnapshotStore editorStore(
      SiteDirectory.@Nullable Opened opened, Map<String, byte[]> buffers) throws EngineIoException {
    if (layout == null) return new SnapshotStore(site, editorSnapshots);
    var designs = opened == null ? SiteDirectory.captureHeaders(layout, buffers) : opened.designs();
    return new SnapshotStore(layout, editorSnapshots, designs);
  }

  /// A plan reads its designs after checking registry merges. An editor retains them with the load.
  private record Sources(
      Outcome<Loaded> outcome,
      List<EditorResult.Input> registryInputs,
      SiteDirectory.@Nullable Opened opened) {}

  /// Capture the libraries selected by this load once for snapshot selection and binding.
  private Sources editorSources(
      ComponentRegistry.Inspection inspection, Map<String, byte[]> buffers)
      throws EngineIoException {
    var inputs =
        layout == null
            ? EditorProjection.registryInputs(inspection)
            : EditorProjection.registryInputs(inspection, "world.lock");
    var outcome = inspection.outcome();
    if (outcome instanceof Outcome.Done<Loaded> done) {
      var libraries = List.copyOf(done.value().kinds().libraries().keySet());
      return new Sources(outcome, inputs, editorSources(libraries, buffers));
    }
    return new Sources(outcome, inputs, null);
  }

  private ComponentRegistry.Inspection inspectComponents() throws EngineIoException {
    return layout == null ? editorComponents.inspect(site) : editorComponents.inspect(layout);
  }

  private Outcome<Loaded> loadComponents() throws EngineIoException {
    return layout == null ? ComponentRegistry.load(site) : ComponentRegistry.load(layout);
  }

  /// Project local data keys to visible editor input identities.
  private Map<String, byte[]> visibleData(Map<String, byte[]> data) {
    return EditorProjection.visibleData(layout, data);
  }

  /// Choose the language grammar from the explicitly selected root.
  private SiteCheck.Inspection bindSources(
      Map<String, byte[]> designs,
      Kinds kinds,
      Predicate<String> dataFile,
      List<SolvedFiles.Entry> solved) {
    return layout == null
        ? SiteCheck.inspect(designs, kinds, dataFile, solved)
        : SiteCheck.inspect(layout, designs, kinds, dataFile, solved);
  }

  /// Local data members and library files have different owner roots.
  private Path dataRoot(String path) {
    var world = layout;
    return world != null && path.startsWith("data/") ? world.assemblyRoot() : site;
  }

  private String visiblePath(String path) {
    return layout == null ? path : SiteDirectory.dataPath(layout, path);
  }

  /// What the checks that need no stored snapshot found.
  ///
  /// @param findings the findings in pipeline order: unreadable stored files, components, merges,
  ///   binding and reads
  /// @param families what the block packs declare, when the components loaded
  /// @param merges the merge findings, when a registry dump was read and the components loaded
  /// @param site the bound site, when binding succeeded
  /// @param unknownReads the findings of the bound extension elements whose reads cannot be read
  /// @param captured the designs, bound elements, inputs and kinds the checks captured
  record SourceOnly(
      List<Finding> findings,
      Optional<FamilyDeclarations> families,
      Optional<List<Finding>> merges,
      Optional<Site> site,
      List<Finding> unknownReads,
      Captured captured) {
    SourceOnly {
      findings = List.copyOf(findings);
      merges = merges.map(List::copyOf);
      unknownReads = List.copyOf(unknownReads);
    }

    /// Whether the components loaded.
    boolean components() {
      return families.isPresent();
    }
  }

  /// What a source-only compile captured for the editor.
  ///
  /// @param designs the effective design bytes, once the components loaded
  /// @param elements the bound elements, when binding reached them
  /// @param inputs the captured input identities, once the components loaded
  /// @param metadata the kinds and registry block ids, copied while the components were loaded
  /// @param registryInputs the lock and jars, including a refused load
  record Captured(
      Optional<SiteDirectory.Capture> designs,
      Optional<List<SiteCheck.BoundElement>> elements,
      Map<String, Map<String, SolveState>> solved,
      List<EditorResult.Setting> settings,
      Optional<List<EditorResult.Input>> inputs,
      Optional<EditorResult.Metadata> metadata,
      List<EditorResult.Input> registryInputs,
      Optional<EditorResult.RegisteredLoad> registeredLoad,
      Optional<Map<String, byte[]>> data) {
    /// Copies the captured collections.
    Captured {
      elements = elements.map(List::copyOf);
      settings = List.copyOf(settings);
      inputs = inputs.map(List::copyOf);
      registryInputs = List.copyOf(registryInputs);
    }
  }

  /// Runs the checks that need no stored snapshot.
  private SourceOnly sourceOnly(StoredInputs.Selection selection, Sources sources)
      throws EngineIoException {
    var registry = selection.registryInput().map(StoredInputs.RegistryInput::registry);
    List<EditorResult.Input> registryInputs = sources.registryInputs();
    var findings = new ArrayList<Finding>(selection.findings());

    if (sources.outcome() instanceof Outcome.Refused<Loaded> refused) {
      findings.addAll(refused.findings());
      var captured =
          new Captured(
              Optional.empty(),
              Optional.empty(),
              Map.of(),
              List.of(),
              Optional.empty(),
              Optional.empty(),
              registryInputs,
              Optional.empty(),
              Optional.empty());
      return new SourceOnly(
          findings, Optional.empty(), Optional.empty(), Optional.empty(), List.of(), captured);
    }

    Loaded components = ((Outcome.Done<Loaded>) sources.outcome()).value();
    Optional<List<Finding>> merges =
        registry.map(dump -> ComponentRegistry.checkMerges(components.families(), dump));
    merges.ifPresent(findings::addAll);
    List<String> blockIds = registry.map(EditorProjection::blockIds).orElse(List.of());
    var blockStates =
        registry.map(EditorProjection::blockStates).orElse(EditorResult.BlockStates.NONE);
    return bind(
        selection,
        components,
        java.util.Objects.requireNonNull(sources.opened()),
        new Before(registryInputs, findings, merges, blockIds, blockStates));
  }

  /// What the source-only compile found before binding.
  ///
  /// @param registryInputs the lock and jars the components were loaded from
  /// @param findings the findings so far, to which binding and the reads add
  /// @param merges the merge findings, when a registry dump was read
  /// @param blockIds the registry dump's block ids, empty without one
  /// @param blockStates the registry dump's block properties, none without one
  private record Before(
      List<EditorResult.Input> registryInputs,
      List<Finding> findings,
      Optional<List<Finding>> merges,
      List<String> blockIds,
      EditorResult.BlockStates blockStates) {
    /// Copies the lists so binding adds to its own.
    private Before {
      registryInputs = List.copyOf(registryInputs);
      findings = List.copyOf(findings);
      merges = merges.map(List::copyOf);
      blockIds = List.copyOf(blockIds);
    }
  }

  /// Binds the captured designs and checks the reads of the bound extension elements.
  private SourceOnly bind(
      StoredInputs.Selection selection,
      Loaded components,
      SiteDirectory.Opened opened,
      Before before)
      throws EngineIoException {
    List<EditorResult.Input> registryInputs = before.registryInputs();
    var findings = new ArrayList<Finding>(before.findings());
    Kinds kinds = components.kinds();
    List<String> libraries = List.copyOf(kinds.libraries().keySet());
    SiteDirectory.Capture designs = opened.designs();
    var capture = opened.data();
    var data = capture.bytes();
    Set<String> absentData = new TreeSet<>(CodePointOrder.INSTANCE);

    SiteCheck.Inspection binding =
        bindSources(
            designs.effective(),
            kinds,
            path -> {
              boolean present = data.containsKey(path);
              if (!present && SiteDirectory.recordAbsence(dataRoot(path), libraries, path))
                absentData.add(visiblePath(path));
              return present;
            },
            capture.solved());
    var registry = selection.registryInput().map(StoredInputs.RegistryInput::registry).orElse(null);
    FamilyDeclarations families = declarationsOf(components.families());
    var kits = SiteKits.read(site, binding, data, registry, families, layout);
    var names = SiteKits.names(kits.kits().values());
    SiteCheck.Inspection inspection = kits.inspection();
    List<EditorResult.Input> inputs =
        EditorProjection.inputs(
            designs,
            registryInputs,
            EditorProjection.stored(selection),
            visibleData(data),
            absentData);

    Optional<Site> bound = Optional.empty();
    List<Finding> unknownReads = List.of();
    switch (inspection.outcome()) {
      case Outcome.Refused<Site> refused -> findings.addAll(refused.findings());
      case Outcome.Done<Site> done -> {
        bound = Optional.of(done.value());
        unknownReads =
            Lowering.unknownReads(done.value(), components.registrations()).stream()
                .map(finding -> Downgrades.qualify(finding, this::elementIdentity))
                .toList();
        findings.addAll(unknownReads);
        findings.addAll(names.warnings(inspection.open()));
      }
    }

    var metadata =
        EditorProjection.metadata(components, before.blockIds(), before.blockStates())
            .withKitNames(names.definitions());
    var world = CapturedPhysics.planningWorld(selection, components);
    var captured =
        new Captured(
            Optional.of(designs),
            inspection.elements(),
            editorFacts(inspection, metadata, data, world, components),
            inspection.settings(),
            Optional.of(inputs),
            Optional.of(metadata),
            registryInputs,
            EditorProjection.registeredLoad(components, inspection),
            Optional.of(data));
    return new SourceOnly(
        findings, Optional.of(families), before.merges(), bound, unknownReads, captured);
  }

  /// Compiles with the input capture required by the selected consumer.
  private Compilation compile(
      DigestPrefix snapshot, DigestPrefix registry, Map<String, byte[]> buffers, CompileMode mode)
      throws EngineIoException {
    var captured = new LinkedHashMap<String, byte[]>();
    buffers.forEach((path, bytes) -> captured.put(path, bytes.clone()));
    if (mode == CompileMode.EDITOR) {
      try (ComponentRegistry.Inspection inspection = inspectComponents()) {
        var sources = editorSources(inspection, captured);
        return switch (StoredInputs.load(
            editorStore(sources.opened(), captured), snapshot, registry)) {
          case Outcome.Refused<StoredInputs.Loaded> refused -> refused(refused.findings());
          case Outcome.Done<StoredInputs.Loaded> loaded ->
              components(snapshot, loaded.value(), captured, mode, sources);
        };
      }
    }
    return switch (StoredInputs.load(
        layout == null ? new SnapshotStore(site) : new SnapshotStore(layout), snapshot, registry)) {
      case Outcome.Refused<StoredInputs.Loaded> refused -> refused(refused.findings());
      case Outcome.Done<StoredInputs.Loaded> loaded ->
          components(
              snapshot,
              loaded.value(),
              captured,
              mode,
              new Sources(loadComponents(), List.of(), null));
    };
  }

  /// Compiles with the maximum number of cells in a stage, without writing a plan.
  Outcome<CompiledPlan> compile(DigestPrefix snapshot, DigestPrefix registry, int stage)
      throws EngineIoException {
    return switch (StoredInputs.load(
        layout == null ? new SnapshotStore(site) : new SnapshotStore(layout), snapshot, registry)) {
      case Outcome.Refused<StoredInputs.Loaded> refused -> refused.refusedAs();
      case Outcome.Done<StoredInputs.Loaded> loaded ->
          components(snapshot, loaded.value(), stage).outcome();
    };
  }

  /// Compiles with this load and retains its captured input evidence on refusal.
  private Compilation components(
      DigestPrefix name,
      StoredInputs.Loaded inputs,
      Map<String, byte[]> buffers,
      CompileMode mode,
      Sources sources)
      throws EngineIoException {
    var registryInputs = sources.registryInputs();
    var opened = sources.opened();
    return switch (sources.outcome()) {
      case Outcome.Refused<Loaded> refused -> refused(refused.findings(), registryInputs);
      case Outcome.Done<Loaded> done -> {
        Loaded loaded = done.value();
        List<Finding> merges = ComponentRegistry.checkMerges(loaded.families(), inputs.registry());

        if (!merges.isEmpty())
          yield refused(merges, registryInputs, declarationsOf(loaded.families()));
        var compiling =
            new Compiling(name, inputs, loaded, OptionalInt.empty(), buffers, mode, registryInputs);
        yield opened == null
            ? compile(compiling)
            : compile(compiling, opened.designs(), opened.data());
      }
    };
  }

  /// Loads the components and compiles with the given maximum stage size.
  private Compilation components(DigestPrefix name, StoredInputs.Loaded inputs, int stage)
      throws EngineIoException {
    return switch (loadComponents()) {
      case Outcome.Refused<Loaded> refused -> refused(refused.findings());
      case Outcome.Done<Loaded> done -> {
        Loaded loaded = done.value();
        List<Finding> merges = ComponentRegistry.checkMerges(loaded.families(), inputs.registry());

        yield merges.isEmpty()
            ? compile(
                new Compiling(
                    name,
                    inputs,
                    loaded,
                    OptionalInt.of(stage),
                    Map.of(),
                    CompileMode.PLAN,
                    List.of()))
            : refused(merges);
      }
    };
  }

  /// Whether to capture inputs needed only by an editor.
  enum CompileMode {
    PLAN,
    EDITOR
  }

  /// What a compile holds once it has loaded the stored files and the components.
  ///
  /// @param snapshotName the prefix of the stored snapshot's digest that the compile was asked for
  /// @param stored the stored snapshot and registry dump
  /// @param components the components and block packs the site locks
  /// @param stage the most cells of a stage when the plan is made with `--stage`
  /// @param buffers the captured open design bytes, by path
  /// @param mode which input capture the consumer needs
  /// @param registryInputs the lock and jar digests retained for an editor
  record Compiling(
      DigestPrefix snapshotName,
      StoredInputs.Loaded stored,
      Loaded components,
      OptionalInt stage,
      Map<String, byte[]> buffers,
      CompileMode mode,
      List<EditorResult.Input> registryInputs) {}

  /// Compiles the site against the element kinds of the components, and plans it if it compiles.
  private Compilation compile(Compiling compiling) throws EngineIoException {
    Kinds kinds = compiling.components().kinds();
    List<String> libraries = List.copyOf(kinds.libraries().keySet());
    if (layout != null) {
      var designs = SiteDirectory.captureWithDisk(layout, libraries, compiling.buffers());
      var data = SolutionBindings.capture(layout, SolvedFiles.capture(layout, libraries));
      return compile(compiling, designs, data);
    }
    SiteDirectory.Capture designs =
        SiteDirectory.captureWithDisk(site, libraries, compiling.buffers());
    return compile(compiling, designs, SolvedFiles.capture(site, libraries));
  }

  /// Binds and lowers using the captured designs and solved bytes. An editor compile also captures
  /// ordinary data; a plan reads ordinary files only when a member needs them.
  Compilation compile(
      Compiling compiling, SiteDirectory.Capture designs, SiteDirectory.Data capture)
      throws EngineIoException {
    return compileInspected(compiling, designs, inspectSources(compiling, designs, capture));
  }

  /// Plans what the inspection bound from the bytes it holds, so that a kit is planned as it was
  /// judged whatever has happened to its file since.
  Compilation compileInspected(
      Compiling compiling, SiteDirectory.Capture designs, InspectedSources source)
      throws EngineIoException {
    Map<String, byte[]> capturedData = source.data();
    var inspection = source.inspection();
    SiteCompilation result =
        switch (inspection.outcome()) {
          case Outcome.Refused<Site> refused ->
              sourceRefusal(compiling, source, capturedData, refused);
          case Outcome.Done<Site> done ->
              compileBoundSite(compiling, source, capturedData, done.value());
        };
    return compilation(compiling, designs, source, result);
  }

  /// Project the inspection and placement already performed, including effective downgrades.
  private static Compilation compilation(
      Compiling compiling,
      SiteDirectory.Capture designs,
      InspectedSources source,
      SiteCompilation result) {
    var inspection = source.inspection();
    return new Compilation(
        result.outcome(),
        inspection.elements(),
        result.solved(),
        inspection.settings(),
        result.site(),
        result.lowered(),
        Optional.of(designs),
        Optional.of(compiling.stored()),
        Optional.of(source.data()),
        result.cells(),
        result.design(),
        source.inputs(),
        Optional.of(source.metadata()),
        compiling.registryInputs(),
        EditorProjection.registeredLoad(compiling.components(), inspection),
        Optional.of(declarationsOf(compiling.components().families())));
  }

  /// The language inspection and its input evidence, also available when form checks or a kit
  /// refuse, the captured data with whatever the kits added to it, and the kits read with no
  /// finding.
  record InspectedSources(
      SiteCheck.Inspection inspection,
      Map<String, byte[]> data,
      Map<String, Kit> kits,
      Optional<List<EditorResult.Input>> inputs,
      EditorResult.Metadata metadata) {}

  /// Inspects the effective designs against the loaded kinds, reads the kits they name and records
  /// any editor data misses.
  InspectedSources inspectSources(
      Compiling compiling, SiteDirectory.Capture designs, SiteDirectory.Data capture)
      throws EngineIoException {
    boolean editor = compiling.mode() == CompileMode.EDITOR;
    Map<String, byte[]> capturedData = capture.bytes();
    Kinds kinds = compiling.components().kinds();
    List<String> libraries = List.copyOf(kinds.libraries().keySet());
    Set<String> absentData = new TreeSet<>(CodePointOrder.INSTANCE);
    SiteCheck.Inspection inspection =
        bindSources(
            designs.effective(),
            kinds,
            path -> {
              if (!editor && !SolvedFiles.reserved(path))
                return SiteDirectory.isDataFile(dataRoot(path), libraries, path);
              boolean present = capturedData.containsKey(path);
              if (editor
                  && !present
                  && SiteDirectory.recordAbsence(dataRoot(path), libraries, path))
                absentData.add(visiblePath(path));
              return present;
            },
            capture.solved());
    Optional<List<EditorResult.Input>> inputs =
        editor
            ? Optional.of(
                EditorProjection.inputs(
                    designs,
                    compiling.registryInputs(),
                    EditorProjection.stored(compiling.stored()),
                    visibleData(capturedData),
                    absentData))
            : Optional.empty();
    var metadata =
        EditorProjection.metadata(
            compiling.components(),
            EditorProjection.blockIds(compiling.stored().registry()),
            EditorProjection.blockStates(compiling.stored().registry()));
    var kits =
        SiteKits.read(
            site,
            inspection,
            capturedData,
            compiling.stored().registry(),
            declarationsOf(compiling.components().families()),
            layout);
    if (!kits.kits().isEmpty()) {
      metadata = metadata.withKitNames(SiteKits.names(kits.kits().values()).definitions());
    }
    return new InspectedSources(kits.inspection(), kits.data(), kits.kits(), inputs, metadata);
  }

  /// The outcome and artifacts of planning, with solved facts even if source checks stop it.
  private record SiteCompilation(
      Outcome<CompiledPlan> outcome,
      Map<String, Map<String, SolveState>> solved,
      Optional<Site> site,
      Optional<List<Lowered>> lowered,
      Optional<Map<String, List<EditorCells.Cell>>> cells,
      Optional<LazyDesign> design) {}

  /// A source refusal can still have a binding whose solved members the editor needs to see.
  private SiteCompilation sourceRefusal(
      Compiling compiling,
      InspectedSources source,
      Map<String, byte[]> capturedData,
      Outcome.Refused<Site> refused)
      throws EngineIoException {
    Map<String, Map<String, SolveState>> solved =
        compiling.mode() == CompileMode.EDITOR
            ? editorFacts(
                source.inspection(),
                source.metadata(),
                capturedData,
                CapturedPhysics.planningWorld(compiling.stored(), compiling.components()),
                compiling.components())
            : Map.of();
    return new SiteCompilation(
        refused.refusedAs(),
        solved,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  /// A bound site can retain its lowering and cell projection even if plan assembly refuses.
  private SiteCompilation compileBoundSite(
      Compiling compiling, InspectedSources source, Map<String, byte[]> capturedData, Site compiled)
      throws EngineIoException {
    var binding =
        solvedBinding(
            source.inspection(), source.metadata(), compiled, compiling.components(), layout);
    CellsBuilt built = cells(compiling, compiled, capturedData, source.kits(), binding);
    boolean editor = compiling.mode() == CompileMode.EDITOR;
    var stored = compiling.stored();
    Optional<Map<String, List<EditorCells.Cell>>> editorCells =
        editor
            ? built
                .lowered()
                .map(lowered ->
                    EditorCells.of(
                        compiled,
                        lowered,
                        stored.snapshot(),
                        stored.registry(),
                        declarationsOf(compiling.components().families())))
            : Optional.empty();
    Optional<LazyDesign> design =
        editor ? built.lowered().map(_ -> retainDesign(built.design())) : Optional.empty();
    return new SiteCompilation(
        withWarnings(built.outcome(), source, compiling.mode()),
        built.solved(),
        Optional.of(compiled),
        built.lowered(),
        editorCells,
        design);
  }

  /// An open name can be judged only after every effective kit has been read. Its warning belongs
  /// to the command's diagnostics, outside the placement and downgrade checks.
  private static Outcome<CompiledPlan> withWarnings(
      Outcome<CompiledPlan> outcome, InspectedSources source, CompileMode mode) {
    if (source.inspection().open().isEmpty()) return outcome;
    var warnings = SiteKits.names(source.kits().values()).warnings(source.inspection().open());
    if (warnings.isEmpty()) return outcome;
    if (outcome instanceof Outcome.Done<CompiledPlan> done) {
      return new Outcome.Done<>(done.value().withWarnings(warnings));
    }
    if (mode != CompileMode.EDITOR) return outcome;
    var findings = new ArrayList<>(((Outcome.Refused<CompiledPlan>) outcome).findings());
    findings.addAll(warnings);
    return new Outcome.Refused<>(SiteCheck.ordered(findings));
  }

  /// Qualify before checkpointing, so replacement compilers see the same ownership and conflicts.
  private LazyDesign retainDesign(Supplier<DesignCells> cells) {
    if (layout != null && cells instanceof DesignRecipe recipe)
      return new LazyDesign(RecipeCodec.qualified(recipe, layout.scope()));
    return new LazyDesign(cells);
  }

  /// A refusal before the language has bound any element.
  private static Compilation refused(List<Finding> findings) {
    return refused(findings, List.of());
  }

  /// A refusal that retains the registry inputs read before it.
  private static Compilation refused(
      List<Finding> findings, List<EditorResult.Input> registryInputs) {
    return refused(findings, registryInputs, (FamilyDeclarations) null);
  }

  /// A refusal that retains the registry inputs, and what the block packs declare when the
  /// components loaded before it.
  private static Compilation refused(
      List<Finding> findings,
      List<EditorResult.Input> registryInputs,
      @Nullable FamilyDeclarations families) {
    return new Compilation(
        new Outcome.Refused<>(findings),
        Optional.empty(),
        Map.of(),
        List.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        registryInputs,
        Optional.empty(),
        Optional.ofNullable(families));
  }

  /// The plan outcome and the extension cells produced by this compile's single lowering pass, and
  /// the means to work out the design cells of the pass that made the plan.
  private record CellsBuilt(
      Outcome<CompiledPlan> outcome,
      Optional<List<Lowered>> lowered,
      Supplier<DesignCells> design,
      Map<String, Map<String, SolveState>> solved) {}

  /// Copies the named protections and bounds without retaining the site.
  private static EditorResult.SiteConstraints solvedConstraints(Site site) {
    var protections = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    site.namedProtections().forEach((name, box) -> protections.put(name, solvedBox(box)));
    return new EditorResult.SiteConstraints(
        solvedBox(site.bounds()), protections, Optional.empty(), Optional.empty(), site.allows());
  }

  private static EditorResult.Box solvedBox(Box box) {
    return new EditorResult.Box(
        box.min().x(), box.min().y(), box.min().z(), box.max().x(), box.max().y(), box.max().z());
  }

  /// Judges bound members even when no lowering pass can run.
  private Map<String, Map<String, SolveState>> editorFacts(
      SiteCheck.Inspection inspection,
      EditorResult.Metadata metadata,
      Map<String, byte[]> data,
      CapturedWorld world,
      Loaded components)
      throws EngineIoException {
    if (inspection.boundSite().isEmpty()
        || metadata.kinds().stream().noneMatch(kind -> !kind.solved().orElseThrow().isEmpty()))
      return Map.of();
    var site = inspection.boundSite().orElseThrow();
    var binding = solvedBinding(inspection, metadata, site, components, layout);
    var proof = SolutionBindings.check(layout, site, binding, data, proposed.keySet());
    return SolvedPreflight.editorFacts(site, data, binding, world, proof.stale(), layout);
  }

  /// The same bound declarations and constraints govern lowering and editor facts.
  static SolvedBinding solvedBinding(
      SiteCheck.Inspection inspection,
      EditorResult.Metadata metadata,
      Site site,
      Loaded components) {
    return solvedBinding(inspection, metadata, site, components, null);
  }

  /// Extension digests and solve queries use the same local names as lowering.
  static SolvedBinding solvedBinding(
      SiteCheck.Inspection inspection,
      EditorResult.Metadata metadata,
      Site site,
      Loaded components,
      @Nullable WorldView layout) {
    return new SolvedBinding(
            metadata,
            inspection.uses().orElseThrow(),
            solvedConstraints(site),
            inspection.elements().orElseThrow().stream()
                .map(element -> EditorProjection.binding(element, layout))
                .toList(),
            inspection.settings(),
            new Digests(site.extensions(), Map.of())::own,
            components.requires(),
            Set.of())
        .withCalculations(components.referencePlaces());
  }

  /// Works out the cells of a compiled site and the plan they make.
  private CellsBuilt cells(
      Compiling compiling,
      Site compiled,
      Map<String, byte[]> capturedData,
      Map<String, Kit> kits,
      SolvedBinding binding)
      throws EngineIoException {
    var reads = layout == null ? new StoreReads(site) : StoreReads.editor(layout);
    var prepared = prepareCells(compiling, compiled, capturedData, kits, binding, reads);
    Placement placement = place(compiling, compiled, prepared);
    var solved = placement.solved();
    Outcome<CompiledPlan> outcome = planOutcome(compiling, prepared.source(), placement);
    return new CellsBuilt(outcome, placement.lowered(), placement.design(), solved);
  }

  /// Bind data and check saved solutions before choosing the placement and comparison passes.
  private record PreparedCells(
      PlanFiles.Source source,
      CellPlanner.Declared declared,
      SolvedPreflight.Prepared checked,
      StoreReads reads) {}

  /// The saved solutions, declared rules and manifest all depend on the same named data bytes.
  private PreparedCells prepareCells(
      Compiling compiling,
      Site compiled,
      Map<String, byte[]> capturedData,
      Map<String, Kit> kits,
      SolvedBinding binding,
      StoreReads reads)
      throws EngineIoException {
    Loaded components = compiling.components();
    StoredInputs.Loaded stored = compiling.stored();

    // Each data file a member names is read once, here, so the model hash covers the bytes the
    // lowerers, the rules and the report contributors get whatever happens to the file afterwards.
    Map<String, byte[]> data =
        compiling.mode() == CompileMode.EDITOR
            ? namedData(compiled, capturedData)
            : readData(compiled, capturedData);
    // An element reads the group of its own component, and the site's block for it.
    var settings = new GroupSettings(components.settings(), compiled.settings());
    var proof = SolutionBindings.check(layout, compiled, binding, capturedData, proposed.keySet());
    var source = planSource(layout, compiled, data, stored, proof);
    var checked = prepare(compiling, source, data, binding, reads, proof, kits);
    var declared =
        new CellPlanner.Declared(
            components.conditions(),
            new Rules(components.rules(), checked.data(), settings),
            new Reports(components.reports(), checked.data(), settings));
    return new PreparedCells(source, declared, checked, reads);
  }

  /// The same model identifies the saved solve's writes and the plan that can publish them.
  private PlanFiles.Source planSource(
      @Nullable WorldView layout,
      Site compiled,
      Map<String, byte[]> data,
      StoredInputs.Loaded stored,
      SolutionBindings.Checked proof) {
    List<Site.ModelFile> dataFiles = new ArrayList<>();
    data.forEach((path, bytes) ->
        dataFiles.add(new Site.ModelFile(visiblePath(path), DataFingerprints.of(bytes).text())));
    dataFiles.sort(java.util.Comparator.comparing(Site.ModelFile::path, CodePointOrder.INSTANCE));
    return new PlanFiles.Source(
        layout,
        compiled,
        dataFiles,
        "sha256:" + stored.snapshotDigest(),
        stored.registryFile().bytes(),
        proof.model());
  }

  /// Recheck saved solutions against the same inputs as lowering, including observations requiring
  /// ownership evidence. This pass never invokes a solver.
  private SolvedPreflight.Prepared prepare(
      Compiling compiling,
      PlanFiles.Source source,
      Map<String, byte[]> data,
      SolvedBinding binding,
      StoreReads reads,
      SolutionBindings.Checked proof,
      Map<String, Kit> kits) {
    var stored = compiling.stored();
    var solveWorld = CapturedPhysics.planningWorld(stored, compiling.components());
    var compiled = source.site();
    var ownership = ownership(reads, stored.snapshot(), solveWorld, source, binding);
    if (ownership != null && checkingOwnership()) onOwnershipCheck(reads::refresh);
    return (compiling.mode() == CompileMode.EDITOR
            ? SolvedPreflight.forEditor(
                compiled, data, binding, solveWorld, ownership, proof.stale(), layout)
            : SolvedPreflight.forPlan(
                compiled, data, binding, solveWorld, ownership, proof.stale(), layout))
        .withKits(views(kits, stored.registry()));
  }

  /// The ownership that this compile has at hand for asking saved solves' cells again. A snapshot
  /// of another dimension than the site's blocks the plan, which then reads no index.
  private SolvedPreflight.@Nullable Store ownership(
      StoreReads reads,
      SnapshotTiles snapshot,
      CapturedWorld world,
      PlanFiles.Source source,
      SolvedBinding binding) {
    String dimension = snapshot.dimension();
    if (!dimension.equals(source.site().dimension())) return null;
    var names = BuilderQueries.extensionElements(binding);
    if (layout != null) {
      return cells ->
          new StoreCells(
              new ElementWrites(
                  layout, reads, dimension, CapturedPhysics.contents(world), names, cells),
              () ->
                  OriginalHistory.open(
                      layout, reads, dimension, snapshot.tick(), CapturedPhysics.contents(world)),
              source::model);
    }
    return cells ->
        new StoreCells(
            new ElementWrites(
                site, reads, dimension, CapturedPhysics.contents(world), names, cells),
            () ->
                OriginalHistory.open(
                    site, reads, dimension, snapshot.tick(), CapturedPhysics.contents(world)),
            source::model);
  }

  /// Each kit as the components of this compile read it, turned with the dump it is compiled with.
  private static Map<String, org.assemblyengine.extension.api.kit.Kit> views(
      Map<String, Kit> kits, Registry registry) {
    var views = new LinkedHashMap<String, org.assemblyengine.extension.api.kit.Kit>();
    // A plan records no solve, so it has no use for the blocks a view turns.
    kits.forEach((path, kit) -> views.put(path, new KitView(kit, registry, _ -> {})));
    return views;
  }

  /// A pending solve takes precedence over placement or staging refusals for publication.
  private Outcome<CompiledPlan> planOutcome(
      Compiling compiling, PlanFiles.Source source, Placement placement) {
    // Planning that has found a solve an element waits for publishes nothing, so it is refused with
    // the findings its plan would have had, even where a later step, the write order, the ownership
    // index or the stage split, would refuse the plan on its own.
    if (compiling.mode() == CompileMode.PLAN
        && placement.found().stream().anyMatch(Finding::pendingSolve)) {
      return new Outcome.Refused<>(
          Downgrades.of(source.site(), placement.found(), source::element).findings());
    }
    return switch (placement.outcome()) {
      case Outcome.Refused<Placed> refused -> refused.refusedAs();
      case Outcome.Done<Placed> placed -> assemble(compiling, source, placed.value());
    };
  }

  /// The planned cells, ordered units, releases and rule margin.
  private record Placed(
      CellPlanner.Planned planned,
      List<List<WriteCell>> units,
      Releases releases,
      OptionalInt ruleMargin,
      Set<String> recorded) {}

  /// The placement outcome, the findings of the last pass over the elements, the extension cells
  /// supplied to the cell planner, and the means to work out the design cells of the pass that made
  /// the plan.
  private record Placement(
      Outcome<Placed> outcome,
      List<Finding> found,
      Optional<List<Lowered>> lowered,
      Supplier<DesignCells> design,
      Map<String, Map<String, SolveState>> solved) {}

  /// Plans the cells of the compiled site, lowering its extension elements first and reading the
  /// ownership index once the cells are known. Rules and report contributors see the placement
  /// after the index's claims are held. A snapshot of another dimension than the site's gives no
  /// content for its cells, so the plan has none and blocks, and no lowerer runs.
  private Placement place(Compiling compiling, Site compiled, PreparedCells prepared)
      throws EngineIoException {
    StoredInputs.Loaded stored = compiling.stored();
    var declared = prepared.declared();
    var checked = prepared.checked();

    if (!stored.snapshot().dimension().equals(compiled.dimension())) {
      var finding =
          StoredFindings.otherDimension(stored.snapshotLoad(), compiling.snapshotName().digits());
      var findings = new ArrayList<Finding>();
      findings.add(finding);
      for (Site.Extension element : compiled.extensions()) {
        Cause cause = checked.failures().get(element.name());
        if (cause != null) {
          findings.add(new Finding.Named(Code.SOLVED_DATA, cause, element.place(), element.name()));
        }
      }
      var planned =
          new CellPlanner.Planned(
              List.of(),
              List.of(),
              List.of(),
              SiteCheck.orderedByMessage(findings),
              Collections.emptySortedMap(),
              List.of());
      return new Placement(
          new Outcome.Done<>(
              new Placed(
                  planned,
                  List.of(),
                  Releases.NONE,
                  declared.rules().margin(declared.conditions()),
                  Set.of())),
          planned.findings(),
          Optional.empty(),
          () -> DesignCells.NONE,
          checked.facts());
    }

    FamilyDeclarations families = declarationsOf(compiling.components().families());
    var design = lower(compiling, compiled, checked, families, declared.rules().settings());
    return placeDesign(compiling, compiled, prepared, design, Set.of());
  }

  /// Reuse the lowered setters that supplied the footprint through placement and ownership.
  private Placement placeDesign(
      Compiling compiling,
      Site compiled,
      PreparedCells prepared,
      ClaimDesign design,
      Set<Position> restored)
      throws EngineIoException {
    var stored = compiling.stored();
    var components = compiling.components();
    var declared = prepared.declared();
    var reads = prepared.reads();
    var families = design.families();
    var ruleMargin = declared.rules().margin(declared.conditions());
    var lowered = design.input().lowered();
    var solved = design.solved();
    CellPlanner.Placement first =
        CellPlanner.place(design.input(), design.stored(), families, declared.conditions());

    return switch (owned(compiled, components, stored.snapshot(), first, reads)) {
      case Outcome.Refused<Cells> refused ->
          new Placement(
              refused.refusedAs(),
              first.preliminary().findings(),
              Optional.of(lowered),
              first.design(),
              solved);
      case Outcome.Done<Cells> done -> {
        Cells ownership = done.value();
        CellPlanner.Placement held =
            first.withClaims(ownership.claimed()).withBuilt(ownership.built());
        CellPlanner.Designed finalPass = held.evaluate(declared.rules(), declared.reports());
        CellPlanner.Planned planned =
            withFindings(finalPass.planned(), ownership.stillBuilt().findings(held, restored));

        Outcome<Placed> ordered =
            ordered(stored, families, finalPass, planned, ownership, ruleMargin);
        yield new Placement(
            ordered, planned.findings(), Optional.of(lowered), finalPass.design(), solved);
      }
    };
  }

  /// Preserve all setters before placement decides which ones would actually write.
  private static ClaimDesign lower(
      Compiling compiling,
      Site compiled,
      SolvedPreflight.Prepared checked,
      FamilyDeclarations families,
      GroupSettings settings) {
    var stored = compiling.stored();
    var components = compiling.components();
    var inputs =
        loweringInputs(
            compiled, stored.snapshot(), stored.registry(), checked.data(), families, settings);
    List<Lowered> lowered = Lowering.lower(components.registrations(), inputs, checked.failures());
    // Only the first pass distinguishes a refusal of the whole producer from one stale slot.
    var solved = checked.factsAfterLowering(lowered);
    var failures = checked.failuresAfterLowering(lowered);
    if (!failures.equals(checked.failures())) {
      lowered = Lowering.lower(components.registrations(), inputs, failures);
    }
    var world = new CellPlanner.Stored(stored.snapshot(), stored.registry());
    return new ClaimDesign(
        new CellPlanner.SiteInput(compiled, lowered),
        world,
        families,
        components.conditions(),
        solved);
  }

  /// The planned cells with more findings, all in the order of a plan's findings.
  private static CellPlanner.Planned withFindings(CellPlanner.Planned planned, List<Finding> more) {
    if (more.isEmpty()) return planned;

    var findings = new ArrayList<>(planned.findings());
    findings.addAll(more);
    return new CellPlanner.Planned(
        planned.cells(),
        planned.confirms(),
        planned.conflicts(),
        SiteCheck.orderedByMessage(findings),
        planned.reports(),
        planned.floating());
  }

  /// Orders the composed writes or identifies the element that would remove support too early.
  private static Outcome<Placed> ordered(
      StoredInputs.Loaded stored,
      FamilyDeclarations families,
      CellPlanner.Designed designed,
      CellPlanner.Planned planned,
      Cells ownership,
      OptionalInt ruleMargin) {
    SnapshotTiles snapshot = stored.snapshot();
    long highest = snapshot.minY() + snapshot.height() - 1;
    var capture = new WriteOrder.Capture(highest, designed.view()::read);
    WriteOrder.Result order =
        WriteOrder.of(
            planned.cells(), stored.registry(), fallingBlocks(families.physics()), capture);

    return switch (order) {
      case WriteOrder.Result.Ordered(var units) ->
          new Outcome.Done<>(
              new Placed(planned, units, ownership.releases(), ruleMargin, ownership.recorded()));
      case WriteOrder.Result.Refused(var cause, var support) -> {
        CellPlanner.Writer source = designed.writerOf().apply(support);
        var finding =
            new Finding.Named(Code.ORIGINAL_GRAVITY_ORDER, cause, source.place(), source.name());
        yield new Outcome.Refused<>(List.of(finding));
      }
    };
  }

  /// What lowering reads of the site's stored world and of the families: their default payloads,
  /// merge rules and design sets, which the size bound on a part's payload and the composition
  /// read.
  static Lowering.Inputs loweringInputs(
      Site compiled,
      SnapshotTiles snapshot,
      Registry registry,
      ElementData data,
      FamilyDeclarations families,
      GroupSettings settings) {
    return new Lowering.Inputs(
        compiled,
        snapshot,
        registry,
        data,
        families.payloads(),
        families.merges(),
        settings,
        families.designSets());
  }

  /// What the families declare, one pass over them. It is here rather than on the type so that the
  /// cell planner, which the check reads a plan through, does not reach the registry.
  static FamilyDeclarations declarationsOf(List<Family> families) {
    var payloads = new LinkedHashMap<String, String>();
    var connections = new LinkedHashMap<String, SortedMap<String, Connection>>();
    var physics = new LinkedHashMap<String, Physics>();
    var posts = new LinkedHashMap<String, Post>();
    var raisers = new LinkedHashSet<String>();
    var merges = new LinkedHashMap<String, List<String>>();
    var masks = new LinkedHashMap<String, Mask>();
    var designSets = new LinkedHashMap<String, List<List<String>>>();
    var corners = new LinkedHashMap<String, Corner>();

    for (Family family : families) {
      family.defaultPayload().ifPresent(payload -> payloads.put(family.block(), payload));
      if (!family.designSet().isEmpty()) {
        designSets.put(family.block(), family.designSet());
      }
      if (!family.connections().isEmpty()) {
        connections.put(family.block(), family.connections());
      }
      family.physics().ifPresent(declared -> physics.put(family.block(), declared));
      family.post().ifPresent(declared -> posts.put(family.block(), declared));
      if (family.raisesPost()) {
        raisers.add(family.block());
      }
      if (!family.merge().isEmpty()) {
        merges.put(family.block(), family.merge());
      }
      if (!family.mask().equals(NO_MASK)) {
        masks.put(family.block(), family.mask());
      }
      family.corner().ifPresent(declared -> corners.put(family.block(), declared));
    }

    return new FamilyDeclarations(
        payloads, connections, physics, posts, raisers, merges, masks, designSets, corners);
  }

  /// The blocks the gravity rule reads as falling, from the same family declarations. A leaf and a
  /// log are physics families too but never fall, so only the role `falls` counts: any other role
  /// would make the order hold a liquid back for a block that stays where it is.
  static Set<String> fallingBlocks(List<Family> families) {
    return fallingBlocks(declarationsOf(families).physics());
  }

  /// The blocks whose declared physics role makes them fall.
  private static Set<String> fallingBlocks(Map<String, Physics> physics) {
    return physics.entrySet().stream()
        .filter(declared -> declared.getValue().role() == Physics.Role.FALLS)
        .map(Map.Entry::getKey)
        .collect(Collectors.toCollection(TreeSet::new));
  }

  /// Stages the ordered units and applies the site's downgrades. This is where placement and
  /// diagnosis end: the plan's bytes are produced later, and only for a caller that asks for them.
  private Outcome<CompiledPlan> assemble(
      Compiling compiling, PlanFiles.Source source, Placed placed) {
    List<List<WriteCell>> units = placed.units();

    Optional<Staging> staging = Optional.empty();
    if (compiling.stage().isPresent()) {
      // A plan that blocks is split all the same, so its split is in its plan id too.
      int cells = compiling.stage().getAsInt();
      switch (Staging.split(cells, units)) {
        case Outcome.Refused<Staging> refused -> {
          return refused.refusedAs();
        }
        case Outcome.Done<Staging> done -> staging = Optional.of(done.value());
      }
    }

    var planning =
        new PlanFiles.Planning(
            units, staging, placed.planned(), placed.releases(), placed.ruleMargin());
    return new Outcome.Done<>(
        CompiledPlan.of(source, planning, engineBuild).withRecorded(placed.recorded()));
  }

  /// The releases and scoped claims held by the ownership index, the cells it says are the design's
  /// among those the floating rule asks about, and what judges which releases are still built once
  /// the placement has settled which elements it holds. `recorded` names the assembly's elements
  /// that the index has held cells for.
  private record Cells(
      Releases releases,
      Set<Position> claimed,
      Set<Position> built,
      StillBuilt stillBuilt,
      Set<String> recorded) {
    private Cells {
      claimed = Collections.unmodifiableSet(new LinkedHashSet<>(claimed));
      built = Collections.unmodifiableSet(new LinkedHashSet<>(built));
    }
  }

  /// Reads the planned chunks, those of the floating cells whose owner the plan does not name, and
  /// the dimension-wide records needed to find absent elements' live ownership. Finds the releases,
  /// the scoped claims that a second claim would meet, and which of those floating cells an element
  /// of the site holds and the snapshot still shows as its receipt left them. Dimensions that
  /// cannot be index directories leave their chunks unread. Takes no lock.
  private Outcome<Cells> owned(
      Site compiled,
      Loaded components,
      SnapshotTiles snapshot,
      CellPlanner.Placement placement,
      StoreReads reads)
      throws EngineIoException {
    CellPlanner.Planned planned = placement.preliminary();
    Set<Position> floating = placement.floatingUnplanned();
    var chunks = new TreeMap<String, Chunk>(CodePointOrder.INSTANCE);
    var cells = new LinkedHashSet<Position>(floating);
    planned.cells().forEach(cell -> cells.add(cell.at()));
    planned.confirms().forEach(cell -> cells.add(cell.at()));

    if (Chunk.directories(compiled.dimension())) {
      for (Position at : cells) {
        Chunk chunk = Chunk.of(compiled.dimension(), Coordinates.toSync(at));
        chunks.putIfAbsent(chunk.path(), chunk);
      }
    }

    var names = new LinkedHashSet<String>();
    compiled.elements().forEach(element -> names.add(elementIdentity(element.name())));
    compiled.extensions().forEach(extension -> names.add(elementIdentity(extension.name())));
    var scope = new IndexReader.PlanScope(chunks.values(), compiled.dimension(), names);

    return switch (reads.forPlacement(cells)) {
      case Outcome.Refused<List<StoredReceipt>> refused -> refused.refusedAs();
      case Outcome.Done<List<StoredReceipt>> read ->
          switch (reads.forPlan(read.value(), scope)) {
            case Reading.Refused<IndexView> refused ->
                new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
            case Reading.Accepted<IndexView> index -> {
              Set<String> releases = releases(index.value(), names, layout);
              var claimed = claimedCells(planned, index.value(), releases);

              long through =
                  index
                      .value()
                      .manifest()
                      .writtenBy()
                      .map(receipt -> Long.parseLong(receipt.substring("r-".length())))
                      .orElse(0L);
              var asked =
                  floating.stream()
                      .map(Coordinates::toSync)
                      .collect(Collectors.toCollection(LinkedHashSet::new));
              var held = index.value().heldRecords(names, asked);
              var recorded =
                  layout == null
                      ? RecordedContent.asLeft(site, read.value(), index.value(), snapshot, held)
                      : RecordedContent.asLeft(layout, read.value(), index.value(), snapshot, held);
              var built =
                  recorded.stream()
                      .map(Coordinates::fromSync)
                      .collect(Collectors.toCollection(LinkedHashSet::new));
              var stillBuilt =
                  layout == null
                      ? new StillBuilt(
                          site,
                          components.takeOuts(),
                          read.value(),
                          index.value(),
                          snapshot,
                          names,
                          releases)
                      : new StillBuilt(
                          layout,
                          components.takeOuts(),
                          read.value(),
                          reads.sequence(read.value()),
                          index.value(),
                          snapshot,
                          names,
                          releases);
              yield new Outcome.Done<>(
                  new Cells(
                      new Releases(localReleases(releases), through),
                      claimed,
                      built,
                      stillBuilt,
                      recorded(compiled, index.value())));
            }
          };
    };
  }

  /// PlanFiles qualifies the compiler's local names at the serialization boundary.
  private List<String> localReleases(Set<String> releases) {
    var world = layout;
    return world == null
        ? List.copyOf(releases)
        : releases.stream().map(world.scope()::local).toList();
  }

  /// Find existing claims on planned scoped roles after accounting for releases.
  private static Set<Position> claimedCells(
      CellPlanner.Planned planned, IndexView index, Set<String> releases) {
    var claims =
        planned.cells().stream()
            .filter(cell -> cell.owner().filter(owner -> owner.role().scoped()).isPresent())
            .collect(
                Collectors.toMap(
                    cell -> Coordinates.toSync(cell.at()),
                    cell -> cell.owner().orElseThrow().role().name(),
                    (first, second) -> second,
                    LinkedHashMap::new));
    var claimed = new LinkedHashSet<Position>();
    for (var at : index.claimedCells(claims, releases)) {
      claimed.add(Coordinates.fromSync(at));
    }
    return claimed;
  }

  /// The elements of the assembly that the index has a number for, which it gives to an element
  /// with the first cells it builds. A renamed element has none under its new name. They are named
  /// as the index and the findings of a plan name them, which in a world is with their assembly.
  private Set<String> recorded(Site compiled, IndexView index) {
    var numbered = index.manifest().elements();
    return Stream.concat(
            compiled.elements().stream().map(element -> element.name()),
            compiled.extensions().stream().map(extension -> extension.name()))
        .map(this::elementIdentity)
        .filter(name -> numbered.containsKey(name))
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  private String elementIdentity(String local) {
    return layout == null ? local : layout.scope().qualify(local);
  }

  /// The absent names with live ownership or co-ownership in the captured dimension-wide read.
  private static Set<String> releases(
      IndexView index, Set<String> names, @Nullable WorldView layout) {
    var absent = new LinkedHashMap<Integer, String>();
    for (var entry : index.manifest().elements().entrySet()) {
      if (layout != null && !entry.getKey().startsWith(layout.assembly() + ".")) continue;
      if (!names.contains(entry.getKey())) {
        absent.put(entry.getValue(), entry.getKey());
      }
    }
    if (absent.isEmpty()) {
      return Set.of();
    }

    var releases = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var records : index.chunks().values()) {
      for (var record : records) {
        if (!record.isLive()) {
          continue;
        }
        String owner = absent.get(record.element());
        if (owner != null) {
          releases.add(owner);
        }

        for (int id : record.coOwners()) {
          String coOwner = absent.get(id);
          if (coOwner != null) {
            releases.add(coOwner);
          }
        }
      }
    }
    return releases;
  }

  /// The bytes of each data file that a member of the compiled site names, by path relative to the
  /// site, in code point order. Each file is read once: one the compile already holds, a solved
  /// file or a kit, is not read again.
  private Map<String, byte[]> readData(Site compiled, Map<String, byte[]> captured)
      throws EngineIoException {
    var data = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    for (String path : compiled.dataFiles()) {
      byte[] bytes = captured.get(path);
      if (bytes == null && !SolvedFiles.reserved(path))
        bytes = SiteDirectory.read(dataRoot(path), path);
      data.put(path, java.util.Objects.requireNonNull(bytes));
    }

    return data;
  }

  /// Selects named data from the editor's capture, using the same bytes for lowering and identity.
  private Map<String, byte[]> namedData(Site compiled, Map<String, byte[]> captured)
      throws EngineIoException {
    var data = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    for (String path : compiled.dataFiles()) {
      byte[] bytes = captured.get(path);
      if (bytes == null) {
        throw new EngineIoException(
            path, "reading the file", new java.nio.file.NoSuchFileException(path));
      }
      data.put(path, bytes);
    }
    return data;
  }
}
