package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.EditorCapture;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.engine.editor.StoredResolution;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.ownership.OriginalHistory;
import org.assemblyengine.engine.ownership.RecordedContent;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.lower.KitView;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.LockedJars;
import org.assemblyengine.engine.registry.LockedLibraries;
import org.assemblyengine.engine.solve.BuilderQueries;
import org.assemblyengine.engine.solve.CapturedWorld;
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
  /// The mask of a block that names nothing the game owns.
  private static final Mask NO_MASK = new Mask(List.of(), List.of(), List.of());

  private final Path site;
  private final String engineBuild;
  private final ComponentRegistry.Session editorComponents;
  private final SnapshotCache editorSnapshots;
  private Map<String, byte[]> proposed = Map.of();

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

  /// The designs and data files of an editor compile, with the text of each open kit and any
  /// proposed solved files in place of those on disk.
  private SiteDirectory.Opened editorSources(List<String> libraries, Map<String, byte[]> buffers)
      throws EngineIoException {
    var opened = SiteDirectory.captureOpen(site, libraries, buffers);
    return new SiteDirectory.Opened(opened.designs(), opened.data().with(proposed));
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
    try (StoreLocks.Hold lock = StoreLocks.plan(site)) {
      return lock.keeping(publish(compile(snapshot, registry), beforeWrite));
    }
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
    try (StoreLocks.Hold lock = StoreLocks.plan(site)) {
      return lock.keeping(publish(compile(snapshot, registry, stage), beforeWrite));
    }
  }

  /// Produces the bytes of a successful compile and publishes them, and forwards any refusal. The
  /// bytes are produced before `beforeWrite` runs, so a fault in producing them never runs it.
  private Outcome<Planned> publish(Outcome<CompiledPlan> compiled, Runnable beforeWrite)
      throws EngineIoException {
    return switch (compiled) {
      case Outcome.Refused<CompiledPlan> refused -> refused.refusedAs();
      case Outcome.Done<CompiledPlan> done -> {
        PlanFiles.Built files = done.value().files();
        byte[] protections = ProtectionsFile.of(done.value().site());
        beforeWrite.run();
        yield new Outcome.Done<>(new PlanPublisher(site).publish(files, protections));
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
    StoredInputs.Selection selection =
        StoredInputs.select(new SnapshotStore(site, editorSnapshots), selected);

    var registry = selection.registryInput().map(StoredInputs.RegistryInput::registry).orElse(null);
    Optional<StoredInputs.Loaded> loaded = selection.loaded();
    if (loaded.isPresent()) {
      Compilation compilation =
          components(
              selected.snapshot().orElseThrow(),
              loaded.orElseThrow(),
              captured,
              CompileMode.EDITOR);
      EditorResult planned =
          EditorProjection.of(compilation, EditorStatus.planned(selection, compilation), selection);
      return OpenKits.read(
          site,
          planned,
          captured,
          compilation.data().orElse(Map.of()),
          registry,
          compilation.families().orElse(null));
    }
    SourceOnly checked = sourceOnly(selection, captured);
    return OpenKits.read(
        site,
        EditorProjection.of(checked, selection),
        captured,
        checked.captured().data().orElse(Map.of()),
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
    List<String> libraries = LockedLibraries.paths(site).orElse(List.of());
    var opened = SiteDirectory.captureOpen(site, libraries, captured);
    var designs = opened.designs();
    var data = opened.data().bytes();
    List<EditorResult.Input> registryInputs =
        EditorProjection.registryInputs(LockedJars.read(site));
    StoredInputs.Selection selection =
        StoredInputs.select(new SnapshotStore(site, editorSnapshots), selected);
    List<EditorResult.Input> inputs =
        EditorProjection.inputs(
            designs, registryInputs, EditorProjection.stored(selection), data, Set.of());
    EditorResult parsed = EditorProjection.parsed(designs, registryInputs, inputs);
    return new EditorCapture(inputs, OpenKits.unjudged(site, parsed, captured, data));
  }

  /// Judges a selector of a stored file of a kind without compiling, by the rules of `ae plan`.
  public static StoredResolution resolve(Path site, StoredKind kind, DigestPrefix selector)
      throws EngineIoException {
    return StoredInputs.resolve(site, kind, selector);
  }

  /// What the checks that need no stored snapshot found.
  ///
  /// @param findings the findings in pipeline order: unreadable stored files, components, merges,
  ///   binding and reads
  /// @param families what the block packs declare, when the components loaded
  /// @param merges the merge findings, when a registry dump was read and the components loaded
  /// @param site the bound site, when binding succeeded
  /// @param unknownReads the bound extension elements whose reads cannot be read
  /// @param captured the designs, bound elements, inputs and kinds the checks captured
  record SourceOnly(
      List<Finding> findings,
      Optional<FamilyDeclarations> families,
      Optional<List<Finding>> merges,
      Optional<Site> site,
      List<Site.Extension> unknownReads,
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

  /// Loads the components and runs the checks that need no stored snapshot.
  private SourceOnly sourceOnly(StoredInputs.Selection selection, Map<String, byte[]> buffers)
      throws EngineIoException {
    var registry = selection.registryInput().map(StoredInputs.RegistryInput::registry);
    try (ComponentRegistry.Inspection inspection = editorComponents.inspect(site)) {
      List<EditorResult.Input> registryInputs = EditorProjection.registryInputs(inspection);
      var findings = new ArrayList<Finding>(selection.findings());

      if (inspection.outcome() instanceof Outcome.Refused<Loaded> refused) {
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

      Loaded components = ((Outcome.Done<Loaded>) inspection.outcome()).value();
      Optional<List<Finding>> merges =
          registry.map(dump -> ComponentRegistry.checkMerges(components.families(), dump));
      merges.ifPresent(findings::addAll);
      List<String> blockIds = registry.map(EditorProjection::blockIds).orElse(List.of());
      var blockStates =
          registry.map(EditorProjection::blockStates).orElse(EditorResult.BlockStates.NONE);
      return bind(
          selection,
          components,
          buffers,
          new Before(registryInputs, findings, merges, blockIds, blockStates));
    }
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
      Map<String, byte[]> buffers,
      Before before)
      throws EngineIoException {
    List<EditorResult.Input> registryInputs = before.registryInputs();
    var findings = new ArrayList<Finding>(before.findings());
    Kinds kinds = components.kinds();
    List<String> libraries = List.copyOf(kinds.libraries().keySet());
    var opened = editorSources(libraries, buffers);
    SiteDirectory.Capture designs = opened.designs();
    var capture = opened.data();
    var data = capture.bytes();
    Set<String> absentData = new TreeSet<>(CodePointOrder.INSTANCE);

    SiteCheck.Inspection binding =
        SiteCheck.inspect(
            designs.effective(),
            kinds,
            path -> {
              boolean present = data.containsKey(path);
              if (!present && SiteDirectory.recordAbsence(site, libraries, path))
                absentData.add(path);
              return present;
            },
            capture.solved());
    var registry = selection.registryInput().map(StoredInputs.RegistryInput::registry).orElse(null);
    FamilyDeclarations families = declarationsOf(components.families());
    SiteCheck.Inspection inspection =
        SiteKits.read(site, binding, data, registry, families).inspection();
    List<EditorResult.Input> inputs =
        EditorProjection.inputs(
            designs, registryInputs, EditorProjection.stored(selection), data, absentData);

    Optional<Site> bound = Optional.empty();
    List<Site.Extension> unknownReads = List.of();
    switch (inspection.outcome()) {
      case Outcome.Refused<Site> refused -> findings.addAll(refused.findings());
      case Outcome.Done<Site> done -> {
        bound = Optional.of(done.value());
        unknownReads = Lowering.unknownReads(done.value(), components.registrations());
        unknownReads.forEach(extension ->
            findings.add(
                new Finding.Named(
                    Code.LOWERING, Cause.UNKNOWN_READ, extension.place(), extension.name())));
      }
    }

    var metadata = EditorProjection.metadata(components, before.blockIds(), before.blockStates());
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
    return switch (StoredInputs.load(new SnapshotStore(site), snapshot, registry)) {
      case Outcome.Refused<StoredInputs.Loaded> refused -> refused(refused.findings());
      case Outcome.Done<StoredInputs.Loaded> loaded ->
          components(snapshot, loaded.value(), captured, mode);
    };
  }

  /// Compiles with the maximum number of cells in a stage, without writing a plan.
  Outcome<CompiledPlan> compile(DigestPrefix snapshot, DigestPrefix registry, int stage)
      throws EngineIoException {
    return switch (StoredInputs.load(new SnapshotStore(site), snapshot, registry)) {
      case Outcome.Refused<StoredInputs.Loaded> refused -> refused.refusedAs();
      case Outcome.Done<StoredInputs.Loaded> loaded ->
          components(snapshot, loaded.value(), stage).outcome();
    };
  }

  /// Loads the site's components and block packs, checks the families' merges against the registry
  /// dump, and compiles the site if neither gives a finding.
  private Compilation components(
      DigestPrefix name, StoredInputs.Loaded inputs, Map<String, byte[]> buffers, CompileMode mode)
      throws EngineIoException {
    if (mode == CompileMode.EDITOR) {
      try (ComponentRegistry.Inspection inspection = editorComponents.inspect(site)) {
        return components(
            name,
            inputs,
            buffers,
            mode,
            inspection.outcome(),
            EditorProjection.registryInputs(inspection));
      }
    }
    return components(name, inputs, buffers, mode, ComponentRegistry.load(site), List.of());
  }

  /// Compiles with this load and retains its captured input evidence on refusal.
  private Compilation components(
      DigestPrefix name,
      StoredInputs.Loaded inputs,
      Map<String, byte[]> buffers,
      CompileMode mode,
      Outcome<Loaded> outcome,
      List<EditorResult.Input> registryInputs)
      throws EngineIoException {
    return switch (outcome) {
      case Outcome.Refused<Loaded> refused -> refused(refused.findings(), registryInputs);
      case Outcome.Done<Loaded> done -> {
        Loaded loaded = done.value();
        List<Finding> merges = ComponentRegistry.checkMerges(loaded.families(), inputs.registry());

        yield merges.isEmpty()
            ? compile(
                new Compiling(
                    name, inputs, loaded, OptionalInt.empty(), buffers, mode, registryInputs))
            : refused(merges, registryInputs, declarationsOf(loaded.families()));
      }
    };
  }

  /// Loads the components and compiles with the given maximum stage size.
  private Compilation components(DigestPrefix name, StoredInputs.Loaded inputs, int stage)
      throws EngineIoException {
    return switch (ComponentRegistry.load(site)) {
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
    if (compiling.mode() == CompileMode.EDITOR) {
      var opened = editorSources(libraries, compiling.buffers());
      return compile(compiling, opened.designs(), opened.data());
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
    return new Compilation(
        result.outcome(),
        inspection.elements(),
        result.solved(),
        inspection.settings(),
        result.site(),
        result.lowered(),
        Optional.of(designs),
        Optional.of(compiling.stored()),
        compiling.mode() == CompileMode.EDITOR ? Optional.of(capturedData) : Optional.empty(),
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
        SiteCheck.inspect(
            designs.effective(),
            kinds,
            path -> {
              if (!editor && !SolvedFiles.reserved(path))
                return SiteDirectory.isDataFile(site, libraries, path);
              boolean present = capturedData.containsKey(path);
              if (editor && !present && SiteDirectory.recordAbsence(site, libraries, path))
                absentData.add(path);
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
                    capturedData,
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
            declarationsOf(compiling.components().families()));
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
  private static SiteCompilation sourceRefusal(
      Compiling compiling,
      InspectedSources source,
      Map<String, byte[]> capturedData,
      Outcome.Refused<Site> refused) {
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
        solvedBinding(source.inspection(), source.metadata(), compiled, compiling.components());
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
        editor ? built.lowered().map(_ -> new LazyDesign(built.design())) : Optional.empty();
    return new SiteCompilation(
        built.outcome(),
        built.solved(),
        Optional.of(compiled),
        built.lowered(),
        editorCells,
        design);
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
  private static Map<String, Map<String, SolveState>> editorFacts(
      SiteCheck.Inspection inspection,
      EditorResult.Metadata metadata,
      Map<String, byte[]> data,
      CapturedWorld world,
      Loaded components) {
    if (inspection.boundSite().isEmpty()
        || metadata.kinds().stream().noneMatch(kind -> !kind.solved().orElseThrow().isEmpty()))
      return Map.of();
    var site = inspection.boundSite().orElseThrow();
    var binding = solvedBinding(inspection, metadata, site, components);
    return SolvedPreflight.editorFacts(site, data, binding, world);
  }

  /// The same bound declarations and constraints govern lowering and editor facts.
  static SolvedBinding solvedBinding(
      SiteCheck.Inspection inspection,
      EditorResult.Metadata metadata,
      Site site,
      Loaded components) {
    return new SolvedBinding(
            metadata,
            inspection.uses().orElseThrow(),
            solvedConstraints(site),
            inspection.elements().orElseThrow().stream()
                .map(element -> EditorProjection.element(element, Map.of(), Map.of()))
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
    Loaded components = compiling.components();
    StoredInputs.Loaded stored = compiling.stored();

    // Each data file a member names is read once, here, so the model hash covers the bytes the
    // lowerers, the rules and the report contributors get whatever happens to the file afterwards.
    Map<String, byte[]> data =
        compiling.mode() == CompileMode.EDITOR
            ? namedData(compiled, capturedData)
            : readData(compiled, capturedData);
    List<Site.ModelFile> dataFiles = new ArrayList<>();
    data.forEach(
        (path, bytes) -> dataFiles.add(new Site.ModelFile(path, Fingerprint.of(bytes).text())));

    // An element reads the group of its own component, and the site's block for it.
    var settings = new GroupSettings(components.settings(), compiled.settings());
    var solveWorld = CapturedPhysics.planningWorld(stored, components);
    var reads = new StoreReads(site);
    var ownership = ownership(reads, stored.snapshot(), solveWorld, compiled, binding);
    var checked =
        (compiling.mode() == CompileMode.EDITOR
                ? SolvedPreflight.forEditor(compiled, data, binding, solveWorld, ownership)
                : SolvedPreflight.forPlan(compiled, data, binding, solveWorld, ownership))
            .withKits(views(kits, stored.registry()));
    var declared =
        new CellPlanner.Declared(
            components.conditions(),
            new Rules(components.rules(), checked.data(), settings),
            new Reports(components.reports(), checked.data(), settings));
    var source =
        new PlanFiles.Source(
            compiled,
            dataFiles,
            "sha256:" + stored.snapshotDigest(),
            stored.registryFile().bytes());

    Placement placement = place(compiling, compiled, declared, checked, reads);
    var solved = checked.factsAfterLowering(placement.lowered().orElseGet(List::of));
    Outcome<CompiledPlan> outcome = planOutcome(compiling, source, placement);
    return new CellsBuilt(outcome, placement.lowered(), placement.design(), solved);
  }

  /// The ownership that this compile has at hand for asking saved solves' cells again. A snapshot
  /// of another dimension than the site's blocks the plan, which then reads no index.
  private SolvedPreflight.@Nullable Store ownership(
      StoreReads reads,
      SnapshotTiles snapshot,
      CapturedWorld world,
      Site compiled,
      SolvedBinding binding) {
    String dimension = snapshot.dimension();
    if (!dimension.equals(compiled.dimension())) return null;
    return cells ->
        new StoreCells(
            new ElementWrites(
                site,
                reads,
                dimension,
                CapturedPhysics.contents(world),
                BuilderQueries.extensionElements(binding),
                cells::contains),
            () ->
                OriginalHistory.open(
                    site, reads, dimension, snapshot.tick(), CapturedPhysics.contents(world)));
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
      return new Outcome.Refused<>(Downgrades.of(source.site(), placement.found()).findings());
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
      OptionalInt ruleMargin) {}

  /// The placement outcome, the findings of the last pass over the elements, the extension cells
  /// supplied to the cell planner, and the means to work out the design cells of the pass that made
  /// the plan.
  private record Placement(
      Outcome<Placed> outcome,
      List<Finding> found,
      Optional<List<Lowered>> lowered,
      Supplier<DesignCells> design) {}

  /// Plans the cells of the compiled site, lowering its extension elements first and reading the
  /// ownership index once the cells are known. Rules and report contributors see the placement
  /// after the index's claims are held. A snapshot of another dimension than the site's gives no
  /// content for its cells, so the plan has none and blocks, and no lowerer runs.
  private Placement place(
      Compiling compiling,
      Site compiled,
      CellPlanner.Declared declared,
      SolvedPreflight.Prepared checked,
      StoreReads reads)
      throws EngineIoException {
    StoredInputs.Loaded stored = compiling.stored();
    Loaded components = compiling.components();
    OptionalInt ruleMargin = declared.rules().margin(declared.conditions());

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
          new Outcome.Done<>(new Placed(planned, List.of(), Releases.NONE, ruleMargin)),
          planned.findings(),
          Optional.empty(),
          () -> DesignCells.NONE);
    }

    FamilyDeclarations families = declarationsOf(components.families());
    List<Lowered> lowered =
        Lowering.lower(
            components.registrations(),
            loweringInputs(
                compiled,
                stored.snapshot(),
                stored.registry(),
                checked.data(),
                families,
                declared.rules().settings()),
            checked.failures());
    var world = new CellPlanner.Stored(stored.snapshot(), stored.registry());
    CellPlanner.Placement first =
        CellPlanner.place(
            new CellPlanner.SiteInput(compiled, lowered), world, families, declared.conditions());

    return switch (owned(compiled, components, stored.snapshot(), first, reads)) {
      case Outcome.Refused<Cells> refused ->
          new Placement(
              refused.refusedAs(),
              first.preliminary().findings(),
              Optional.of(lowered),
              first.design());
      case Outcome.Done<Cells> done -> {
        Cells ownership = done.value();
        CellPlanner.Placement held =
            first.withClaims(ownership.claimed()).withBuilt(ownership.built());
        CellPlanner.Designed finalPass = held.evaluate(declared.rules(), declared.reports());
        CellPlanner.Planned planned =
            withFindings(finalPass.planned(), ownership.stillBuilt().findings(held));

        Outcome<Placed> ordered =
            ordered(stored, families, finalPass, planned, ownership, ruleMargin);
        yield new Placement(ordered, planned.findings(), Optional.of(lowered), finalPass.design());
      }
    };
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
          new Outcome.Done<>(new Placed(planned, units, ownership.releases(), ruleMargin));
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
    return new Outcome.Done<>(CompiledPlan.of(source, planning, engineBuild));
  }

  /// The releases and scoped claims held by the ownership index, the cells it says are the design's
  /// among those the floating rule asks about, and what judges which releases are still built once
  /// the placement has settled which elements it holds.
  private record Cells(
      Releases releases, Set<Position> claimed, Set<Position> built, StillBuilt stillBuilt) {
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
    compiled.elements().forEach(element -> names.add(element.name()));
    compiled.extensions().forEach(extension -> names.add(extension.name()));
    var scope = new IndexReader.PlanScope(chunks.values(), compiled.dimension(), names);

    return switch (reads.checked()) {
      case Outcome.Refused<List<StoredReceipt>> refused -> refused.refusedAs();
      case Outcome.Done<List<StoredReceipt>> read ->
          switch (reads.forPlan(read.value(), scope)) {
            case Reading.Refused<IndexView> refused ->
                new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
            case Reading.Accepted<IndexView> index -> {
              // A cell planned that is a scoped claim: the scoped role of its owner, by cell.
              var claims =
                  planned.cells().stream()
                      .filter(
                          cell -> cell.owner().filter(owner -> owner.role().scoped()).isPresent())
                      .collect(
                          Collectors.toMap(
                              cell -> Coordinates.toSync(cell.at()),
                              cell -> cell.owner().orElseThrow().role().name(),
                              (first, second) -> second,
                              LinkedHashMap::new));

              Set<String> releases = releases(index.value(), names);

              var claimed = new LinkedHashSet<Position>();
              for (var at : index.value().claimedCells(claims, releases)) {
                claimed.add(Coordinates.fromSync(at));
              }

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
              var built =
                  RecordedContent.asLeft(site, read.value(), index.value(), snapshot, held).stream()
                      .map(Coordinates::fromSync)
                      .collect(Collectors.toCollection(LinkedHashSet::new));
              var stillBuilt =
                  new StillBuilt(
                      site,
                      components.takeOuts(),
                      read.value(),
                      index.value(),
                      snapshot,
                      names,
                      releases);
              yield new Outcome.Done<>(
                  new Cells(
                      new Releases(List.copyOf(releases), through), claimed, built, stillBuilt));
            }
          };
    };
  }

  /// The absent names with live ownership or co-ownership in the captured dimension-wide read.
  private static Set<String> releases(IndexView index, Set<String> names) {
    var absent = new LinkedHashMap<Integer, String>();
    for (var entry : index.manifest().elements().entrySet()) {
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
      if (bytes == null && !SolvedFiles.reserved(path)) bytes = SiteDirectory.read(site, path);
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
