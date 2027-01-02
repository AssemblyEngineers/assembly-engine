package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.apply.Applier;
import org.assemblyengine.engine.apply.DriftJudge;
import org.assemblyengine.engine.apply.IndexVerifier;
import org.assemblyengine.engine.apply.InspectionNote;
import org.assemblyengine.engine.apply.Reconciler;
import org.assemblyengine.engine.apply.Rollbacker;
import org.assemblyengine.engine.apply.Verifier;
import org.assemblyengine.engine.assetbuild.AssetsBuilder;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.AssetsBuilt;
import org.assemblyengine.engine.command.AssetsRequest;
import org.assemblyengine.engine.command.AuthoringLevels;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.command.ComponentSource;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.Fixed;
import org.assemblyengine.engine.command.FormatMode;
import org.assemblyengine.engine.command.Formatted;
import org.assemblyengine.engine.command.IndexVerified;
import org.assemblyengine.engine.command.KitHeights;
import org.assemblyengine.engine.command.Noted;
import org.assemblyengine.engine.command.NumericValue;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.command.PruneRequest;
import org.assemblyengine.engine.command.Pruned;
import org.assemblyengine.engine.command.Queried;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RenderRequest;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.ScenePruneRequest;
import org.assemblyengine.engine.command.ScenePruned;
import org.assemblyengine.engine.command.ServerInfo;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.command.TileFetch;
import org.assemblyengine.engine.command.TileListener;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.distribution.ComponentAdder;
import org.assemblyengine.engine.distribution.ComponentRemover;
import org.assemblyengine.engine.editor.ComponentCompatibility;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.editor.EditorCapture;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.KitPaint;
import org.assemblyengine.engine.editor.KitRead;
import org.assemblyengine.engine.editor.KitSection;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.editor.RestorationComparison;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.assemblyengine.engine.editor.StoredResolution;
import org.assemblyengine.engine.editor.TokenRanges;
import org.assemblyengine.engine.editor.WatchedInput;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.kit.KitGrids;
import org.assemblyengine.engine.kit.KitSections;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.CapturedConstraints;
import org.assemblyengine.engine.language.DesignPrinter;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.MemberPrinter;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.EditorTokenRanges;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.language.explain.Near;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.CapturedPhysics;
import org.assemblyengine.engine.plan.CapturedRegistration;
import org.assemblyengine.engine.plan.DesignCheck;
import org.assemblyengine.engine.plan.EditorPresentation;
import org.assemblyengine.engine.plan.EngineBuild;
import org.assemblyengine.engine.plan.HeightQueries;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.SharedPublication;
import org.assemblyengine.engine.plan.SolutionBindings;
import org.assemblyengine.engine.plan.SolvedContext;
import org.assemblyengine.engine.plan.cells.RecipeCodec;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.receipt.RollbackComparison;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.ComponentVersion;
import org.assemblyengine.engine.registry.LockedJars;
import org.assemblyengine.engine.registry.LockedLibraries;
import org.assemblyengine.engine.registry.LockedParts;
import org.assemblyengine.engine.registry.PresentationChecks;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.engine.render.Renderer;
import org.assemblyengine.engine.render.scene.ColumnProbe;
import org.assemblyengine.engine.render.scene.DesignCellsRequest;
import org.assemblyengine.engine.render.scene.ScenePruner;
import org.assemblyengine.engine.render.scene.SceneStore;
import org.assemblyengine.engine.render.scene.TilesRequest;
import org.assemblyengine.engine.solve.BuilderQueries;
import org.assemblyengine.engine.solve.CapturedKits;
import org.assemblyengine.engine.solve.CapturedSolverInputs;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.ValueEvidence;
import org.assemblyengine.engine.store.BoxReader;
import org.assemblyengine.engine.store.DecodedSnapshots;
import org.assemblyengine.engine.store.PlanLayout;
import org.assemblyengine.engine.store.RegionTiles;
import org.assemblyengine.engine.store.RegistryFiles;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.store.prune.SnapshotPruner;
import org.assemblyengine.engine.sync.ServerInfoReader;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.jspecify.annotations.Nullable;

/// The engine, on one site directory: one method for each operation the command line runs.
///
/// The methods follow the life of a design, in five groups:
///
/// 1. Author: [#format] writes the site's files in canonical form, and [#addComponents] puts
///    components in the site's lock.
/// 2. Plan: [#fetchRegistry] and [#fetchSnapshot] store what a plan is compiled against,
///    [#pruneSnapshots] removes what nothing needs, and [#plan] and [#planInStages] compile it.
/// 3. Apply: [#apply] sends a plan to a server, [#rollBack] and [#rollBackStages] undo it, and
///    [#check] answers whether the build landed.
/// 4. Inspect: [#render] and [#note] examine a plan, [#verifyIndex], [#diffIndex] and
///    [#acceptDrift] examine the ownership index, [#sceneTiles] and [#designCells] give a client
///    the world and the design to draw, and [#pruneScene] removes the scene files it no longer
///    needs.
/// 5. Assets: [#buildAssets] merges a client jar, mods and packs into the asset archive that
///    [#render] draws with.
///
/// Every method works on the files of the site and refuses a request it cannot meet with findings
/// in its outcome. A failure to read or write a file, or to reach a server, ends the method with an
/// [EngineIoException]. A broken invariant of the engine ends it with an
/// [org.assemblyengine.engine.core.EngineFault]. Each operation uses the request and result types
/// in the exported `command`, `editor` and `solve` packages.
public final class Engine {
  /// Reads one exact language number and retains its canonical integer, decimal or fraction form.
  public static Optional<NumericValue> number(String spelling) {
    if (!Parser.numberSpelling(spelling)) {
      return Optional.empty();
    }
    return Numbers.reduced(spelling)
        .filter(Numbers.Reduced::fits)
        .map(value ->
            new NumericValue(
                value.numerator().longValueExact(),
                value.denominator().longValueExact(),
                Numbers.canonical(spelling)));
  }

  /// Encodes a captured recipe without computing its design cells.
  public static byte[] encodeDesignRecipe(DesignRecipe recipe) {
    return RecipeCodec.encode(recipe);
  }

  /// Restores a recipe from its validated checkpoint without computing its design cells.
  public static DesignRecipe decodeDesignRecipe(byte[] bytes) {
    return RecipeCodec.decode(bytes);
  }

  /// The prefix of a plan's id.
  public static final String PLAN_ID_PREFIX = PlanReader.ID_PREFIX;

  /// The most cells a stage of a plan may hold.
  public static final int MAX_STAGE_CELLS = Staging.MAX_CELLS;

  /// How long a request of `ae component add` waits for a byte of the host's answer.
  public static final Duration COMPONENT_READ_TIMEOUT = ComponentAdder.READ_TIMEOUT;

  private final Path site;
  private final @Nullable WorldLayout layout;
  private final ComponentRegistry.Session editorComponents = new ComponentRegistry.Session();
  private final SnapshotCache editorSnapshots = new SnapshotCache();
  private final SnapshotCache sceneSnapshots = new SnapshotCache();

  /// An engine for the site directory.
  public Engine(Path site) {
    this.site = site;
    this.layout = null;
  }

  /// Use the world and assembly selected before opening any command or store.
  public Engine(WorldLayout layout) {
    this.site = layout.root();
    this.layout = layout;
  }

  /// The directory relative to which the engine reports editor inputs.
  public Path root() {
    return site;
  }

  /// Inspect the selected world's current archive set independently of any editor compile.
  public ComponentCompatibility componentCompatibility(Fingerprint expected) {
    var selected = layout;
    if (selected == null) return new ComponentCompatibility.Unavailable(Optional.empty());
    try {
      OpenedWorld.checkComponentInputs(selected);
      return ComponentRegistry.compatibility(selected, expected);
    } catch (WorldView.Invalid invalid) {
      return new ComponentCompatibility.Unavailable(invalid.finding());
    } catch (IOException _) {
      // No finding was established. An unreadable input cannot establish compatibility.
      return new ComponentCompatibility.Unavailable(Optional.empty());
    }
  }

  /// Resolve a logical design filename through the selected assembly's relocation table.
  public String designPath(String local) {
    return layout == null ? local : layout.designPath(local);
  }

  /// Scratch proposals can modify captured ordinary designs, never headers or locked libraries.
  public boolean editableDesign(String path) {
    var world = layout;
    if (world == null) return !path.equals("site.ae");
    String prefix = world.assembly() + "/";
    return path.startsWith(prefix) && !path.equals(prefix + "assembly.ae");
  }

  /// Share editor caches across compiles of the selected world.
  private Planner planner() throws EngineIoException {
    return layout == null
        ? new Planner(site, EngineBuild.current(), editorComponents, editorSnapshots)
        : new Planner(
            layout.compileView(), EngineBuild.current(), editorComponents, editorSnapshots);
  }

  private SnapshotStore snapshots() {
    return layout == null ? new SnapshotStore(site) : new SnapshotStore(layout);
  }

  // Author

  /// Reads component identities from captured lock bytes without loading component code.
  public static Map<String, String> capturedComponents(byte[] bytes) {
    return ComponentRegistry.capturedComponents(bytes);
  }

  /// Checks the selected snapshot and its tiles solely against their retained bytes.
  public static boolean validCapturedSnapshot(String path, Map<String, EditorResult.Source> files) {
    var bytes = new LinkedHashMap<String, byte[]>();
    files.forEach((name, source) -> bytes.put(name, source.bytes()));
    try {
      return SnapshotLoad.restore(path, bytes).isPresent();
    } catch (EngineIoException impossible) {
      throw new IllegalStateException("validating captured snapshot", impossible);
    }
  }

  /// Runs an operation in which every read of the same stored snapshot bytes, captured or on disk,
  /// gives the snapshot the first read decoded. Checking a capture's recipe and world and preparing
  /// its solver's world then decode each snapshot file once and hold one copy of it.
  public static <T, X extends Throwable> T sharingDecodedSnapshots(
      ScopedValue.CallableOp<T, X> operation) throws X {
    return DecodedSnapshots.sharing(operation);
  }

  /// Shares physical answers, saved observations, data fingerprints and checked component inputs
  /// within one review.
  public static <T, X extends Throwable> T sharingPhysicalReplay(
      ScopedValue.CallableOp<T, X> operation) throws X {
    return DataFingerprints.sharing(() ->
        CapturedRegistration.sharingReplay(
            () -> CapturedPhysics.sharingReplay(() -> SolvedData.sharingReplay(operation))));
  }

  /// The same immutable input may appear in an offer, the staged model and its binding table.
  public static Fingerprint guardedFingerprint(byte[] bytes) {
    return DataFingerprints.of(bytes);
  }

  /// Associate the committed file with its checked bytes for the final store read.
  public static Fingerprint guardedStoreFingerprint(Path path, byte[] bytes) {
    return DataFingerprints.store(path, bytes);
  }

  /// Compare the pinned store file against retained bytes before streaming a fresh digest.
  public static Fingerprint guardedStoreFingerprint(
      Path path,
      SeekableByteChannel channel,
      int size,
      ByteBuffer block,
      ScopedValue.CallableOp<Fingerprint, IOException> fallback)
      throws IOException {
    return DataFingerprints.store(path, channel, size, block, fallback);
  }

  /// Recheck the observed ownership answers before returning a guarded decision.
  public static <T, X extends Throwable> T recheckingOwnership(
      ScopedValue.CallableOp<T, X> operation) throws X {
    return Planner.recheckingOwnership(operation);
  }

  /// Checks the presentation of a survey's settings and gives its wire facts. A survey's setting
  /// takes what a member of a kind takes. With no group to name, no site setting to inherit and
  /// none of the member types that a footprint, a `closedWhen` or a `singular` goes with, the kind
  /// check refuses each of those.
  ///
  /// @throws IllegalArgumentException when the presentation does not describe the settings
  public static EditorResult.Presentation surveySettings(
      List<Member> settings, List<MemberPresentation.Declaration> presentation) {
    var facts = new MemberPresentation.Kind(presentation, List.of());
    Optional<PresentationChecks.Refusal> refused =
        PresentationChecks.kind(settings, facts, List.of());
    if (refused.isPresent()) {
      throw new IllegalArgumentException(
          "the presentation of the setting " + refused.orElseThrow().subject() + " is refused");
    }
    return EditorPresentation.settings(facts);
  }

  /// Checks captured bounds and protections against the retained effective design sources.
  public static boolean validCapturedConstraints(
      Map<String, EditorResult.Source> sources, EditorResult.SiteConstraints constraints) {
    return CapturedConstraints.match(sources, constraints);
  }

  /// Reconstructs a solver's world from the checked snapshot bytes or explicit absence.
  public static Optional<CapturedWorld> capturedWorld(EditorResult.WorldSelection selection) {
    return switch (selection) {
      case EditorResult.WorldSelection.Absent _ -> Optional.of(CapturedPhysics.absentWorld());
      case EditorResult.WorldSelection.Selected selected -> {
        var bytes = new LinkedHashMap<String, byte[]>();
        selected.files().forEach((path, source) -> bytes.put(path, source.bytes()));
        try {
          yield SnapshotLoad.restore(selected.path(), bytes)
              .map(load -> new SnapshotView(load.snapshot()))
              .map(CapturedPhysics::world);
        } catch (EngineIoException impossible) {
          throw new IllegalStateException("restoring captured snapshot", impossible);
        }
      }
    };
  }

  /// The reading of the kits a tool or a solver is given from a capture, judged and turned with the
  /// registry dump captured with it. The dump is parsed at the first kit read through this, and not
  /// before.
  public static CapturedKits capturedKits(EditorResult.AuthoringCapture capture) {
    return CapturedPhysics.kits(capture);
  }

  /// Reads the locked components and their authoring parts without running component code.
  ///
  /// @param locked the fingerprint of each component of a registered load, by id
  /// @return the components in code point order of id
  /// @throws IllegalArgumentException when a fingerprint is not valid
  public Outcome<List<LockedComponent>> authoringParts(SortedMap<String, String> locked)
      throws EngineIoException {
    var fingerprints = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    locked.forEach((id, text) -> fingerprints.put(id, new Fingerprint(text)));
    return layout == null
        ? LockedParts.read(site, fingerprints)
        : LockedParts.read(layout, fingerprints);
  }

  /// Reconstructs parts with their registration and checks the retained declarations.
  public static Optional<List<LockedComponent>> capturedRegistration(
      EditorResult.RegisteredLoad load, EditorResult.Metadata metadata) throws EngineIoException {
    return CapturedRegistration.parts(load, metadata);
  }

  /// Supplies reference places from the retained registration without opening a world or loading
  /// physics. If the registration cannot be recovered, these places stay conservatively unknown.
  public static EditorResult.SolvedBinding capturedPeerPlaces(
      EditorResult.RegisteredLoad load, EditorResult.SolvedBinding binding) {
    try {
      var generation = CapturedRegistration.generation(load, binding.metadata());
      if (generation.isEmpty()) return binding;
      var checked = generation.orElseThrow();
      return new EditorResult.SolvedBinding(
          binding.metadata(),
          binding.uses(),
          binding.constraints(),
          binding.elements(),
          binding.settings(),
          binding.ownDigests(),
          DesignLinks.requirements(checked.parts()),
          binding.names(),
          binding.namedDigests(),
          checked.loaded().referencePlaces());
    } catch (EngineIoException unavailable) {
      return binding;
    }
  }

  /// Builds the binding used to recheck a guarded proposal. The capture's actual declarations and
  /// requirements must agree with the retained registration before it can supply answers.
  public static EditorResult.SolvedBinding guardedBinding(EditorResult result)
      throws EngineIoException {
    var missing = "the guarded design cannot be bound";
    var bound = result.bound().orElseThrow(() -> new IllegalArgumentException(missing));
    var metadata = result.metadata().orElseThrow(() -> new IllegalArgumentException(missing));
    var load = bound.registeredLoad().orElseThrow(() -> new IllegalArgumentException(missing));
    var authoring = bound.authoring().orElseThrow(() -> new IllegalArgumentException(missing));
    var generation =
        CapturedRegistration.generation(load, metadata)
            .orElseThrow(() -> new IllegalArgumentException(missing));
    return new EditorResult.SolvedBinding(
        metadata,
        load.uses(),
        authoring.constraints().orElseThrow(() -> new IllegalArgumentException(missing)),
        bound.elements(),
        bound.settings(),
        name -> Objects.requireNonNull(authoring.own().get(name), name).bytes(),
        DesignLinks.requirements(generation.parts()),
        reservations(blockNames(result.sources()), metadata, bound.elements()),
        name -> Objects.requireNonNull(authoring.named().get(name), name).bytes(),
        generation.loaded().referencePlaces());
  }

  /// Project the declared consumers of all solved inputs after the checked review.
  public static Optional<JsonObject> solutionBindings(WorldLayout layout, EditorResult result) {
    return SolutionBindings.project(layout.scope(), result);
  }

  /// The sole binding table the selected assembly may write.
  public static String solutionBindingsPath(WorldLayout layout) {
    return SolutionBindings.path(layout);
  }

  /// Recheck the lock and jars after the last guarded registration. The host must keep the site
  /// stable during these separate reads and through commit, including external link targets.
  public static void verifyGuardedComponents(Path site, EditorResult result)
      throws EngineIoException {
    verifyGuardedComponents(RegistryFiles.original(site), result);
  }

  /// Read the world lock and archives from the same namespace as the selected assembly.
  public static void verifyGuardedComponents(WorldLayout layout, EditorResult result)
      throws EngineIoException {
    verifyGuardedComponents(RegistryFiles.of(layout), result);
  }

  /// Both layouts must still supply the exact component generation used for the replay.
  private static void verifyGuardedComponents(RegistryFiles files, EditorResult result)
      throws EngineIoException {
    var load = result.bound().orElseThrow().registeredLoad().orElseThrow();
    if (!ComponentRegistry.matchesSite(files, load)) {
      throw new IllegalArgumentException("changed components during solve review");
    }
  }

  /// The site dimension in the solver's retained sources.
  public static String capturedDimension(Map<String, EditorResult.Source> sources) {
    return CapturedConstraints.dimension(sources);
  }

  /// Recover the world from the same capture before comparing the ownership answers.
  public static void verifyOwnership(
      Path site,
      EditorResult.SolvedBinding binding,
      String target,
      JsonObject evidence,
      Map<String, EditorResult.Source> sources) {
    var world = capturedWorld(binding.constraints().world().orElseThrow()).orElseThrow();
    BuilderQueries.verify(site, world, binding, target, evidence, () -> capturedDimension(sources));
  }

  /// A world review replays ownership in the selected store using local names on the solver side.
  public static void verifyOwnership(
      WorldLayout layout,
      EditorResult.SolvedBinding binding,
      String target,
      JsonObject evidence,
      Map<String, EditorResult.Source> sources) {
    var world = capturedWorld(binding.constraints().world().orElseThrow()).orElseThrow();
    Runnable verify =
        () ->
            BuilderQueries.verify(
                layout, world, binding, target, evidence, () -> capturedDimension(sources));
    verify.run();
    Planner.onOwnershipCheck(verify);
  }

  /// Reconstructs one generation and its captured world and physics operation.
  public static Optional<CapturedSolverInputs> capturedSolverInputs(
      EditorResult.RegisteredLoad load,
      EditorResult.Metadata metadata,
      EditorResult.SiteConstraints constraints)
      throws EngineIoException {
    var generation = CapturedRegistration.generation(load, metadata);
    return generation.isEmpty()
        ? Optional.empty()
        : CapturedPhysics.prepare(generation.orElseThrow(), constraints);
  }

  /// The design files a solve's changes rewrite, printed into the captured text and judged by
  /// binding the site they leave under the captured components, or why the changes are refused.
  public static DesignRewrite rewriteDesign(Path site, DesignRewrite.Request request)
      throws EngineIoException {
    return DesignCheck.check(site, request);
  }

  /// Binds a single member edit using the same printer and site checks as a solve proposal. The
  /// proposed solution and its other changes are checked only after the solver returns.
  public static EditorResult.SolvedBinding projectMembers(Path site, DesignRewrite.Request request)
      throws EngineIoException {
    return DesignCheck.projectMembers(site, request);
  }

  /// The names that the named blocks of captured design files hold, which no new block takes.
  public static Set<String> blockNames(Map<String, EditorResult.Source> sources) {
    return DesignPrinter.names(sources);
  }

  /// Local names in the selected assembly, including declarations in its locked libraries.
  public static Set<String> blockNames(
      WorldLayout layout, Set<String> libraries, Map<String, EditorResult.Source> sources) {
    return DesignPrinter.names(sources, layout, List.copyOf(libraries));
  }

  /// Add generated paths retained with the binding to the written declaration namespace.
  public static Set<String> reservations(
      Set<String> written, EditorResult.Metadata metadata, List<EditorResult.Element> elements) {
    return DesignPrinter.reservations(written, metadata, elements);
  }

  /// Why a name in the retained binding is unavailable to a scratch tool.
  public Optional<MemberEdit.Template> refusedName(
      Map<String, EditorResult.Source> sources,
      EditorResult.Metadata metadata,
      List<EditorResult.Element> elements,
      String name) {
    return DesignPrinter.refusedName(sources, layout, metadata, elements, name);
  }

  /// Why new blocks cannot go to a design file, or nothing: it has to be a captured design file
  /// other than `site.ae` and those of libraries, or one that the site could have and has nothing.
  ///
  /// @param libraries the roots of the site's locked libraries
  public static String refusedDesignFile(
      Path site, Set<String> libraries, Set<String> captured, String path)
      throws EngineIoException {
    return DesignPrinter.refusedFile(site, libraries, captured, captured, path);
  }

  /// Check a world design against captured files and the other paths reserved by this edit.
  public static String refusedDesignFile(
      WorldLayout layout, Set<String> captured, Set<String> others, String path)
      throws EngineIoException {
    return DesignPrinter.refusedFile(layout, captured, others, path);
  }

  /// Why a survey's new data file cannot be written at a path below `data/`, or nothing.
  ///
  /// @param open the paths of the open documents, which count as files
  public static String refusedDataFile(Path site, Set<String> open, String path)
      throws EngineIoException {
    return SiteDirectory.refusedDataFile(site, open, path);
  }

  /// Whether the site lists a data file, or has a document open, at a path below `data/`, with
  /// letter case and composition left out.
  public static boolean hasDataFile(Path site, Set<String> open, String path)
      throws EngineIoException {
    return SiteDirectory.holdsDataFile(site, open, path);
  }

  /// The digest that `digest()` gives for an element once member values are written in its block,
  /// or empty when the block cannot be written with them. The arguments are those of
  /// [#printProposal].
  public static Optional<byte[]> editedDigest(
      String path,
      byte[] source,
      Place.Position start,
      EditorResult.Kind kind,
      Map<String, String> values,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    return DesignPrinter.digestTexts(
            path, source, start, kind, values, inputs, libraries, libraryIds)
        .map(Digests::ownOfTexts);
  }

  /// Encodes the settings and constraints retained for a solved-data member, for a solve that asked
  /// for the protections and observed nothing else.
  public static byte[] solvedContext(
      EditorResult.SolvedBinding binding, String element, String member) {
    return SolvedContext.of(binding, element, member);
  }

  /// Encodes the additional observations from the solver with its retained constraints. The
  /// protections are recorded only when the solver asked for them.
  public static byte[] solvedContext(
      EditorResult.SolvedBinding binding,
      String element,
      String member,
      JsonObject observed,
      EditorResult.ProtectionsRead protectionsRead) {
    return SolvedContext.of(binding, element, member, observed, protectionsRead);
  }

  /// Encodes a solve that also received peer views. Their names extend the scope of scalar
  /// evidence, including the decision to record an empty list of inheritance lookups.
  ///
  /// @param binding the captured design and settings
  /// @param element the target of the solve
  /// @param member the solved member the context accompanies
  /// @param observed inputs the solver read
  /// @param protectionsRead whether the solver asked about protections
  /// @param peerViews names of the elements the solver received as peer views
  /// @return the canonical context bytes
  public static byte[] solvedContext(
      EditorResult.SolvedBinding binding,
      String element,
      String member,
      JsonObject observed,
      EditorResult.ProtectionsRead protectionsRead,
      Set<String> peerViews) {
    return SolvedContext.of(binding, element, member, observed, protectionsRead, peerViews);
  }

  /// The full protection answer shared by the solved context and the acceptance proof.
  public static JsonArray newElementProtectionRows(EditorResult.SiteConstraints constraints) {
    return SolvedContext.protections(constraints.protectionsByName());
  }

  /// Frames a solver's payload with the context retained for its solve.
  public static byte[] solvedEnvelope(byte[] context, byte[] payload) {
    return SolvedData.write(context, payload);
  }

  /// Frame the old context and the new evidence together for an opted-in solution.
  public static byte[] solvedEnvelope(byte[] context, byte[] payload, ValueEvidence evidence) {
    return SolvedData.write(context, payload, evidence);
  }

  /// Only a structurally valid feature record can supply a publication.
  public static Optional<ValueEvidence> solvedValues(byte[] bytes) {
    return SolvedData.read(bytes).flatMap(SolvedData.Envelope::values);
  }

  /// A guarded job must still see its original peer answers before applying its own edits.
  public static boolean originalPeersMatch(
      byte[] bytes, EditorResult.SolvedBinding binding, String target) {
    return SolvedData.readOriginal(bytes)
        .filter(envelope -> envelope.originalPeers(binding, target).matches())
        .isPresent();
  }

  /// Independently replay an ordinary member's envelope when a lowerer reports the whole element
  /// stale. Store-dependent answers require the full preflight verdict.
  public static boolean ordinaryMemberMatches(
      byte[] bytes, EditorResult.SolvedBinding binding, String target, String member) {
    return SolvedData.read(bytes)
        .filter(envelope ->
            envelope.builders().isEmpty()
                && envelope.firstBlocks().isEmpty()
                && envelope.originalBlocks().isEmpty()
                && envelope.wholeOwnership().isEmpty())
        .filter(envelope -> SolvedContext.matches(binding, target, member, envelope))
        .isPresent();
  }

  /// The digest that `digestOf` gives for an element whose data file members hold the given bytes,
  /// from the member texts its digests cover.
  ///
  /// @param memberTexts the canonical JSON bytes of the element's member texts
  /// @param files the bytes of each data file member's file, by member name
  /// @return the 32 bytes of the digest
  public static byte[] namedDigest(byte[] memberTexts, Map<String, byte[]> files) {
    return Digests.named(memberTexts, files);
  }

  /// The digest that `dataFileDigest` gives for a data file member whose `dataFile` gives the bytes
  /// left in the buffer.
  ///
  /// @return the 32 bytes of the digest
  public static byte[] dataFileDigest(ByteBuffer bytes) {
    return Digests.file(bytes);
  }

  /// Reads the payload of a structurally valid solved-data file.
  ///
  /// @throws IllegalStateException when the file is not a valid envelope
  public static ByteBuffer solvedPayload(byte[] bytes, String member) {
    var envelope =
        SolvedData.read(bytes)
            .orElseThrow(() -> new IllegalStateException("invalid solved data: " + member));
    return ByteBuffer.wrap(envelope.payload()).asReadOnlyBuffer();
  }

  /// The editor exposes world-relative paths. Member declarations refer to assembly-local data.
  private List<EditorResult.Input> printerInputs(List<EditorResult.Input> inputs) {
    return layout == null ? inputs : DesignPrinter.localInputs(inputs, layout.assembly() + "/");
  }

  /// Check a target before an interactive tool opens a session over it.
  public static Optional<MemberEdit.Template> refusedMember(
      EditorResult.Source source, Place.Position start) {
    return MemberPrinter.refusal(source.bytes(), start);
  }

  /// Gives a canonical block edit using declarations and data captured by an editor compile.
  public MemberEdit printMember(
      String path,
      byte[] source,
      Place.Position start,
      Map<String, MemberEdit.Declaration> members,
      String name,
      JsonValue value,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    return MemberPrinter.edit(
        path, source, start, members, name, value, printerInputs(inputs), libraries, libraryIds);
  }

  /// Gives a single insertion for a new settings block.
  public MemberEdit printFirstSettings(
      String path, byte[] source, MemberEdit.FirstSettings settings) {
    return MemberPrinter.firstSettings(path, source, settings);
  }

  /// Gives one canonical block edit for a proposal of member values in design syntax.
  public MemberEdit printProposal(
      String path,
      byte[] source,
      Place.Position start,
      Map<String, MemberEdit.Declaration> members,
      Map<String, String> edits,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    return MemberPrinter.proposal(
        path, source, start, members, edits, printerInputs(inputs), libraries, libraryIds);
  }

  /// Gives a canonical insertion for a proposal of a new element.
  public MemberEdit printScratch(
      String path,
      byte[] source,
      String kind,
      String name,
      Map<String, MemberEdit.Declaration> members,
      Map<String, String> edits,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    if (!editableDesign(path)) return new MemberEdit.UnknownBlock();
    return MemberPrinter.scratch(
        path, source, kind, name, members, edits, printerInputs(inputs), libraries, libraryIds);
  }

  /// Writes the design files and kits of the site in canonical form, or in check mode refuses when
  /// one is not in it. Nothing is written until every file has been read, so a refusal leaves the
  /// site as it was.
  ///
  /// @param files the files to format, each as a path relative to the site, or none for all of
  ///   them. A path that [#formats] does not accept is passed over.
  public Outcome<Formatted> format(FormatMode mode, List<String> files, Progress progress)
      throws EngineIoException {
    return format(mode, files, progress, _ -> {});
  }

  /// Retain the original text of refused files for explaining their findings.
  public Outcome<Formatted> format(
      FormatMode mode, List<String> files, Progress progress, Consumer<EditorResult> capture)
      throws EngineIoException {

    if (layout != null) OpenedWorld.requireWritable(layout);

    List<String> paths =
        formattable(files).stream()
            .filter(path -> files.isEmpty() || files.contains(path))
            .toList();
    var rewrites = new LinkedHashMap<String, byte[]>();
    var syntax = new ArrayList<Finding>();
    var originals = new LinkedHashMap<String, byte[]>();

    for (int i = 0; i < paths.size(); i++) {
      String path = paths.get(i);
      byte[] original = SiteDirectory.read(site, path);
      var formatted =
          layout == null || Formatter.isKit(path)
              ? Formatter.format(path, original)
              : Formatter.formatDesign(path, original);
      switch (formatted) {
        case Outcome.Done<CanonicalText>(var canonical) -> {
          if (!Arrays.equals(original, canonical.bytes())) {
            rewrites.put(path, canonical.bytes());
          }
        }
        case Outcome.Refused<CanonicalText>(var findings) -> {
          syntax.addAll(findings);
          originals.put(path, original);
        }
      }
      progress.reached(i + 1, paths.size());
    }

    if (!syntax.isEmpty()) capture.accept(FindingContext.sources(originals));
    return finishFormat(mode, paths.size(), rewrites, syntax);
  }

  /// Whether each path is one of a file that formatting the whole site reads.
  public boolean formats(List<String> files) throws EngineIoException {
    return Set.copyOf(formattable(files)).containsAll(files);
  }

  private List<String> formattable(List<String> files) throws EngineIoException {
    return layout == null
        ? SiteDirectory.formattable(site, files)
        : SiteDirectory.formattable(layout, files);
  }

  /// Applies the fixes the finding catalog marks mechanical across the site's own files, in passes
  /// until one applies none, then writes each design file whose canonical form differs from its
  /// bytes. It refuses, writing nothing, on a syntax finding of any file and on a finding of
  /// loading the lock and its components. A locked library's files are left as they are, and so are
  /// kits, which [#format] writes.
  public Outcome<Fixed> fix(Progress progress) throws EngineIoException {
    return fix(progress, _ -> {});
  }

  /// Retain the original designs for explaining a refusal.
  public Outcome<Fixed> fix(Progress progress, Consumer<EditorResult> capture)
      throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return (layout == null ? new SiteFixer(site) : new SiteFixer(layout)).fix(progress, capture);
  }

  /// Refuses on a syntax finding, or in check mode on a file that would change, and otherwise
  /// writes the files that change.
  private Outcome<Formatted> finishFormat(
      FormatMode mode, int files, Map<String, byte[]> rewrites, List<Finding> syntax)
      throws EngineIoException {
    if (!syntax.isEmpty()) {
      return new Outcome.Refused<>(syntax);
    }

    if (mode == FormatMode.CHECK && !rewrites.isEmpty()) {
      return new Outcome.Refused<>(
          rewrites.keySet().stream().map(Formatter::notCanonical).toList());
    }

    if (mode == FormatMode.REWRITE) {
      for (Map.Entry<String, byte[]> rewrite : rewrites.entrySet()) {
        SiteDirectory.write(site, rewrite.getKey(), rewrite.getValue());
      }
    }

    return new Outcome.Done<>(new Formatted(files, List.copyOf(rewrites.keySet())));
  }

  /// Adds components to the site's lock and their jars to the site, from the signed index a
  /// distribution file names or from jars on disk, or refuses and changes nothing. A run holds the
  /// lock of the site's components while it works, writes only the jars and `ae.lock`, and loads no
  /// class of a component.
  ///
  /// @param readTimeout how long a request waits for a byte of the host's answer before the run
  ///   ends as an I/O failure, [#COMPONENT_READ_TIMEOUT] for a caller that has no reason to change
  ///   it
  /// @param levels the authoring API levels a part of an added jar may be built against, which the
  ///   caller that loads parts knows
  public Outcome<ComponentsAdded> addComponents(
      ComponentSource source, Duration readTimeout, AuthoringLevels levels)
      throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return (layout == null
            ? new ComponentAdder(site, readTimeout)
            : new ComponentAdder(layout, readTimeout))
        .add(source, levels);
  }

  /// Removes components from the world's lock, each with the library that came with it, or refuses
  /// and changes nothing. A run holds the lock of the world's components while it works, writes
  /// only the lock file, deletes nothing, and loads no class of a component.
  public static Outcome<ComponentsRemoved> removeComponents(WorldLayout layout, List<String> ids)
      throws EngineIoException {
    return new ComponentRemover(layout).remove(ids);
  }

  /// Whether a text may be a component id on the command line of `ae component`.
  public static boolean isComponentId(String text) {
    return SiteLock.isComponentId(text);
  }

  /// Whether a text may be a component version on the command line of `ae component add`:
  /// `MAJOR.MINOR.PATCH` in decimal, with no leading zero and at most nine digits in each number.
  public static boolean isComponentVersion(String text) {
    return ComponentVersion.parse(text).isPresent();
  }

  /// The one known name close to a misspelled one, as a design file's names are suggested, or
  /// nothing when no name is closer than every other. For the command line, whose commands and
  /// options are suggested the same way.
  public static Optional<String> closestName(String written, Collection<String> known) {
    return Near.single(written, known);
  }

  // Plan

  /// Fetches the registry dump of the server `server` of the `servers` file, and stores it in the
  /// site under its hash. Gives the stored path, relative to the site.
  public Outcome<String> fetchRegistry(String servers, String server) throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return snapshots().fetchRegistry(servers, server);
  }

  /// Fetches a snapshot of a box of chunks from the server `server` of the `servers` file, and
  /// stores it in the site under its hash. Gives the stored path, relative to the site, and the
  /// chunks of the snapshot that hold no blocks.
  public Outcome<FetchedSnapshot> fetchSnapshot(String servers, String server, SnapshotBox box)
      throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return snapshots().fetchSnapshot(servers, server, box);
  }

  /// Fetch a registry once for the entire world, independent of the invoking assembly.
  public static Outcome<String> fetchRegistry(WorldView world, String servers, String server)
      throws EngineIoException {
    return fetch(world, null, store -> store.fetchRegistry(servers, server));
  }

  /// Fetch a box in a dimension declared by any assembly of the world.
  public static Outcome<FetchedSnapshot> fetchSnapshot(
      WorldView world, String servers, String server, SnapshotBox box) throws EngineIoException {
    return fetch(world, box.dimension(), store -> store.fetchSnapshot(servers, server, box));
  }

  /// Fetch or resume tiles in the same world store as individual boxes.
  public static Outcome<FetchedSnapshot> fetchTiles(
      WorldView world, String servers, String server, TileFetch request, TileListener listener)
      throws EngineIoException {
    return fetch(
        world, request.dimension(), store -> store.fetchTiles(servers, server, request, listener));
  }

  /// A registry, snapshot or tile operation on the checked world store.
  @FunctionalInterface
  private interface Fetch<T> {
    /// Run the request against the store while its world remains selected.
    Outcome<T> run(SnapshotStore store) throws EngineIoException;
  }

  /// Keep the world lock through the final write, including every tile and its journal. The store
  /// takes its usual snapshot lock inside this boundary and still checks the answer's dimension.
  private static <T> Outcome<T> fetch(WorldView world, @Nullable String dimension, Fetch<T> work)
      throws EngineIoException {
    if (world instanceof WorldLayout ordinary) {
      OpenedWorld.requireWritable(ordinary);
      return work.run(new SnapshotStore(ordinary));
    }
    if (!(world instanceof OpenedWorld shared)) {
      throw new IllegalArgumentException("Expected a validated world.");
    }
    OpenedWorld.requireSharedPublication(shared);
    try (var _ = IndexFiles.planningLock(shared)) {
      OpenedWorld.requireSharedPublication(shared);
      var views = OpenedWorld.readAll(shared.root());
      var first = views.getFirst();
      if (!first.world().equals(shared.world()) || !first.features().equals(shared.features())) {
        throw new WorldView.Invalid(OpenedWorld.WORLD, "The world changed. Reopen the world.");
      }
      var pending = PendingOperation.preflight(first);
      if (pending.isPresent()) return new Outcome.Refused<>(List.of(pending.orElseThrow()));
      var selected = views.stream().filter(view -> view.dimension().equals(dimension)).findFirst();
      // An unmatched dimension reaches the store's existing refusal before contacting a server.
      return work.run(new SnapshotStore(selected.orElse(first)));
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(OpenedWorld.WORLD, "reopening the world for fetch", failure);
    }
  }

  /// Asks the server `server` of the `servers` file for its info and gives its game, mod, protocol
  /// and dimensions. It sends the one request `GET /v1/info`, reads the answer as a fetch reads it
  /// before anything else, and stores and locks nothing.
  public Outcome<ServerInfo> info(String servers, String server) throws EngineIoException {
    return ServerInfoReader.read(site, servers, server);
  }

  /// Reads the cells of a box from the stored snapshot or manifest the query names, as runs along
  /// x. It reads only the files of the snapshot, contacts no server, and stores and locks nothing.
  /// A box of more cells than [BoxQuery#MAX_CELLS] is refused before any file is read.
  public Outcome<Queried> query(BoxQuery query) throws EngineIoException {
    return layout == null ? BoxReader.read(site, query) : BoxReader.read(layout, query);
  }

  /// Removes the manifests, and the files of the snapshot store, that no plan, `--keep` selector or
  /// manifest it keeps names, and with the request's `abandonFetches` the journals of interrupted
  /// fetches too, or with its `dryRun` only lists them. Writes nothing else, and refuses while a
  /// fetch, a plan or another prune runs on the site.
  public Outcome<Pruned> pruneSnapshots(PruneRequest request) throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    var plans = new PlanLayout(PlanPaths.PLANS, PlanPaths.MANIFEST);
    return layout == null
        ? new SnapshotPruner(site, plans).prune(request)
        : new SnapshotPruner(layout).prune(request);
  }

  /// Fetches the tiles of some regions from the server `server` of the `servers` file in one
  /// stream, stores each in the site under its hash, and once all are stored writes the manifest
  /// that lists them. Tells the listener of each tile as it is stored or found stored. Gives the
  /// path of the manifest, relative to the site, and the chunks of its tiles that hold no blocks.
  public Outcome<FetchedSnapshot> fetchTiles(
      String servers, String server, TileFetch request, TileListener listener)
      throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return snapshots().fetchTiles(servers, server, request, listener);
  }

  /// Whether regions can be fetched together: no chunk is in two of them, and they cut into at most
  /// 4,096 tiles in all.
  public static boolean areFetchRegions(List<Region> regions) {
    return RegionTiles.acceptable(regions);
  }

  /// Compiles the site against the stored snapshot and registry dump the prefixes name into a plan.
  public Outcome<Planned> plan(DigestPrefix snapshot, DigestPrefix registry)
      throws EngineIoException {
    return planner().plan(snapshot, registry);
  }

  /// Compiles the plan as [#plan(DigestPrefix, DigestPrefix)] does, and runs `beforeWrite` once, on
  /// the calling thread, when the compile has made a plan and before the first file is written. A
  /// compile that refuses or throws never runs it. It lets a caller that must write nothing until
  /// it has decided to proceed hold that decision, and the engine reads no clock for it.
  public Outcome<Planned> plan(DigestPrefix snapshot, DigestPrefix registry, Runnable beforeWrite)
      throws EngineIoException {
    return planner().plan(snapshot, registry, beforeWrite);
  }

  /// Publish the selected plan and retain the same compile's evidence for its findings.
  public Outcome<Planned> plan(
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      Runnable beforeWrite,
      Consumer<EditorResult> capture)
      throws EngineIoException {
    return planner().plan(snapshot, registry, stage, beforeWrite, capture);
  }

  /// Compiles against open design buffers with whichever stored files are selected, running only
  /// the checks the usable ones allow, and writes no plan, trace or protections. The engine keeps
  /// the last snapshot an editor compile loaded, and a compile of the same unchanged file reuses it
  /// instead of reading it again.
  public EditorResult compileForEditor(EditorInputs inputs, Map<String, byte[]> buffers)
      throws EngineIoException {
    return planner().editor(inputs, buffers);
  }

  /// Compiles as [#compileForEditor(EditorInputs, Map)] does, with proposed solved files standing
  /// in place of those on disk, so that a run can say what its proposals would leave to solve.
  ///
  /// @param solved the bytes of each proposed solved file, by its path under the site
  public EditorResult compileWithProposals(
      EditorInputs inputs, Map<String, byte[]> buffers, Map<String, byte[]> solved)
      throws EngineIoException {
    return planner().proposing(solved).editor(inputs, buffers);
  }

  /// One stale solve's successive proposal compiles. Each compile uses its own engine and reads the
  /// current inputs. Only checked solved records can be reused, by their complete bytes.
  public static final class ProposalCompiles {
    private final SolvedData.Review review = new SolvedData.Review();

    /// Start with no saved records for a new run.
    public ProposalCompiles() {}

    /// Compile one prefix with the supplied engine, against its current files and these proposals.
    public EditorResult compile(
        Engine engine, EditorInputs inputs, Map<String, byte[]> buffers, Map<String, byte[]> solved)
        throws EngineIoException {
      return review.during(() -> engine.compileWithProposals(inputs, buffers, solved));
    }
  }

  /// Reads what [#compileForEditor(EditorInputs, Map)] would read for the same buffers and stored
  /// files, from files alone: it loads no component, so no component's code runs, and writes
  /// nothing. It gives the identity records of those inputs and their effective design sources, so
  /// an editor can tell a compile's inputs apart before the compile runs and answer what a tolerant
  /// parse answers without one.
  public EditorCapture captureForEditor(EditorInputs inputs, Map<String, byte[]> buffers)
      throws EngineIoException {
    return planner().capture(inputs, buffers);
  }

  /// Read the selected assembly's editor inputs without granting access to commands or recovery.
  public static EditorCapture captureAssembly(
      Path root, String assembly, EditorInputs inputs, Map<String, byte[]> buffers)
      throws IOException {
    var view = OpenedWorld.readAssembly(root, assembly);
    return new Planner(
            view, EngineBuild.current(), new ComponentRegistry.Session(), new SnapshotCache())
        .capture(inputs, buffers);
  }

  /// Explains every diagnostic of an editor compile from what that compile captured, in the order
  /// of [EditorResult#diagnostics()].
  public List<Explanation> editorExplanations(EditorResult result) {
    return new Explainer(result).explainAll();
  }

  /// Judges a selector of a stored snapshot by the rules of `ae plan`, without compiling.
  public StoredResolution resolveSnapshot(DigestPrefix selector) throws EngineIoException {
    return resolveSnapshot(selector, _ -> Optional.empty());
  }

  /// Judge a snapshot against the editor's open headers, or their disk text when closed.
  public StoredResolution resolveSnapshot(
      DigestPrefix selector, Function<String, Optional<String>> openText) throws EngineIoException {
    var world = layout;
    if (world == null) return Planner.resolve(site, StoredKind.SNAPSHOT, selector);
    var buffers = new LinkedHashMap<String, byte[]>();
    for (String path : List.of("world.ae", world.assembly() + "/assembly.ae")) {
      openText
          .apply(path)
          .ifPresent(text -> buffers.put(path, text.getBytes(StandardCharsets.UTF_8)));
    }
    return Planner.resolveSnapshot(world, selector, buffers);
  }

  /// Judges a selector of a stored registry dump by the rules of `ae plan`, without compiling.
  public StoredResolution resolveRegistry(DigestPrefix selector) throws EngineIoException {
    return layout == null
        ? Planner.resolve(site, StoredKind.REGISTRY, selector)
        : Planner.resolve(layout, StoredKind.REGISTRY, selector);
  }

  /// Reports the first misspelled reserved site directory without opening any store or solved file.
  public static Optional<Finding> reservedPathSpelling(Path site) throws java.io.IOException {
    return org.assemblyengine.engine.language.SolvedFiles.firstSpelling(site);
  }

  /// Returns the discovered identity of an absolute editor document path, or empty when it is
  /// ineligible. Reads the lock and site directory without loading components.
  public Optional<String> editorDocumentPath(Path path) throws EngineIoException {
    List<String> libraries = libraries();
    return layout == null
        ? SiteDirectory.editorDocumentPath(site, libraries, path)
        : SiteDirectory.editorDocumentPath(layout, libraries, path);
  }

  private List<String> libraries() throws EngineIoException {
    return (layout == null ? LockedLibraries.paths(site) : LockedLibraries.paths(layout))
        .orElse(List.of());
  }

  /// Returns the identity of an absolute editor document path that is a kit among the data files of
  /// the site or of a locked library, or empty. A kit is no design document, so it is not among a
  /// compile's sources, though a compile reads an editor's text of it.
  public Optional<String> editorKitPath(Path path) throws EngineIoException {
    List<String> libraries = libraries();
    var world = layout;
    if (world != null) {
      return SiteDirectory.editorDataPath(world, libraries, path)
          .filter(Formatter::isKit)
          .filter(name -> !name.startsWith(world.assembly() + "/data/solved/"))
          .filter(name -> !org.assemblyengine.engine.language.SolvedFiles.reserved(name));
    }
    return SiteDirectory.editorKitPath(site, libraries, path);
  }

  /// Whether a path relative to the site is a file of a locked library, which an editor request may
  /// read and never change.
  public static boolean isLibraryFile(String path) {
    return EditorQueries.isLibraryFile(path);
  }

  /// Classifies an absolute watched path without reading archives or loading components.
  public Optional<WatchedInput> editorWatchedPath(Path path) throws EngineIoException {
    if (!path.isAbsolute()) {
      return Optional.empty();
    }
    String lock = layout == null ? "ae.lock" : "world.lock";
    if (layout != null && path.equals(site.resolve(SolutionBindings.path(layout)))) {
      return Optional.of(new WatchedInput(WatchedInput.Kind.DATA, SolutionBindings.path(layout)));
    }
    if (path.normalize().equals(site.toAbsolutePath().normalize().resolve(lock))) {
      return Optional.of(new WatchedInput(WatchedInput.Kind.LOCK, lock));
    }
    Optional<String> jar =
        layout == null ? LockedJars.watched(site, path) : LockedJars.watched(layout, path);
    if (jar.isPresent()) {
      return Optional.of(new WatchedInput(WatchedInput.Kind.JAR, jar.get()));
    }

    List<String> libraries = libraries();
    Optional<String> design =
        layout == null
            ? SiteDirectory.editorDocumentPath(site, libraries, path)
            : SiteDirectory.editorDocumentPath(layout, libraries, path);
    if (design.isPresent()) {
      return Optional.of(new WatchedInput(WatchedInput.Kind.DESIGN, design.get()));
    }
    return (layout == null
            ? SiteDirectory.editorDataPath(site, libraries, path)
            : SiteDirectory.editorDataPath(layout, libraries, path))
        .map(identity -> new WatchedInput(WatchedInput.Kind.DATA, identity));
  }

  /// Completes a captured document at a zero-based code-point offset.
  public List<EditorQuery.Completion> editorCompletion(
      EditorResult result, String path, int offset) {
    return new EditorQueries(result).completion(path, offset);
  }

  /// Describes a supported token or captured diagnostic at a code-point offset.
  public Optional<EditorQuery.Hover> editorHover(EditorResult result, String path, int offset) {
    return new EditorQueries(result).hover(path, offset);
  }

  /// Scans a captured source once for the range of each of its tokens, so that any number of places
  /// in it can be looked up.
  public TokenRanges editorTokenRanges(EditorResult result, String path) {
    return EditorTokenRanges.of(result, path);
  }

  /// Finds an unambiguous typed reference's declaration.
  public List<EditorQuery.Range> editorDefinition(EditorResult result, String path, int offset) {
    return new EditorQueries(result).definition(path, offset);
  }

  /// Finds typed references to a selected element.
  public List<EditorQuery.Range> editorReferences(
      EditorResult result, String path, int offset, EditorQuery.Declaration declaration) {
    return new EditorQueries(result).references(path, offset, declaration);
  }

  /// The word of a local name at a code-point offset, when it can be renamed from there.
  public Optional<EditorQuery.Range> editorPrepareRename(
      EditorResult result, String path, int offset) {
    return new EditorQueries(result).prepareRename(path, offset);
  }

  /// Renames a name local to an element, or says why it cannot.
  public EditorQuery.Rename editorRename(
      EditorResult result, String path, int offset, String name) {
    return new EditorQueries(result).rename(path, offset, name);
  }

  /// Lists a captured document's named elements in source order.
  public List<EditorQuery.Symbol> editorSymbols(EditorResult result, String path) {
    return new EditorQueries(result).symbols(path);
  }

  /// Gives the declared type of a kernel member, including a member not written in the design.
  public static Optional<String> kernelMemberType(String kind, String member) {
    return EditorQueries.kernelMemberType(kind, member);
  }

  /// Returns canonical text without writing a captured document, or empty on syntax refusal and for
  /// a file of a locked library.
  public Optional<String> editorFormat(EditorResult result, String path) {
    return new EditorQueries(result).format(path);
  }

  /// Returns the canonical text of a file's bytes, in the form its path names, or empty when they
  /// have none. It reads nothing from disk.
  public static Optional<String> canonicalText(String path, byte[] bytes) {
    return switch (Formatter.format(path, bytes)) {
      case Outcome.Done<CanonicalText>(var canonical) -> Optional.of(canonical.text());
      case Outcome.Refused<CanonicalText> _ -> Optional.empty();
    };
  }

  /// Reads a project-relative kit and the selected registry without compiling a design.
  public Outcome<KitHeights> kitHeights(KitHeights.Query query) throws EngineIoException {
    return HeightQueries.read(site, layout, query);
  }

  /// Gives the kit a text reads as, or its findings. It reads nothing from disk.
  public static KitRead readKit(String text) {
    return KitGrids.read(text);
  }

  /// Gives the edits of a kit's text that paint the grids of its sections, no two of one name, or
  /// why it cannot be painted. It reads and writes nothing on disk.
  public static KitPaint paintKit(String text, List<KitPaint.Section> sections) {
    return KitGrids.paint(text, sections);
  }

  /// Gives the blocks of the grid of a section of a kit's text, each as the text writes it, or why
  /// there are none. It reads nothing from disk.
  public static KitSection kitSection(String text, String section) {
    return KitSections.show(text, section, null);
  }

  /// As [#kitSection(String, String)], with each block in the state a plan would give it on a
  /// straight level path, predicted from what the recipe's design was captured with.
  public static KitSection kitSection(String text, String section, DesignRecipe recipe) {
    return KitSections.show(text, section, recipe);
  }

  /// Compiles the plan as [#plan] does, split into stages of at most `cells` cells.
  ///
  /// @param cells from 1 to [#MAX_STAGE_CELLS]
  public Outcome<Planned> planInStages(DigestPrefix snapshot, DigestPrefix registry, int cells)
      throws EngineIoException {
    return planner().plan(snapshot, registry, cells);
  }

  /// Compiles the staged plan as [#planInStages(DigestPrefix, DigestPrefix, int)] does, and runs
  /// `beforeWrite` as [#plan(DigestPrefix, DigestPrefix, Runnable)] does.
  public Outcome<Planned> planInStages(
      DigestPrefix snapshot, DigestPrefix registry, int cells, Runnable beforeWrite)
      throws EngineIoException {
    return planner().plan(snapshot, registry, cells, beforeWrite);
  }

  // Apply

  /// Applies the plan the prefix names to the server `server` of the `servers` file, and keeps a
  /// receipt of the transaction in the site.
  ///
  /// @param warned called with the warnings of a sandbox's comparison with its live servers, when
  ///   there are any, as soon as the comparison ends, so that a refusal or a failure later in the
  ///   apply cannot lose them
  public ApplyOutcome apply(
      DigestPrefix plan,
      String servers,
      String server,
      ApplyMode mode,
      Consumer<List<Finding>> warned)
      throws EngineIoException {
    return (layout == null ? new Applier(site) : new Applier(layout))
        .apply(plan, servers, server, mode, warned);
  }

  /// Applies the plan as [#apply(DigestPrefix, String, String, ApplyMode, Consumer)] does, with
  /// progress for a staged plan.
  ///
  /// @param finished called with the full plan id and each stage applied by this run, once its
  ///   receipt is done and merged into the index. It runs under the index lock before the next
  ///   stage begins, so the caller can report that stage even if a later one fails. A callback
  ///   exception ends the run after that stage has been committed.
  public ApplyOutcome apply(
      DigestPrefix plan,
      String servers,
      String server,
      ApplyMode mode,
      Consumer<List<Finding>> warned,
      BiConsumer<String, ApplyOutcome.Sent> finished)
      throws EngineIoException {
    return (layout == null ? new Applier(site) : new Applier(layout))
        .apply(plan, servers, server, mode, warned, finished);
  }

  /// Reconcile only recorded work and return the receipt IDs in history order.
  public static Outcome<List<String>> settle(WorldLayout layout, String servers)
      throws EngineIoException {
    return Reconciler.settle(layout, servers)
        .map(receipts -> receipts.stream().map(receipt -> receipt.id()).toList());
  }

  /// A shared world can settle its recorded publication without granting receipt or index writes.
  public static Outcome<List<String>> settle(WorldView layout, String servers)
      throws EngineIoException {
    if (layout instanceof WorldLayout ordinary) return settle(ordinary, servers);
    if (layout instanceof OpenedWorld shared) {
      return SharedPublication.settle(shared).map(_ -> List.of());
    }
    throw new IllegalArgumentException("Expected a validated world.");
  }

  /// Rolls back the apply receipt on the server `server` of the `servers` file: a sandbox, or the
  /// live server it was applied to.
  public RollbackOutcome rollBack(String receipt, String servers, String server)
      throws EngineIoException {
    return (layout == null ? new Rollbacker(site) : new Rollbacker(layout))
        .rollBack(receipt, servers, server);
  }

  /// Reports a fallback to exact expectations before submission, even if the rollback then fails.
  public RollbackOutcome rollBack(
      String receipt, String servers, String server, Consumer<List<Finding>> warned)
      throws EngineIoException {
    return (layout == null ? new Rollbacker(site, warned) : new Rollbacker(layout, warned))
        .rollBack(receipt, servers, server);
  }

  /// Rolls back every done stage of the plan of the apply receipt that was sent to the receipt's
  /// server, last stage first, on the server `server` of the `servers` file.
  ///
  /// @param finished called with each stage as soon as its rollback ends, so that a failure at a
  ///   later stage still leaves the caller the stages that were rolled back
  public RollbackOutcome rollBackStages(
      String receipt,
      String servers,
      String server,
      Consumer<RollbackOutcome.StageRolledBack> finished)
      throws EngineIoException {
    return (layout == null ? new Rollbacker(site) : new Rollbacker(layout))
        .rollBackStages(receipt, servers, server, finished);
  }

  /// Reports each fallback before the corresponding stage and each completed stage as it ends.
  public RollbackOutcome rollBackStages(
      String receipt,
      String servers,
      String server,
      Consumer<List<Finding>> warned,
      Consumer<RollbackOutcome.StageRolledBack> finished)
      throws EngineIoException {
    return (layout == null ? new Rollbacker(site, warned) : new Rollbacker(layout, warned))
        .rollBackStages(receipt, servers, server, finished);
  }

  /// Answers whether the build the apply receipt applied landed, against the stored snapshot the
  /// prefix names, a snapshot read after the apply.
  public Verification check(String receipt, DigestPrefix snapshot) throws EngineIoException {
    return (layout == null ? new Verifier(site) : new Verifier(layout)).verify(receipt, snapshot);
  }

  /// Compares completed reversals with one saved snapshot using only local evidence.
  public RestorationComparison compareRollback(RestorationComparison.Query query)
      throws EngineIoException {
    return (layout == null ? new RollbackComparison(site) : new RollbackComparison(layout))
        .compare(query);
  }

  // Inspect

  /// Draws one view of a plan as one image kind into the plan's renders.
  public RenderOutcome render(RenderRequest request) throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return (layout == null ? new Renderer(site) : new Renderer(layout)).render(request);
  }

  /// Whether a text may be the name of whoever looked at the renders of a plan.
  public static boolean isNoteName(String text) {
    return InspectionNote.isName(text);
  }

  /// Whether a path may be a render of the plan in a note.
  public static boolean isNoteRender(String planId, String path) {
    return InspectionNote.isRender(planId, path);
  }

  /// Check a render in the actual store declared for this plan.
  public static boolean isNoteRender(WorldLayout layout, String planId, String path) {
    return InspectionNote.isRender(layout, planId, path);
  }

  /// Notes that `by` looked at the renders of the plan, each a path [#isNoteRender] accepts and
  /// none given twice.
  public Outcome<Noted> note(String plan, String by, List<String> renders)
      throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return (layout == null ? new InspectionNote(site) : new InspectionNote(layout))
        .note(plan, by, renders);
  }

  /// Whether a path may be a render of the plan in a note of its rollback.
  public static boolean isRollbackNoteRender(String planId, String path) {
    return InspectionNote.isRollbackRender(planId, path);
  }

  /// Check a rollback image in the actual store declared for this plan.
  public static boolean isRollbackNoteRender(WorldLayout layout, String planId, String path) {
    return InspectionNote.isRollbackRender(layout, planId, path);
  }

  /// Notes that `by` looked at the renders of the plan for its rollback, each a path
  /// [#isRollbackNoteRender] accepts and none given twice.
  public Outcome<Noted> noteRollback(String plan, String by, List<String> renders)
      throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return (layout == null ? new InspectionNote(site) : new InspectionNote(layout))
        .noteRollback(plan, by, renders);
  }

  /// Verifies that the ownership index of the site agrees with its contract.
  public Outcome<IndexVerified> verifyIndex() throws EngineIoException {
    return (layout == null ? new IndexVerifier(site) : new IndexVerifier(layout)).verify();
  }

  /// Answers whether the ownership index has drift against the stored snapshot the prefix names.
  public DiffOutcome diffIndex(DigestPrefix snapshot) throws EngineIoException {
    return (layout == null ? new DriftJudge(site) : new DriftJudge(layout)).diff(snapshot);
  }

  /// Retires the records of the ownership index that drifted against the stored snapshot the prefix
  /// names. It has no undo.
  public Outcome<DriftAccepted> acceptDrift(DigestPrefix snapshot) throws EngineIoException {
    return (layout == null ? new DriftJudge(site) : new DriftJudge(layout)).accept(snapshot);
  }

  /// Removes abandoned scene scratch files before a serving session reads its client.
  public static void recoverScene(Path site) throws EngineIoException {
    new SceneStore(site).recover();
  }

  /// Recover only the selected world's scratch files after a matching Studio handshake.
  public static void recoverScene(WorldLayout layout) throws EngineIoException {
    OpenedWorld.requireWritable(layout);
    new SceneStore(layout).recover();
  }

  /// Answers `ae/scene/tiles`: writes the scene tiles of a region that the scene store lacks, for
  /// the world layer of a stored snapshot and the design layer of the retained compile, and lists
  /// them, or refuses. The engine keeps the last snapshot a scene request loaded, apart from the
  /// one an editor compile keeps, and a request of the same unchanged file reuses it.
  ///
  /// @param params the request's parameters as the client sent them
  /// @param retained the latest bound compile of the editor session, or none
  /// @throws InterruptedException when the thread is interrupted between two tiles, which is how a
  ///   request is cancelled; the tiles written before stay whole and no scratch file is left
  public SceneReply sceneTiles(JsonValue params, RetainedCompile retained)
      throws EngineIoException, InterruptedException {
    return sceneTiles(params, () -> retained);
  }

  /// Answers a tiles request, obtaining the retained compile only when its design layer needs it.
  public SceneReply sceneTiles(JsonValue params, Supplier<RetainedCompile> retained)
      throws EngineIoException, InterruptedException {
    var selected =
        layout == null
            ? new SnapshotStore(site, sceneSnapshots)
            : new SnapshotStore(layout, sceneSnapshots);
    return new TilesRequest(sceneStore(), selected).answer(params, retained);
  }

  private SceneStore sceneStore() throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return layout == null ? new SceneStore(site) : new SceneStore(layout);
  }

  /// Answers `ae/scene/probeColumns` from exact saved inputs without entering a compile. The store
  /// verifies the selected bytes on each request so a changed file cannot answer for its old
  /// digest.
  public SceneReply probeColumns(JsonValue params) throws EngineIoException, InterruptedException {
    return ColumnProbe.answer(snapshots(), params);
  }

  /// Answers `ae/scene/designCells`: writes the cells every element of the retained compile plans
  /// to set in a box to a file of the scene store, or refuses.
  ///
  /// @param params the request's parameters as the client sent them
  /// @param retained the latest bound compile of the editor session, or none
  public SceneReply designCells(JsonValue params, RetainedCompile retained)
      throws EngineIoException {
    return designCells(params, () -> retained);
  }

  /// Answers a cells request, obtaining the retained compile after the preceding checks pass.
  public SceneReply designCells(JsonValue params, Supplier<RetainedCompile> retained)
      throws EngineIoException {
    return DesignCellsRequest.answer(sceneStore(), params, retained);
  }

  /// Removes every file of the scene store but the tiles and design cells files the request keeps,
  /// or with its `dryRun` only lists them, or refuses with nothing removed. Writes nothing else.
  public Outcome<ScenePruned> pruneScene(ScenePruneRequest request) throws EngineIoException {
    return new ScenePruner(sceneStore()).prune(request);
  }

  // Assets

  /// Merges the client jar, the mods and the packs the request names into one asset archive and
  /// writes it to the request's `out`. The paths of the request are relative to the site directory
  /// when they are not absolute, and the files they name need not lie in the site.
  ///
  /// @param progress told after each source of the request has been read
  public Outcome<AssetsBuilt> buildAssets(AssetsRequest request, Progress progress)
      throws EngineIoException {
    if (layout != null) OpenedWorld.requireWritable(layout);
    return new AssetsBuilder(site).build(request, progress);
  }
}
