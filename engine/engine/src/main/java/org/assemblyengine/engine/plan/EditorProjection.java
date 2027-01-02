package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.LockedJars;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Projects a compile's retained facts into the exported editor result.
final class EditorProjection {
  private EditorProjection() {}

  /// Projects a compile made with both stored files, judging its status from the compile alone.
  static EditorResult of(Planner.Compilation compilation) {
    return of(compilation, null);
  }

  /// Shared planning retains the selected assembly's paths and local names.
  static EditorResult of(Planner.Compilation compilation, @Nullable WorldView layout) {
    var selection =
        new StoredInputs.Selection(
            compilation
                .stored()
                .map(stored ->
                    new StoredInputs.Selected<SnapshotLoad>(
                        new DigestPrefix(stored.snapshotDigest()),
                        new Outcome.Done<>(stored.snapshotLoad()))),
            compilation
                .stored()
                .map(stored ->
                    new StoredInputs.Selected<StoredInputs.RegistryInput>(
                        new DigestPrefix(digest(stored.registryFile().fileName())),
                        new Outcome.Done<>(
                            new StoredInputs.RegistryInput(
                                stored.registryFile(), stored.registry())))));
    return of(compilation, EditorStatus.planned(selection, compilation), selection, layout);
  }

  /// Projects a source-only compile: its findings, sources, bound elements and metadata, with no
  /// cells, since no element was lowered.
  static EditorResult of(
      Planner.SourceOnly compile, StoredInputs.Selection selection, @Nullable WorldView layout) {
    List<EditorResult.Diagnostic> findings = diagnostics(compile.findings(), selection, List.of());
    Planner.Captured captured = compile.captured();
    Optional<EditorResult.Bound> bound =
        captured
            .elements()
            .map(elements ->
                new EditorResult.Bound(
                    captured.inputs().orElseThrow(),
                    elements.stream()
                        .map(element ->
                            element(
                                element,
                                Map.of(),
                                captured.solved().getOrDefault(local(layout, element), Map.of()),
                                layout))
                        .toList(),
                    Optional.empty(),
                    captured.settings(),
                    captured.registeredLoad(),
                    compile
                        .site()
                        .flatMap(site ->
                            captured
                                .data()
                                .map(data -> authoring(site, data, selection, layout)))));
    Map<String, EditorResult.Source> sources =
        captured.designs().map(EditorProjection::sources).orElse(Map.of());
    return new EditorResult(
        findings,
        sources,
        captured.registryInputs(),
        captured.inputs(),
        captured.metadata(),
        bound,
        EditorStatus.sourceOnly(selection, compile),
        kits(findings, sources, captured.data().orElse(Map.of()), layout));
  }

  /// Projects designs read with no compile: their sources and the lock and jars, and nothing a
  /// check finds, since no check ran. Its status lists no check and no stored file for the same
  /// reason.
  static EditorResult parsed(
      SiteDirectory.Capture designs,
      List<EditorResult.Input> registryInputs,
      List<EditorResult.Input> inputs) {
    var status =
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
    return new EditorResult(
        List.of(),
        sources(designs),
        registryInputs,
        Optional.of(inputs),
        Optional.empty(),
        Optional.empty(),
        status);
  }

  /// Copies the effective design bytes a compile captured.
  private static Map<String, EditorResult.Source> sources(SiteDirectory.Capture designs) {
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    designs.effective().forEach((path, bytes) -> sources.put(path, new EditorResult.Source(bytes)));
    return sources;
  }

  /// The block ids of a registry dump in code point order, which completion offers.
  static List<String> blockIds(Registry registry) {
    return registry.blocks().keySet().stream().sorted(CodePointOrder.INSTANCE).toList();
  }

  /// The properties of each block of a registry dump that has any, which hover and completion read.
  /// The lists are the registry's own, in dump order.
  static EditorResult.BlockStates blockStates(Registry registry) {
    var states = new LinkedHashMap<String, Map<String, List<String>>>();
    registry
        .blocks()
        .forEach((id, block) -> {
          if (!block.states().properties().isEmpty()) states.put(id, block.states().properties());
        });
    return new EditorResult.BlockStates(states);
  }

  /// A stored file's digest: its name without `.json`.
  private static String digest(String fileName) {
    return fileName.substring(0, fileName.length() - ".json".length());
  }

  /// The findings, source bytes and binding checkpoint of this one compile.
  static EditorResult of(
      Planner.Compilation compilation,
      EditorResult.Status status,
      StoredInputs.Selection selection,
      @Nullable WorldView layout) {
    return of(compilation, status, selection, layout, List.of());
  }

  /// The operation may have observed file names without reading the bytes of unrelated data.
  static EditorResult of(
      Planner.Compilation compilation,
      EditorResult.Status status,
      StoredInputs.Selection selection,
      @Nullable WorldView layout,
      List<String> dataPaths) {
    List<EditorResult.Diagnostic> findings =
        switch (compilation.outcome()) {
          case Outcome.Refused<CompiledPlan> refused ->
              diagnostics(refused.findings(), selection, dataPaths);
          case Outcome.Done<CompiledPlan> done ->
              done.value().findings().stream()
                  .map(f ->
                      new EditorResult.Diagnostic(
                          f, Finding.Standing.of(f, done.value().downgraded())))
                  .toList();
        };
    Map<String, EditorResult.Source> sources =
        compilation.designs().map(EditorProjection::sources).orElse(Map.of());
    Optional<EditorResult.Bound> bound =
        compilation
            .elements()
            .map(elements ->
                new EditorResult.Bound(
                    compilation.inputs().orElse(List.of()),
                    elements.stream()
                        .map(element ->
                            element(
                                element,
                                compilation.cells().orElse(Map.of()),
                                compilation.solved().getOrDefault(local(layout, element), Map.of()),
                                layout))
                        .toList(),
                    compilation.design(),
                    compilation.settings(),
                    compilation.registeredLoad(),
                    compilation
                        .site()
                        .filter(_ -> compilation.inputs().isPresent())
                        .flatMap(site ->
                            compilation
                                .data()
                                .map(data -> authoring(site, data, selection, layout)))));
    return new EditorResult(
        findings,
        sources,
        compilation.registryInputs(),
        compilation.inputs(),
        compilation.metadata(),
        bound,
        status,
        kits(findings, sources, compilation.data().orElse(Map.of()), layout));
  }

  /// Attach only the evidence relevant to this diagnostic's originating operation.
  private static List<EditorResult.Diagnostic> diagnostics(
      List<Finding> findings, StoredInputs.Selection selection, List<String> dataPaths) {
    var diagnostics = new ArrayList<EditorResult.Diagnostic>();
    for (int index = 0; index < findings.size(); index++) {
      Finding finding = findings.get(index);
      diagnostics.add(
          new EditorResult.Diagnostic(
              finding,
              Finding.Standing.of(finding, Set.of()),
              finding.code() == Code.STORED_FILE ? selection.origin(index) : Optional.empty(),
              finding.code() == Code.DATA_FILE ? dataPaths : List.of()));
    }
    return List.copyOf(diagnostics);
  }

  /// The captured bytes of each file that is no design and that a finding is placed in, which is a
  /// kit with findings. An editor needs them to turn a finding's line and column into a range.
  private static Map<String, EditorResult.Source> kits(
      List<EditorResult.Diagnostic> findings,
      Map<String, EditorResult.Source> sources,
      Map<String, byte[]> data,
      @Nullable WorldView layout) {
    data = visibleData(layout, data);
    var kits = new LinkedHashMap<String, EditorResult.Source>();
    for (EditorResult.Diagnostic diagnostic : findings) {
      if (diagnostic.finding().place() instanceof Place.Position position
          && !sources.containsKey(position.path())
          // A source copies its bytes, and one kit can have a finding on every line.
          && !kits.containsKey(position.path())
          && data.containsKey(position.path())) {
        kits.put(position.path(), new EditorResult.Source(data.get(position.path())));
      }
    }

    return kits;
  }

  /// Project local data keys to visible editor input identities.
  static Map<String, byte[]> visibleData(@Nullable WorldView layout, Map<String, byte[]> data) {
    if (layout == null) return data;
    var visible = new LinkedHashMap<String, byte[]>();
    data.forEach((path, bytes) -> visible.put(SiteDirectory.dataPath(layout, path), bytes));
    return visible;
  }

  /// Captures only named data and the digests computed from this binding's values.
  private static EditorResult.AuthoringCapture authoring(
      Site bound,
      Map<String, byte[]> captured,
      StoredInputs.Selection selection,
      @Nullable WorldView layout) {
    var files = new TreeMap<String, EditorResult.Source>(CodePointOrder.INSTANCE);
    bound
        .dataFiles()
        .forEach(path ->
            files.put(
                layout == null ? path : SiteDirectory.dataPath(layout, path),
                new EditorResult.Source(java.util.Objects.requireNonNull(captured.get(path)))));
    var digests = new Digests(bound.extensions(), captured);
    var paths = new TreeMap<String, Map<String, String>>(CodePointOrder.INSTANCE);
    var own = new TreeMap<String, EditorResult.Source>(CodePointOrder.INSTANCE);
    var named = new TreeMap<String, EditorResult.Source>(CodePointOrder.INSTANCE);
    var texts = new TreeMap<String, EditorResult.Source>(CodePointOrder.INSTANCE);
    bound
        .extensions()
        .forEach(element -> {
          var members = new TreeMap<String, String>(CodePointOrder.INSTANCE);
          element
              .effective()
              .forEach((name, value) -> {
                if (value instanceof Site.MemberValue.DataFileValue file) {
                  members.put(
                      name,
                      layout == null ? file.path() : SiteDirectory.dataPath(layout, file.path()));
                }
              });
          String identity =
              layout == null ? element.name() : layout.scope().qualify(element.name());
          paths.put(identity, members);
          own.put(identity, new EditorResult.Source(digests.own(element.name())));
          named.put(identity, new EditorResult.Source(digests.named(element.name())));
          texts.put(identity, new EditorResult.Source(digests.memberTexts(element.name())));
        });
    var protections = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    bound.namedProtections().forEach((name, box) -> protections.put(name, box(box)));
    Optional<EditorResult.SiteConstraints> constraints =
        protections.size() == bound.protections().size()
                && Set.copyOf(bound.namedProtections().values())
                    .equals(Set.copyOf(bound.protections()))
            ? Optional.of(
                new EditorResult.SiteConstraints(
                    box(bound.bounds()),
                    protections,
                    world(selection),
                    registry(selection),
                    bound.allows()))
            : Optional.empty();
    return new EditorResult.AuthoringCapture(files, paths, own, named, constraints, texts);
  }

  /// Retains the selected snapshot's checked files, distinguishing no selection from a failed read.
  private static Optional<EditorResult.WorldSelection> world(StoredInputs.Selection selection) {
    if (selection.snapshot().isEmpty())
      return Optional.of(new EditorResult.WorldSelection.Absent());
    if (!(selection.snapshot().orElseThrow().outcome()
        instanceof Outcome.Done<SnapshotLoad>(var load))) return Optional.empty();
    var files = new TreeMap<String, EditorResult.Source>(CodePointOrder.INSTANCE);
    load.capturedFiles().forEach((path, bytes) -> files.put(path, new EditorResult.Source(bytes)));
    return Optional.of(new EditorResult.WorldSelection.Selected(load.path(), files));
  }

  /// Retains the selected registry's checked bytes, distinguishing absence from failed reads.
  private static Optional<EditorResult.RegistrySelection> registry(
      StoredInputs.Selection selection) {
    if (selection.registry().isEmpty())
      return Optional.of(new EditorResult.RegistrySelection.Absent());
    return selection
        .registryInput()
        .<EditorResult.RegistrySelection>map(input ->
            new EditorResult.RegistrySelection.Selected(
                input.file().path(StoredKind.REGISTRY),
                new EditorResult.Source(input.file().bytes())));
  }

  private static EditorResult.Box box(Box box) {
    return new EditorResult.Box(
        box.min().x(), box.min().y(), box.min().z(), box.max().x(), box.max().y(), box.max().z());
  }

  /// Copies only immutable registration and registry data from this compile, so nothing the editor
  /// keeps holds component code. Without a registry dump the block ids are empty.
  static EditorResult.Metadata metadata(Loaded components, List<String> blockIds) {
    return metadata(components, blockIds, EditorResult.BlockStates.NONE);
  }

  /// As [#metadata(Loaded, List)], with the properties of the registry dump's blocks.
  static EditorResult.Metadata metadata(
      Loaded components, List<String> blockIds, EditorResult.BlockStates blockStates) {
    var byName = new LinkedHashMap<String, Registration>();
    components
        .registrations()
        .forEach(registration ->
            byName.put(registration.component() + " " + registration.name(), registration));

    Kinds kinds = components.kinds();
    var registered = new ArrayList<EditorResult.Kind>();
    kinds
        .components()
        .forEach((component, byKind) ->
            byKind.forEach((name, members) -> {
              Registration registration = byName.get(component + " " + name);
              if (registration == null) {
                throw new EngineFault(
                    "bound-kind-is-registered", component + " registered no " + name);
              }
              registered.add(
                  kind(
                      members,
                      registration,
                      components.requires().getOrDefault(component, List.of())));
            }));
    var groups = new ArrayList<EditorResult.Group>();
    kinds
        .groups()
        .forEach((component, group) ->
            groups.add(
                group(
                    component,
                    group,
                    EditorPresentation.settings(
                        java.util.Objects.requireNonNull(components.settings().get(component))
                            .presentation()))));
    return new EditorResult.Metadata(
        registered,
        kinds.libraries(),
        blockIds,
        groups,
        blockStates,
        kinds.libraryIds(),
        components.aspects());
  }

  /// The kinds and groups of settings the editor sees for kinds declared with no registration
  /// behind them: each has its members and nothing a registration adds, no features, reads or
  /// presentation.
  static EditorResult.Metadata metadata(Kinds kinds) {
    var declared = new ArrayList<EditorResult.Kind>();
    kinds
        .components()
        .forEach((component, byKind) ->
            byKind.forEach((name, members) ->
                declared.add(
                    kind(
                        component,
                        name,
                        members,
                        new Annotations(
                            List.of(),
                            List.of(),
                            Map.of(),
                            EditorResult.Presentation.EMPTY,
                            Optional.empty(),
                            Optional.empty(),
                            kinds.nestedBlocks(component, name),
                            ValueDeclarations.none())))));
    var groups = new ArrayList<EditorResult.Group>();
    kinds
        .groups()
        .forEach((component, group) ->
            groups.add(group(component, group, EditorResult.Presentation.EMPTY)));
    return new EditorResult.Metadata(
        declared,
        kinds.libraries(),
        List.of(),
        groups,
        EditorResult.BlockStates.NONE,
        kinds.libraryIds(),
        kinds.aspects());
  }

  /// Retains the registered lock and the uses resolved by this binding.
  static Optional<EditorResult.RegisteredLoad> registeredLoad(
      Loaded components, SiteCheck.Inspection inspection) {
    return components
        .fingerprints()
        .flatMap(fingerprints ->
            inspection
                .uses()
                .map(names -> {
                  var locked = new TreeMap<String, String>(CodePointOrder.INSTANCE);
                  fingerprints.forEach((id, fingerprint) -> locked.put(id, fingerprint.text()));
                  var jars = new TreeMap<String, EditorResult.Source>(CodePointOrder.INSTANCE);
                  components
                      .jarBytes()
                      .forEach((path, bytes) -> jars.put(path, new EditorResult.Source(bytes)));
                  return new EditorResult.RegisteredLoad(
                      locked,
                      names,
                      components.lockBytes(),
                      Optional.of(jars),
                      Optional.of(components.capturedLibraries()));
                }));
  }

  /// The members of a kind or of a group of settings as the editor sees them: each member's type,
  /// which of them a block may leave out, the words of each choice and the fields of each records
  /// member.
  private record Shape(
      Map<String, String> members,
      Set<String> optional,
      Map<String, List<String>> choices,
      Map<String, List<EditorResult.Field>> fields,
      Map<String, EditorResult.LocalNames> names) {}

  /// The shape of members as binding sees them, in the order they are given.
  private static Shape shape(Map<String, Kinds.Declared> declared) {
    var members = new LinkedHashMap<String, String>();
    var optional = new LinkedHashSet<String>();
    var choices = new LinkedHashMap<String, List<String>>();
    var fields = new LinkedHashMap<String, List<EditorResult.Field>>();
    var names = new LinkedHashMap<String, EditorResult.LocalNames>();
    declared.forEach((member, shape) -> {
      members.put(member, shape.type().name());
      if (shape.optional()) {
        optional.add(member);
      }
      if (shape.type() == Kinds.Type.CHOICE) {
        choices.put(member, shape.choices());
      }
      shape.names().ifPresent(local -> names.put(member, localNames(local)));
      if (shape.type() == Kinds.Type.RECORDS) {
        fields.put(
            member,
            shape.fields().stream()
                .map(field ->
                    new EditorResult.Field(
                        field.name(),
                        field.type().name(),
                        field.optional(),
                        field.choices(),
                        field.names().map(EditorProjection::localNames),
                        field.rule()))
                .toList());
      }
    });
    return new Shape(members, optional, choices, fields, names);
  }

  /// The scope and use of a name member as the editor keeps them.
  private static EditorResult.LocalNames localNames(Member.LocalNames local) {
    var use =
        switch (local.use()) {
          case DEFINES -> EditorResult.NameUse.DEFINES;
          case REFERS -> EditorResult.NameUse.REFERS;
          case OPEN -> EditorResult.NameUse.OPEN;
        };
    return new EditorResult.LocalNames(local.scope().text(), use);
  }

  /// The group of settings a component declared, with the members it holds.
  private static EditorResult.Group group(
      String component, Kinds.Group group, EditorResult.Presentation presentation) {
    Shape shape = shape(group.members());
    return new EditorResult.Group(
        component,
        group.name(),
        shape.members(),
        shape.optional(),
        shape.choices(),
        shape.fields(),
        presentation);
  }

  /// One kind's members with the features, reads and description its registration gives.
  private static EditorResult.Kind kind(
      Map<String, Kinds.Declared> declared, Registration registration, List<String> requires) {
    List<EditorResult.Feature> features =
        registration.features().stream()
            .map(feature -> new EditorResult.Feature(feature.name().text(), feature.type().name()))
            .toList();
    List<EditorResult.KindRead> reads =
        registration.reads().stream().map(EditorProjection::kindRead).toList();
    return kind(
        registration.component(),
        registration.name(),
        declared,
        new Annotations(
            features,
            reads,
            peerAreas(registration.members()),
            EditorPresentation.of(registration),
            registration.peerPlace(),
            registration
                .referencePlace()
                .map(place ->
                    new EditorResult.ReferenceDeclaration(
                        place.implementation(), place.inputs(), requires)),
            registration.nestedBlocks(),
            registration.values()));
  }

  /// What a registration adds to a kind's declared members.
  private record Annotations(
      List<EditorResult.Feature> features,
      List<EditorResult.KindRead> reads,
      Map<String, List<String>> peerAreas,
      EditorResult.Presentation presentation,
      Optional<PeerPlace> peerPlace,
      Optional<EditorResult.ReferenceDeclaration> referencePlace,
      List<NestedBlock> nestedBlocks,
      ValueDeclarations values) {}

  /// One kind's members with the annotations a registration, if any, gives.
  private static EditorResult.Kind kind(
      String component,
      String name,
      Map<String, Kinds.Declared> declared,
      Annotations annotations) {
    Shape shape = shape(declared);
    var solved = new TreeSet<String>(CodePointOrder.INSTANCE);
    var kits = new TreeSet<String>(CodePointOrder.INSTANCE);
    var rules = new LinkedHashMap<String, EditorResult.NameRule>();
    declared.forEach((member, declaration) -> {
      if (!declaration.rule().equals(EditorResult.NameRule.NONE))
        rules.put(member, declaration.rule());
      if (declaration.solved()) solved.add(member);
      if (declaration.kit()) kits.add(member);
    });
    return new EditorResult.Kind(
        component,
        name,
        shape.members(),
        annotations.features(),
        annotations.reads(),
        Optional.empty(),
        shape.optional(),
        shape.choices(),
        shape.fields(),
        Optional.of(solved),
        annotations.peerAreas(),
        annotations.presentation(),
        shape.names(),
        kits,
        annotations.peerPlace(),
        annotations.referencePlace(),
        annotations.nestedBlocks(),
        rules,
        annotations.values());
  }

  /// Retains only the declarations explicitly marked for other solvers.
  private static Map<String, List<String>> peerAreas(List<Member> members) {
    var roles = new LinkedHashMap<String, List<String>>();
    for (Member member : members) {
      if (member.peerArea()) {
        roles.put(member.name().text(), List.of());
      } else if (member.type() == Member.Type.RECORDS) {
        var fields =
            member.fields().stream()
                .filter(Member::peerArea)
                .map(field -> field.name().text())
                .toList();
        if (!fields.isEmpty()) roles.put(member.name().text(), fields);
      }
    }
    return roles;
  }

  /// A read as the editor knows it. A digest has no feature or role to name.
  private static EditorResult.KindRead kindRead(Read read) {
    return switch (read) {
      case Read.OfFeature feature ->
          new EditorResult.KindRead(
              feature.member().text(), EditorResult.ReadKind.FEATURE, feature.feature().text());
      case Read.OfFacet facet ->
          new EditorResult.KindRead(
              facet.member().text(), EditorResult.ReadKind.FACET, facet.role().text());
      case Read.OfComposedFacet composed ->
          new EditorResult.KindRead(
              composed.member().text(),
              EditorResult.ReadKind.COMPOSED_FACET,
              composed.role().text());
      case Read.OfDigest digest ->
          new EditorResult.KindRead(
              digest.member().text(),
              EditorResult.ReadKind.DIGEST,
              digest.required().map(required -> required.text()).orElse(""));
    };
  }

  /// Projects the retained cells, leaving an element unlowered when no cells were produced for it.
  static EditorResult.Element element(
      SiteCheck.BoundElement element,
      Map<String, List<EditorCells.Cell>> cells,
      Map<String, EditorResult.SolveState> solved) {
    return element(element, cells, solved, null);
  }

  /// Lowering and saved solves use local names. Only the editor exposes the full identity.
  private static String local(@Nullable WorldView layout, SiteCheck.BoundElement element) {
    return layout == null ? element.name() : layout.scope().local(element.name());
  }

  /// Project the compiler's local facts back to the element the editor displays.
  private static EditorResult.Element element(
      SiteCheck.BoundElement element,
      Map<String, List<EditorCells.Cell>> cells,
      Map<String, EditorResult.SolveState> solved,
      @Nullable WorldView layout) {
    List<EditorCells.Cell> found = cells.get(local(layout, element));
    Optional<List<EditorResult.Cell>> projected =
        Optional.ofNullable(found)
            .map(list ->
                list.stream()
                    .map(cell ->
                        new EditorResult.Cell(
                            cell.at().x(),
                            cell.at().y(),
                            cell.at().z(),
                            EditorResult.Role.valueOf(cell.role().name()),
                            cell.role() == EditorCells.Role.ADOPT
                                ? Optional.empty()
                                : Optional.of(cell.block()),
                            layout == null
                                ? cell.takenBy()
                                : cell.takenBy().map(layout.scope()::qualify)))
                    .toList());
    return element(element, element.name(), projected.orElse(null), solved);
  }

  /// Build a local binding for extension calls without changing the source spans.
  static EditorResult.Element binding(SiteCheck.BoundElement element, @Nullable WorldView layout) {
    return element(element, local(layout, element), null, Map.of());
  }

  /// Share all source positions and members between the two name projections.
  private static EditorResult.Element element(
      SiteCheck.BoundElement element,
      String name,
      @Nullable List<EditorResult.Cell> cells,
      Map<String, EditorResult.SolveState> solved) {
    var projected = Optional.ofNullable(cells);
    return new EditorResult.Element(
        name,
        element.kind(),
        element.component(),
        element.start(),
        element.end(),
        element.nameStart(),
        element.nameEnd(),
        projected.flatMap(EditorProjection::box),
        projected,
        element.members(),
        solved,
        element.origin());
  }

  /// Finds the smallest inclusive box of a nonempty cell set.
  private static Optional<EditorResult.Box> box(List<EditorResult.Cell> cells) {
    if (cells.isEmpty()) {
      return Optional.empty();
    }
    long minX = Long.MAX_VALUE, minY = Long.MAX_VALUE, minZ = Long.MAX_VALUE;
    long maxX = Long.MIN_VALUE, maxY = Long.MIN_VALUE, maxZ = Long.MIN_VALUE;
    for (EditorResult.Cell cell : cells) {
      minX = Math.min(minX, cell.x());
      minY = Math.min(minY, cell.y());
      minZ = Math.min(minZ, cell.z());
      maxX = Math.max(maxX, cell.x());
      maxY = Math.max(maxY, cell.y());
      maxZ = Math.max(maxZ, cell.z());
    }
    return Optional.of(new EditorResult.Box(minX, minY, minZ, maxX, maxY, maxZ));
  }

  /// Fingerprints the exact bytes captured by the compile, sorted by kind and path.
  static List<EditorResult.Input> inputs(
      SiteDirectory.Capture designs,
      List<EditorResult.Input> registryInputs,
      List<EditorResult.Input> stored,
      Map<String, byte[]> data,
      Set<String> absentData) {
    var inputs = new ArrayList<EditorResult.Input>();
    var effective = designs.effective();
    effective.forEach((path, bytes) -> inputs.add(input("design", path, bytes)));
    if (!effective.containsKey("world.ae") && !effective.containsKey("site.ae"))
      inputs.add(absent("design", "site.ae"));
    designs.disk().forEach((path, bytes) -> inputs.add(input("disk", path, bytes)));
    designs.absent().forEach(path -> inputs.add(absent("disk", path)));
    inputs.addAll(registryInputs);
    data.forEach((path, bytes) ->
        inputs.add(
            new EditorResult.Input(
                "data", path, Optional.of(DataFingerprints.of(bytes).digits()))));
    absentData.forEach(path -> inputs.add(absent("data", path)));
    inputs.addAll(stored);
    inputs.sort(
        Comparator.comparing(EditorResult.Input::kind, CodePointOrder.INSTANCE)
            .thenComparing(EditorResult.Input::path, CodePointOrder.INSTANCE));
    return List.copyOf(inputs);
  }

  /// The identity records of both stored files of a compile made with them. A tiled snapshot's is
  /// its manifest, whose bytes name each tile by its digest.
  static List<EditorResult.Input> stored(StoredInputs.Loaded stored) {
    return List.of(
        input("snapshot", stored.snapshotLoad().path(), stored.snapshotLoad().bytes()),
        input(
            "registry",
            stored.registryFile().path(StoredKind.REGISTRY),
            stored.registryFile().bytes()));
  }

  /// The identity records of the selected stored files that were read. A selection that names no
  /// readable file contributes no record, as an unselected one does, since no lowering used it.
  static List<EditorResult.Input> stored(StoredInputs.Selection selection) {
    var records = new ArrayList<EditorResult.Input>();
    selection
        .snapshot()
        .ifPresent(selected -> {
          if (selected.outcome() instanceof Outcome.Done<SnapshotLoad> done) {
            SnapshotLoad load = done.value();
            records.add(input("snapshot", load.path(), load.bytes()));
          }
        });
    selection
        .registryInput()
        .ifPresent(read ->
            records.add(
                input("registry", read.file().path(StoredKind.REGISTRY), read.file().bytes())));
    return List.copyOf(records);
  }

  /// Fingerprints the lock and every named jar, including refused and absent inputs.
  static List<EditorResult.Input> registryInputs(ComponentRegistry.Inspection inspection) {
    return registryInputs(inspection, "ae.lock");
  }

  /// The registry input must retain the spelling of the lock that was actually read.
  static List<EditorResult.Input> registryInputs(
      ComponentRegistry.Inspection inspection, String lock) {
    var inputs = new ArrayList<EditorResult.Input>();
    inputs.add(
        inspection
            .lockBytes()
            .map(bytes -> input("lock", lock, bytes))
            .orElseGet(() -> absent("lock", lock)));
    inspection.jarBytes().forEach((path, bytes) -> inputs.add(input("jar", path, bytes)));
    inspection.absentJars().forEach(path -> inputs.add(absent("jar", path)));
    inputs.sort(
        Comparator.comparing(EditorResult.Input::kind, CodePointOrder.INSTANCE)
            .thenComparing(EditorResult.Input::path, CodePointOrder.INSTANCE));
    return List.copyOf(inputs);
  }

  /// Fingerprints the lock and every jar it names as they were read without a load, recording them
  /// as [#registryInputs(ComponentRegistry.Inspection)] does.
  static List<EditorResult.Input> registryInputs(LockedJars.Read read) {
    return registryInputs(read, "ae.lock");
  }

  /// The same input identity as a load, without executing registrations.
  static List<EditorResult.Input> registryInputs(LockedJars.Read read, String lock) {
    var inputs = new ArrayList<EditorResult.Input>();
    inputs.add(
        read.lock().map(bytes -> input("lock", lock, bytes)).orElseGet(() -> absent("lock", lock)));
    read.jars().forEach((path, bytes) -> inputs.add(input("jar", path, bytes)));
    read.absent().forEach(path -> inputs.add(absent("jar", path)));
    inputs.sort(
        Comparator.comparing(EditorResult.Input::kind, CodePointOrder.INSTANCE)
            .thenComparing(EditorResult.Input::path, CodePointOrder.INSTANCE));
    return List.copyOf(inputs);
  }

  private static EditorResult.Input input(String kind, String path, byte[] bytes) {
    return new EditorResult.Input(kind, path, Optional.of(DataFingerprints.of(bytes).digits()));
  }

  private static EditorResult.Input absent(String kind, String path) {
    return new EditorResult.Input(kind, path, Optional.empty());
  }
}
