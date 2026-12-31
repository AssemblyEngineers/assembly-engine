package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.assemblyengine.authoring.OfferedSolver;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignKey;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.ElementArea;
import org.assemblyengine.authoring.api.ElementAreaPath;
import org.assemblyengine.authoring.api.Lowering;
import org.assemblyengine.authoring.api.OwnBlocks;
import org.assemblyengine.authoring.api.OwnBlocksComplete;
import org.assemblyengine.authoring.api.OwnBlocksReason;
import org.assemblyengine.authoring.api.OwnBlocksUnavailable;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.ProposedView;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.authoring.api.ValueAnswer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.BlockDefaultObservations;
import org.assemblyengine.engine.solve.BuilderQueries;
import org.assemblyengine.engine.solve.CapturedSolverInputs;
import org.assemblyengine.engine.solve.CapturedSolverInputs.Cell;
import org.assemblyengine.engine.solve.CapturedSolverInputs.PhysicalCheck;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.CurrentInputs;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.FirstBlockQueries;
import org.assemblyengine.engine.solve.KitReferences;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.MemberDefaultObservations;
import org.assemblyengine.engine.solve.NamedByQueries;
import org.assemblyengine.engine.solve.OriginalBlocks;
import org.assemblyengine.engine.solve.PeerAreaIntersections;
import org.assemblyengine.engine.solve.PeerOrigin;
import org.assemblyengine.engine.solve.PeerQueries;
import org.assemblyengine.engine.solve.SolveInputs;
import org.assemblyengine.engine.solve.StrandedQueries;
import org.assemblyengine.engine.solve.SurfaceReads;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;

/// One retained binding and the inputs observed during its solve.
final class WorkerProblem implements Problem {
  private final Element element;
  private final Map<String, Element> named;
  private final SiteSettings settings;
  private final MemberDefaultObservations memberDefaults;
  private final KitReferences kitReferences = new KitReferences();
  private final SurfaceReads surfaceReads;
  private final WorkerSnapshot world;
  private final BlockDefaultObservations blockDefaults;
  private final WorkerLowering lowering;
  private final Box bounds;
  private final List<Box> protections;
  private final PhysicalCheck physicalCheck;
  private final StrandedQueries strandedQueries = new StrandedQueries();
  private final CapturedWorld retained;
  private @Nullable Path site;
  private @Nullable WorldLayout layout;
  private @Nullable WorkerValues values;
  private Set<String> pendingValues = Set.of();
  private final AtomicReference<String> forbiddenFile;
  private @Nullable Writes writes;
  private @Nullable FirstBlockQueries firstQueries;
  private @Nullable OriginalBlocks originals;
  private @Nullable WholeOwnership whole;
  private CapturedWorld.@Nullable BuiltCells builtCells;
  private EditorResult.SolvedBinding binding;
  private final String target;
  private final Map<PeerAreaIntersections.Query, List<SolveInputs.Area>> areaIntersections =
      new LinkedHashMap<>();
  private List<String> solverKinds = List.of();
  private final NamedByQueries namedBy;
  private @Nullable PeerQueries peers;
  private @Nullable WorkerProposed proposed;
  private @Nullable String solverComponent;
  private Map<String, EditorResult.Source> open = Map.of();

  /// Repeated questions reuse the same view. Distinct questions retain distinct origins.
  private record PeerView(String name, PeerOrigin origin) {}

  private final Map<PeerView, Element> peerViews = new LinkedHashMap<>();
  private final Map<String, JsonValue> returnedPeers = new LinkedHashMap<>();
  private @Nullable WorkerLinks links;
  private List<ElementArea> areas = List.of();
  private List<ElementAreaPath> areaPaths = List.of();
  private @Nullable List<SolveInputs.Area> areaProjection;
  private JsonValue areaObservation = JsonNull.NULL;
  private @Nullable SolverStore store;
  private boolean storeRead;
  private EditorResult.ProtectionsRead protectionsRead = EditorResult.ProtectionsRead.NOT_ASKED;
  private boolean newElementProtectionsRead;
  private final Printing printing;
  private final AtomicBoolean digestRead;
  private final List<Set<Edit>> digested = new ArrayList<>();
  private List<LockedComponent> parts = List.of();

  /// What working out the digest of the target with other member values reads.
  private record Printing(
      ToolBinding capture,
      EditorResult.Element target,
      EditorResult.Kind kind,
      Map<String, EditorResult.Source> sources,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {}

  /// Holds only the values prepared for this solve.
  private WorkerProblem(
      Element element,
      Map<String, Element> named,
      SiteSettings settings,
      MemberDefaultObservations memberDefaults,
      CapturedWorld world,
      WorkerLowering lowering,
      Box bounds,
      List<Box> protections,
      PhysicalCheck physicalCheck,
      EditorResult.SolvedBinding binding,
      Printing printing,
      AtomicBoolean digestRead,
      AtomicReference<String> forbiddenFile,
      SurfaceReads surfaceReads) {
    this.surfaceReads = surfaceReads;
    this.printing = printing;
    this.digestRead = digestRead;
    this.forbiddenFile = forbiddenFile;
    this.element = element;
    this.named = Map.copyOf(named);
    this.settings = settings;
    this.memberDefaults = memberDefaults;
    this.world = new WorkerSnapshot(world);
    this.retained = world;
    this.blockDefaults = new BlockDefaultObservations(world);
    this.lowering = lowering;
    this.bounds = bounds;
    this.protections = List.copyOf(protections);
    this.physicalCheck = physicalCheck;

    this.binding = binding;
    this.target = element.name().text();
    this.namedBy = new NamedByQueries(binding, this.target);
  }

  /// Adapts all available directly named extension elements before a callback starts.
  static Optional<WorkerProblem> create(
      ToolBinding binding,
      EditorResult.Element target,
      CapturedWorld world,
      PhysicalCheck physicalCheck) {
    if (!binding.capturedSourcesValid()
        || binding.metadata().isEmpty()
        || binding.facts().load().isEmpty()
        || binding.facts().authoring().isEmpty()) return Optional.empty();
    var metadata = binding.metadata().orElseThrow();
    var load = binding.facts().load().orElseThrow();
    var authoring = binding.facts().authoring().orElseThrow();
    if (authoring.constraints().isEmpty()) return Optional.empty();
    var kind =
        metadata.kinds().stream()
            .filter(candidate ->
                candidate.component().equals(target.component())
                    && candidate.name().equals(target.kind()))
            .findFirst();
    var constraints = authoring.constraints().orElseThrow();
    var bounds = box(constraints.bounds());
    // The kits of the target and of the elements it names record what they turn with the blocks
    // the solver lowers.
    var lowering = new WorkerLowering(world, target.component(), target.kind(), bounds);
    // All of them read their kits under one parse of the registry, the world's where it has one.
    var kits = world.kits().orElseGet(() -> Engine.capturedKits(authoring));
    var surfaceReads = new SurfaceReads();
    var targetValues = WorkerBinding.values(binding, target, kits, lowering::turned, surfaceReads);
    if (kind.isEmpty() || targetValues.isEmpty()) return Optional.empty();

    var memberDefaults = new MemberDefaultObservations();
    var settings =
        WorkerBinding.settings(metadata, load, binding.facts().settings(), memberDefaults);
    var names = directNames(kind.orElseThrow(), target);
    if (names.isEmpty()) return Optional.empty();
    var named = new TreeMap<String, Element>(CodePointOrder.INSTANCE);
    var forbiddenFile = new AtomicReference<String>();
    for (String name : names.orElseThrow()) {
      var found =
          binding.facts().elements().stream()
              .filter(candidate ->
                  WorkerBinding.local(candidate.name()).equals(name)
                      && !candidate.component().equals("kernel"))
              .findFirst();
      if (found.isPresent()) {
        var value =
            WorkerBinding.values(
                binding, found.orElseThrow(), kits, lowering::turned, surfaceReads);
        if (value.isEmpty()) return Optional.empty();
        var captured = value.orElseThrow();
        named.put(
            name,
            valuesOnly(kind.orElseThrow(), target, name)
                ? captured.valuesOnly(settings, () -> forbiddenFile.set(name))
                : captured.element(settings));
      }
    }
    var printing =
        new Printing(
            binding,
            target,
            kind.orElseThrow(),
            binding.sources(),
            binding.facts().inputs().orElse(List.of()),
            metadata.libraries(),
            metadata.libraryIds());
    var digestRead = new AtomicBoolean();
    return Optional.of(
        new WorkerProblem(
            targetValues.orElseThrow().element(settings, () -> digestRead.set(true)),
            named,
            settings,
            memberDefaults,
            world,
            lowering,
            bounds,
            constraints.against(WorkerBinding.local(target.name())).values().stream()
                .map(WorkerProblem::box)
                .toList(),
            physicalCheck,
            WorkerBinding.localBinding(binding, target),
            printing,
            digestRead,
            forbiddenFile,
            surfaceReads));
  }

  /// A separate ordinary reference to the same element still grants its existing file access.
  private static boolean valuesOnly(
      EditorResult.Kind kind, EditorResult.Element target, String name) {
    if (kind.values().valuesOnly().isEmpty()) return false;
    for (var member : kind.members().entrySet()) {
      if (!member.getValue().equals("ELEMENT") && !member.getValue().equals("ELEMENTS")) continue;
      if (kind.values().valuesOnly().contains(new Name(member.getKey()))) continue;
      var value = kind.named(target, member.getKey());
      if (value.isPresent() && WorkerBinding.digestNames(value.orElseThrow()).contains(name)) {
        return false;
      }
    }
    return true;
  }

  /// Keeps the components of the capture, whose closures say what a solver's new element can be.
  WorkerProblem within(CapturedSolverInputs inputs) {
    parts = inputs.parts();
    binding =
        new EditorResult.SolvedBinding(
            binding.metadata(),
            binding.uses(),
            binding.constraints(),
            binding.elements(),
            binding.settings(),
            binding.ownDigests(),
            DesignLinks.requirements(parts),
            binding.names(),
            binding.namedDigests(),
            inputs.calculations());
    return this;
  }

  /// The components whose kinds a solver of the given component may add: its own and those it
  /// requires, directly or through another.
  Set<String> reach(String component) {
    return reach(parts, component);
  }

  /// The component and those of the captured ones that it requires, directly or through another.
  static Set<String> reach(List<LockedComponent> parts, String component) {
    var reach = new TreeSet<String>(CodePointOrder.INSTANCE);
    reach.add(component);
    parts.stream()
        .filter(part -> part.id().equals(component))
        .forEach(part -> reach.addAll(part.closure()));
    return reach;
  }

  /// Whether the solver saved a digest that member edits would leave out of date: it read the
  /// target's digest and did not ask for the digest with these edits.
  synchronized boolean digestOutdated(List<Edit> edits) {
    return digestRead.get() && !digested.contains(Set.copyOf(edits));
  }

  @Override
  public synchronized ByteBuffer digestWith(List<Edit> edits) {
    var members = new DesignEdit.Members(edits).edits();
    var values = new LinkedHashMap<String, String>();
    members.forEach(edit -> values.put(edit.member().text(), edit.text()));
    String path = printing.target().start().path();
    var source = Objects.requireNonNull(printing.sources().get(path), path);
    var digest =
        Engine.editedDigest(
                path,
                source.bytes(),
                printing.target().start(),
                printing.kind(),
                values,
                printing.inputs(),
                printing.libraries(),
                printing.libraryIds())
            .orElseThrow(() ->
                new IllegalArgumentException(
                    "an edit does not fit the declaration of " + printing.target().name()));
    digested.add(Set.copyOf(members));
    return ByteBuffer.wrap(digest).asReadOnlyBuffer();
  }

  /// Lists the names in direct element members, written or by default, without traversing unrelated
  /// elements.
  static Optional<List<String>> directNames(EditorResult.Kind kind, EditorResult.Element target) {
    var names = new ArrayList<String>();
    for (var member : kind.members().entrySet()) {
      if (!member.getValue().equals("ELEMENT") && !member.getValue().equals("ELEMENTS")) continue;
      var value = kind.named(target, member.getKey());
      if (value.isEmpty()) continue;
      List<JsonValue> items =
          value.orElseThrow() instanceof JsonArray array
              ? array.elements()
              : List.of(value.orElseThrow());
      for (JsonValue item : items) {
        if (!(item instanceof JsonString text)) return Optional.empty();
        names.add(text.value());
      }
    }
    return Optional.of(names);
  }

  /// The API's box of an engine box.
  static Box box(EditorResult.Box box) {
    return new Box(
        new Position(box.minX(), box.minY(), box.minZ()),
        new Position(box.maxX(), box.maxY(), box.maxZ()));
  }

  /// Pins the selected solver's scope before entering its callback.
  WorkerProblem forSolver(OfferedSolver solver) {
    if (!solverKinds.isEmpty()) throw new IllegalStateException("solver already selected");
    solverKinds =
        solver.declaration().kinds().stream()
            .map(Name::text)
            .sorted(CodePointOrder.INSTANCE)
            .toList();
    solverComponent = solver.component();
    peers = new PeerQueries(binding, solver.component(), target);
    links =
        new WorkerLinks(
            binding,
            solver.component(),
            WorkerBinding.localElement(printing.target()),
            element,
            printing.sources(),
            parts);
    return this;
  }

  private WorkerLinks links() {
    return Objects.requireNonNull(links, "solver not selected");
  }

  @Override
  public synchronized ProposedView proposed(DesignEdit.Members edit) {
    Objects.requireNonNull(edit);
    if (proposed == null) {
      proposed =
          new WorkerProposed(
              Objects.requireNonNull(site, "solver world not captured"),
              printing.capture(),
              open,
              printing.target(),
              Objects.requireNonNull(solverComponent, "solver not selected"),
              settings,
              edit);
    } else if (!proposed.same(edit)) {
      throw new IllegalArgumentException(target + " already has a different proposed view");
    }
    return proposed;
  }

  /// Pin the editor texts before the callback, including kits that no member names yet.
  synchronized void openDocuments(Map<String, EditorResult.Source> texts) {
    open = Map.copyOf(texts);
  }

  /// Even an unused view requires the exact member edit and a guard.
  synchronized Optional<JsonObject> proposedEvidence() {
    var view = proposed;
    return view == null ? Optional.empty() : Optional.of(view.evidence());
  }

  @Override
  public synchronized List<DesignRow> incoming(DesignLink link) {
    return links().incoming(link);
  }

  @Override
  public synchronized List<DesignRow> outgoing(DesignLink link) {
    return links().outgoing(link);
  }

  @Override
  public synchronized void requireOutgoing(DesignLink link) {
    links().requireOutgoing(link);
  }

  @Override
  public synchronized void predictLinks(DesignLink link, List<Name> additions) {
    links().predict(link, additions);
  }

  @Override
  public synchronized void requireUnlinked(DesignLink link, List<Name> additions) {
    links().requireUnlinked(link, additions);
  }

  @Override
  public synchronized void requireUnlinked(DesignLink link, DesignKey key, Name addition) {
    links().requireUnlinked(link, key, addition);
  }

  @Override
  public synchronized void requireUnused(Name name) {
    links().requireName(name, DesignLinks.CreationCondition.UNUSED);
  }

  @Override
  public synchronized void requireUnusedOrExact(Name name) {
    links().requireName(name, DesignLinks.CreationCondition.UNUSED_OR_EXACT);
  }

  @Override
  public synchronized void reportPrevious(DesignLink link, Name oldName) {
    links().reportPrevious(link, oldName, null);
  }

  @Override
  public synchronized void reportPrevious(DesignLink link, Name oldName, DesignKey key) {
    links().reportPrevious(link, oldName, Objects.requireNonNull(key));
  }

  synchronized List<String> reports() {
    return links().reports();
  }

  @Override
  public synchronized Name firstUnused(List<Name> candidates) {
    return links().firstUnused(candidates);
  }

  /// Freeze the solver's claims before the ordinary context and design edits are checked.
  synchronized void prepareLinks(List<DesignEdit> edits) {
    if (proposed != null) proposed.requireEdit(edits);
    if (links != null) links.prepare(edits);
  }

  /// The claims to compare with the proposed design before staging any files.
  synchronized Optional<DesignLinks.Proposal> linkProposal() {
    return links == null ? Optional.empty() : links.proposal();
  }

  /// The checked answers can now contribute to every solved member.
  synchronized void checkedLinks(DesignLinks.Checked checked) {
    links().checked(checked);
  }

  /// The retained conditions exist only after the exact proposal has been checked.
  synchronized Optional<JsonObject> linkEvidence() {
    return links == null ? Optional.empty() : links.evidence();
  }

  /// Keep the questions that need a pre-edit check even on an ordinary job in a guarded batch.
  synchronized JsonObject reviewAnswers() {
    var answers = new LinkedHashMap<String, JsonValue>();
    ownership().ifPresent(value -> answers.put("ownership", value));
    if (!returnedPeers.isEmpty()) answers.put("peerPresence", new JsonObject(returnedPeers));
    return new JsonObject(answers);
  }

  /// The same rows go to the saved context and the private review, including null answers.
  private Optional<JsonObject> ownership() {
    if (writes == null && firstQueries == null && originals == null && whole == null)
      return Optional.empty();
    var writers = writes == null ? new JsonObject(Map.of()) : writes.queries().review();
    var answers = firstQueries == null ? writers : firstQueries.review(writers);
    var queries = originals;
    if (queries == null && whole == null) return Optional.of(answers);
    var review = new LinkedHashMap<>(answers.members());
    if (queries != null) review.put("originalBlocks", queries.observation());
    if (whole != null) review.put(WholeOwnership.KEY, whole.saved().json());
    return Optional.of(new JsonObject(review));
  }

  /// Captures the selected component's store before its solver can run, with the files that earlier
  /// jobs staged standing in place of those on disk.
  synchronized void captureStore(Path site, String component, Map<String, byte[]> staged)
      throws IOException {
    if (store != null) throw new IllegalStateException("solver store already captured");
    var captured =
        SolverStore.capture(
            WorkerBinding.dataRoot(site, printing.target().name()), component, staged);
    captured.checkOwners(binding.elements());
    store = captured;
    // The receipts and the index of the same site answer which element built a block.
    this.site = site;
    if (printing.sources().containsKey("world.ae")) layout = WorldLayout.open(site);
    values =
        new WorkerValues(
            printing.capture(), printing.kind(), printing.target(), binding, component, layout);
    values.pending(pendingValues);
  }

  /// A feature request outside a world must fail even when the callback catches the refusal.
  private WorkerValues values() {
    var current = values;
    if (current == null) {
      throw new IllegalArgumentException("The published_values feature requires a world");
    }
    return current;
  }

  @Override
  public synchronized ValueSource reference(Name member, int index) {
    return values().reference(member, index);
  }

  @Override
  public synchronized List<ValueSource> valueSources(Name kind) {
    return values().members(kind);
  }

  @Override
  public synchronized List<ValueSource> valueSourcesNear(Name kind, List<Box> boxes) {
    return values().near(kind, boxes);
  }

  @Override
  public synchronized ValueAnswer value(ValueSource source, ValueKey key, ValueMode mode) {
    return values().value(source, key, mode);
  }

  @Override
  public synchronized void publish(Name member, ValueKey key, ValueAnswer value) {
    values().publish(member, key, value);
  }

  /// A caught refusal or missing publication cannot leave a partial offer.
  synchronized void checkValues(Solution solution) {
    var denied = forbiddenFile.get();
    if (denied != null) values().refuseFile(denied);
    if (values != null) values.check(solution);
  }

  /// The result's actual solved members determine which publication slots are mandatory.
  synchronized byte[] envelope(Name member, byte[] context, byte[] payload) {
    return values == null
        ? Engine.solvedEnvelope(context, payload)
        : values.envelope(member, context, payload);
  }

  /// An unresolved prerequisite cannot be retried until the producer makes progress.
  synchronized Map<String, String> waitingFor() {
    return values == null ? Map.of() : values.waitingFor();
  }

  /// Capture offers held by the serving session before entering the solver.
  synchronized void pendingValues(Set<String> names) {
    pendingValues = Set.copyOf(names);
  }

  /// Validates the prospective store and returns a precondition only for jobs that used the store.
  synchronized Optional<SolverStore> storeFor(List<StoreFile> replacements) {
    if (!storeRead && replacements.isEmpty()) return Optional.empty();
    var captured = Objects.requireNonNull(store, "solver store not captured");
    captured.check(element.name(), replacements);
    return Optional.of(captured);
  }

  /// The same answers go to the solved context and the acceptance proof.
  Optional<JsonArray> currentInputs() {
    return CurrentInputs.answers(binding, target);
  }

  /// Finishes the context from this solve's binding and the reads it made.
  ///
  /// @throws IllegalArgumentException when the solve read more cells than a solved file can record
  synchronized byte[] context(Name member) {
    var reads = world.observations();
    var observed = new LinkedHashMap<String, JsonValue>();
    newElementProtectionEvidence()
        .ifPresent(rows -> observed.put("protectionsForNewElement", rows));
    observed.put("settingDefaults", settings.observedDefaults());
    settings.observedInheritance().ifPresent(value -> observed.put("inheritance", value));
    memberDefaults.observation().ifPresent(value -> observed.put("memberDefaults", value));
    kitReferences.observation().ifPresent(value -> observed.put("kitReferences", value));
    surfaceReads.observation().ifPresent(value -> observed.put("surfaceReads", value));
    namedBy.observation().ifPresent(value -> observed.put("namedBy", value));
    if (links != null) links.observation().ifPresent(value -> observed.put("links", value));
    if (proposed != null)
      proposed.observation().ifPresent(value -> observed.put("proposed", value));
    var queries = peers;
    if (queries != null) {
      queries.observation().ifPresent(value -> observed.put("peers", value));
      observed.putAll(queries.selections());
    }
    if (areaObservation != JsonNull.NULL || !reads.isEmpty()) {
      observed.put("areas", areaObservation);
      observed.put("world", reads.encode());
    }
    blockDefaults.observation().ifPresent(value -> observed.put("blockDefaults", value));
    lowering.observation().ifPresent(value -> observed.put("loweredBlocks", value));
    if (!areaIntersections.isEmpty()) {
      observed.put(
          "areaIntersections", PeerAreaIntersections.encode(solverKinds, areaIntersections));
    }
    strandedQueries.observation().ifPresent(value -> observed.put("strandedQueries", value));
    ownership().ifPresent(answers -> observed.putAll(answers.members()));
    return Engine.solvedContext(
        binding, target, member.text(), new JsonObject(observed), protectionsRead, viewNames());
  }

  /// Defaults and inheritance use the union of the views, never their authority.
  private Set<String> viewNames() {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    if (peers != null) names.addAll(peers.viewNames());
    if (proposed != null) names.addAll(proposed.viewNames());
    return names;
  }

  @Override
  public Element element() {
    return element;
  }

  @Override
  public synchronized Optional<String> kitReference(Member member) {
    var kind = printing.kind();
    if (member.dataFileKind() != Member.DataFileKind.KIT
        || !WorkerBinding.members(kind).contains(member)) {
      throw new IllegalArgumentException(member.name().text() + " is not a declared kit member");
    }
    return kitReferences.ask(kind, printing.target(), member.name().text());
  }

  @Override
  public Element named(Name name) {
    Element value = named.get(name.text());
    if (value == null) throw new IllegalArgumentException("Unknown element: " + name.text());
    return value;
  }

  @Override
  public Setting setting(Name group, Name setting) {
    return settings.setting(group, setting);
  }

  @Override
  public SnapshotWorld world() {
    return world;
  }

  @Override
  public Optional<BlockState> defaultBlockState(String block) {
    return blockDefaults
        .observe(block)
        .map(state -> new BlockState(state.block(), state.properties()));
  }

  @Override
  public Lowering lower(List<Form> forms) {
    return lowering.lower(forms);
  }

  @Override
  public synchronized List<ElementArea> otherAreas() {
    var projection = captureAreas();
    if (areas.isEmpty() && !projection.isEmpty()) {
      areas =
          areaPaths.isEmpty()
              ? projection.stream().map(WorkerProblem::elementArea).toList()
              : areaPaths.stream().map(ElementAreaPath::area).toList();
    }
    return areas;
  }

  @Override
  public synchronized List<ElementAreaPath> otherAreaPaths() {
    var projection = captureAreas();
    if (areaPaths.isEmpty() && !projection.isEmpty()) {
      var paths = new ArrayList<ElementAreaPath>(projection.size());
      for (int i = 0; i < projection.size(); i++) {
        var projected = projection.get(i);
        var area = areas.isEmpty() ? elementArea(projected) : areas.get(i);
        paths.add(new ElementAreaPath(area, projected.member()));
      }
      areaPaths = Collections.unmodifiableList(paths);
    }
    return areaPaths;
  }

  @Override
  public synchronized List<ElementAreaPath> intersectingAreaPaths(List<Box> subjectAreas) {
    var query =
        new PeerAreaIntersections.Query(
            List.copyOf(subjectAreas).stream().map(WorkerProblem::boundBox).toList());
    return areaIntersections.computeIfAbsent(query, key -> key.select(peerAreas())).stream()
        .map(area -> new ElementAreaPath(elementArea(area), area.member()))
        .toList();
  }

  /// The engine's box of an API box.
  static EditorResult.Box boundBox(Box box) {
    var min = box.min();
    var max = box.max();
    return new EditorResult.Box(min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
  }

  /// Either view is an observation of the same captured peer projection.
  private List<SolveInputs.Area> captureAreas() {
    var projection = peerAreas();
    if (areaObservation == JsonNull.NULL) {
      areaObservation = SolveInputs.areaObservation(solverKinds, projection);
    }
    return projection;
  }

  /// Queries share the candidates, but only the unrestricted reads retain the full projection.
  private List<SolveInputs.Area> peerAreas() {
    var projection = areaProjection;
    if (projection == null) {
      projection = SolveInputs.areas(binding, target, solverKinds);
      areaProjection = projection;
    }
    return projection;
  }

  /// Supplies the compatible top-level member name regardless of how deeply the box is declared.
  private static ElementArea elementArea(SolveInputs.Area area) {
    String path = area.member();
    int index = path.indexOf('[');
    String member = index < 0 ? path : path.substring(0, index);
    return new ElementArea(
        new Name(area.element()), new Name(area.kind()), new Name(member), box(area.box()));
  }

  @Override
  public Box bounds() {
    return bounds;
  }

  @Override
  public synchronized List<Box> protections() {
    // Whatever the solver does with the answer, its payload may now depend on it.
    protectionsRead = EditorResult.ProtectionsRead.ASKED;
    return protections;
  }

  @Override
  public synchronized List<Box> protectionsForNewElement() {
    newElementProtectionsRead = true;
    return binding.constraints().protectionsByName().values().stream()
        .map(WorkerProblem::box)
        .toList();
  }

  synchronized Optional<JsonArray> newElementProtectionEvidence() {
    return newElementProtectionsRead
        ? Optional.of(Engine.newElementProtectionRows(binding.constraints()))
        : Optional.empty();
  }

  @Override
  public List<Position> stranded(List<Position> removed) {
    return stranded(removed, Map.of());
  }

  @Override
  public List<Position> stranded(List<Position> removed, Map<Position, BlockState> replacements) {
    var clears = List.copyOf(removed).stream().map(WorkerProblem::cell).toList();
    var states = new LinkedHashMap<Cell, CapturedWorld.State>();
    replacements.forEach((at, state) ->
        states.put(cell(at), new CapturedWorld.State(state.block(), state.properties())));
    var result = strandedQueries.observe(physicalCheck, clears, states);
    return result.stream().map(at -> new Position(at.x(), at.y(), at.z())).toList();
  }

  private static Cell cell(Position at) {
    return new Cell(at.x(), at.y(), at.z());
  }

  @Override
  public synchronized List<Name> namedBy(Name member) {
    Objects.requireNonNull(member, "member");
    return namedBy.ask(member.text()).stream().map(Name::new).toList();
  }

  @Override
  public synchronized List<Element> peers(Name kind) {
    Objects.requireNonNull(kind, "kind");
    var queries = Objects.requireNonNull(peers, "solver not selected");
    var origin = new PeerOrigin("peers", kind.text(), JsonNull.NULL);
    return queries.ask(kind.text()).stream().map(found -> peer(found, origin)).toList();
  }

  @Override
  public synchronized List<Element> peersNear(Name kind, List<Box> boxes) {
    Objects.requireNonNull(kind, "kind");
    var query =
        new PeerAreaIntersections.Query(
            List.copyOf(boxes).stream().map(WorkerProblem::boundBox).toList());
    var origin = new PeerOrigin("peersNear", kind.text(), query.encodedSubjects());
    return Objects.requireNonNull(peers, "solver not selected").near(kind.text(), query).stream()
        .map(found -> peer(found, origin))
        .toList();
  }

  @Override
  public synchronized List<Element> peersNear(Element subject, Name kind) {
    Objects.requireNonNull(subject, "subject");
    Objects.requireNonNull(kind, "kind");
    var name = peerSubject(subject).name();
    var origin = new PeerOrigin("peerNeighborhoods", kind.text(), new JsonString(name));
    return Objects.requireNonNull(peers, "solver not selected").around(name, kind.text()).stream()
        .map(found -> peer(found, origin))
        .toList();
  }

  /// Keep the original supplying query when several views share a name.
  private PeerView peerSubject(Element subject) {
    // Compare from the engine's own view, whose equality is object identity. A supplied
    // element cannot grant itself access by claiming a name or overriding equals.
    return peerViews.entrySet().stream()
        .filter(entry -> entry.getValue().equals(subject))
        .map(Map.Entry::getKey)
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("not a peer view from this solve"));
  }

  @Override
  public synchronized List<Element> peersAtEnds(Name member) {
    Objects.requireNonNull(member, "member");
    return endViews(Objects.requireNonNull(peers, "solver not selected").atEnds(member.text()));
  }

  @Override
  public synchronized List<Element> peersAtEnds(Element subject, Name member) {
    Objects.requireNonNull(subject, "subject");
    Objects.requireNonNull(member, "member");
    var view = peerSubject(subject);
    return endViews(
        Objects.requireNonNull(peers, "solver not selected")
            .atEnds(view.name(), member.text(), view.origin()));
  }

  private List<Element> endViews(PeerQueries.EndAnswer answer) {
    return answer.peers().stream().map(found -> peer(found, answer.origin())).toList();
  }

  @Override
  public synchronized List<Name> peerNames(Name kind) {
    Objects.requireNonNull(kind, "kind");
    return Objects.requireNonNull(peers, "solver not selected").names(kind.text()).stream()
        .map(Name::new)
        .toList();
  }

  @Override
  public synchronized Optional<Element> peer(Name kind, Name name) {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(name, "name");
    var origin = new PeerOrigin("peerByName", kind.text(), new JsonString(name.text()));
    return Objects.requireNonNull(peers, "solver not selected")
        .lookup(kind.text(), name.text())
        .map(found -> peer(found, origin));
  }

  /// The number of peer comparisons made before completing this solve.
  synchronized long peerComparisons() {
    return Objects.requireNonNull(peers, "solver not selected").comparisons()
        + (proposed == null ? 0 : proposed.comparisons());
  }

  /// An element as a peer, which reads the solve's settings so that what is read on it is recorded.
  private Element peer(EditorResult.Element found, PeerOrigin origin) {
    return peerViews.computeIfAbsent(
        new PeerView(found.name(), origin), _ -> peerView(found, origin));
  }

  /// Adapt the captured member values once, including the target when a neighbor returns it.
  private Element peerView(EditorResult.Element found, PeerOrigin origin) {
    var kind =
        binding.metadata().kinds().stream()
            .filter(candidate ->
                candidate.component().equals(found.component())
                    && candidate.name().equals(found.kind()))
            .findFirst()
            .orElseThrow();
    var view =
        WorkerBinding.peer(kind, found, binding.ownDigests().apply(found.name())).peer(settings);
    // Record only peers actually supplied by a query, at the point where the view is built.
    returnedPeers.put(found.name(), WorkerBinding.peerPresence(kind, found));
    return links().peer(found, view, origin);
  }

  /// The queries of this solve and who wrote the cells, which reads the site's receipts and index
  /// at the first question of either query.
  private record Writes(
      BuilderQueries queries,
      Function<Collection<Position>, Optional<Map<Position, String>>> writers) {}

  @Override
  public synchronized Map<Position, Builder> builders(List<Position> positions) {
    var asked = askedCells(positions);
    if (asked.isEmpty()) return Map.of();

    var opened = openWrites();
    var found = new LinkedHashMap<Position, Builder>();
    opened
        .queries()
        .observe(asked, opened.writers())
        .forEach((at, answer) ->
            found.put(at, new Builder(new Name(answer.element()), answer.followsTarget())));
    return Collections.unmodifiableMap(found);
  }

  @Override
  public synchronized OwnBlocks ownBlocks() {
    var cached = whole;
    final WholeOwnership answer;
    if (cached == null) {
      var worldLayout = layout;
      String identity = worldLayout == null ? target : worldLayout.scope().qualify(target);
      answer = openCells().whole(target, identity);
      whole = answer;
    } else {
      answer = cached;
    }
    if (answer.saved() instanceof WholeOwnership.Unavailable unavailable) {
      return new OwnBlocksUnavailable(
          OwnBlocksReason.valueOf(unavailable.reason().name()), unavailable.cell());
    }
    return new OwnBlocksComplete(answer.positions());
  }

  @Override
  public synchronized Set<Position> ownBlocks(List<Position> positions) {
    var asked = askedCells(positions);
    if (asked.isEmpty()) return Set.of();

    var opened = openWrites();
    return Collections.unmodifiableSortedSet(opened.queries().observeOwn(asked, opened.writers()));
  }

  @Override
  public synchronized Map<Position, BlockState> firstBlocks(List<Position> positions) {
    var asked = askedCells(positions);
    if (asked.isEmpty()) return Map.of();

    var cells = openCells();
    var queries = firstQueries;
    if (queries == null) {
      queries = new FirstBlockQueries();
      firstQueries = queries;
    }
    return Collections.unmodifiableSortedMap(
        queries.observe(
            asked,
            unasked -> {
              observeStates(unasked);
              return cells.firstBlocks(unasked);
            }));
  }

  @Override
  public synchronized Map<Position, BlockState> originalBlocks(List<Position> positions) {
    var asked = askedCells(positions);
    if (asked.isEmpty()) return Map.of();
    var queries = originals;
    if (queries == null) {
      String dimension = Engine.capturedDimension(printing.sources());
      var worldLayout = layout;
      queries =
          new OriginalBlocks(
              worldLayout == null
                  ? retained.originalHistory(
                      Objects.requireNonNull(site, "solver world not captured"), dimension)
                  : retained.originalHistory(worldLayout, dimension));
      originals = queries;
    }
    return queries.observe(asked);
  }

  /// A position that no snapshot can hold cannot be recorded as a read, so none is asked.
  private static List<Position> askedCells(List<Position> positions) {
    var asked = List.copyOf(positions);
    asked.forEach(WorkerProblem::requireCell);
    return asked;
  }

  private static void requireCell(Position at) {
    if (at.x() != (int) at.x() || at.y() != (int) at.y() || at.z() != (int) at.z()) {
      throw new IllegalArgumentException("No cell is at " + at.x() + "," + at.y() + "," + at.z());
    }
  }

  /// Keeps one set of queries for the solve, so that a position keeps its answer across calls.
  private Writes openWrites() {
    var opened = writes;
    if (opened == null) {
      var cells = openCells();
      opened =
          new Writes(
              new BuilderQueries(binding, target),
              unasked -> {
                observeStates(unasked);
                return cells.writers(unasked);
              });
      writes = opened;
    }
    return opened;
  }

  /// One reading of the store serves every query of the solve.
  private CapturedWorld.BuiltCells openCells() {
    var opened = builtCells;
    if (opened == null) {
      // Without a snapshot no cell is anybody's, and the recorded reads already say so.
      var worldLayout = layout;
      var names = BuilderQueries.extensionElements(binding);
      var selected =
          worldLayout == null
              ? retained.builtCells(
                  Objects.requireNonNull(site, "solver world not captured"), names)
              : retained.builtCells(worldLayout, names);
      opened = selected.orElseGet(CapturedWorld.BuiltCells::none);
      builtCells = opened;
    }
    return opened;
  }

  /// Only a position not asked before is new to the context and to the store.
  private void observeStates(Collection<Position> unasked) {
    unasked.forEach(at -> world.observeState((int) at.x(), (int) at.y(), (int) at.z()));
  }

  @Override
  public synchronized List<StoreName> storeNames() {
    storeRead = true;
    return Objects.requireNonNull(store, "solver store not captured").names();
  }

  @Override
  public synchronized Optional<ByteBuffer> storeFile(StoreName name) {
    storeRead = true;
    return Objects.requireNonNull(store, "solver store not captured").file(name);
  }
}
