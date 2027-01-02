package org.assemblyengine.engine.editor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.RowSource;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.reference.BoundCalculations;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.schema.PeerPlaceShape;
import org.assemblyengine.engine.schema.ReferencePlaceShape;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.ValueDeclarations;

/// A read-only compile for an editor, including the binding checkpoint when binding succeeded.
///
/// @param findings findings and their resulting severities
/// @param sources effective design bytes by world-relative path
/// @param registryInputs the captured lock and jars, including a refused load
/// @param inputs the captured compile inputs, including data named by a refused binding
/// @param metadata the immutable language and registry metadata captured by the compile
/// @param bound the bound model, empty when binding did not succeed
/// @param status which stored files the compile used and what each of its checks did
/// @param kits the captured bytes of each open kit and of each kit a finding is placed in, by
///   world-relative path; a kit is no design, so it is not among the sources
/// @param kitFindings the findings of open kits that the compile's verdict does not hold: those of
///   a kit no member names, or of any kit when the compile stopped before it read kits
public record EditorResult(
    List<Diagnostic> findings,
    Map<String, Source> sources,
    List<Input> registryInputs,
    Optional<List<Input>> inputs,
    Optional<Metadata> metadata,
    Optional<Bound> bound,
    Status status,
    Map<String, Source> kits,
    List<Diagnostic> kitFindings) {
  /// Retains immutable copies of the captured results.
  public EditorResult {
    findings = List.copyOf(findings);
    sources = Map.copyOf(sources);
    registryInputs = List.copyOf(registryInputs);
    inputs = inputs.map(List::copyOf);
    kits = Map.copyOf(kits);
    kitFindings = List.copyOf(kitFindings);
  }

  /// A compile of the files alone, with no kit open.
  public EditorResult(
      List<Diagnostic> findings,
      Map<String, Source> sources,
      List<Input> registryInputs,
      Optional<List<Input>> inputs,
      Optional<Metadata> metadata,
      Optional<Bound> bound,
      Status status,
      Map<String, Source> kits) {
    this(findings, sources, registryInputs, inputs, metadata, bound, status, kits, List.of());
  }

  /// A compile that found nothing in a kit.
  public EditorResult(
      List<Diagnostic> findings,
      Map<String, Source> sources,
      List<Input> registryInputs,
      Optional<List<Input>> inputs,
      Optional<Metadata> metadata,
      Optional<Bound> bound,
      Status status) {
    this(findings, sources, registryInputs, inputs, metadata, bound, status, Map.of(), List.of());
  }

  /// The bytes that a finding's line and column in a file are counted in: those of a design, or of
  /// a kit.
  public Optional<Source> placed(String path) {
    return Optional.ofNullable(sources.get(path)).or(() -> Optional.ofNullable(kits.get(path)));
  }

  /// What an editor shows: the compile's findings, then those of open kits it does not hold.
  public List<Diagnostic> diagnostics() {
    if (kitFindings.isEmpty()) return findings;
    var shown = new ArrayList<>(findings);
    shown.addAll(kitFindings);
    return List.copyOf(shown);
  }

  /// This compile with the kit bytes and the kit findings given in place of its own.
  public EditorResult withKits(Map<String, Source> held, List<Diagnostic> found) {
    return new EditorResult(
        findings, sources, registryInputs, inputs, metadata, bound, status, held, found);
  }

  /// What a compile found that stands between its assembly and a settled plan, which is where a run
  /// of every pending solve starts.
  ///
  /// @param lowered whether the compile lowered the bound assembly, without which it cannot say
  ///   what waits for a solve
  /// @param findings the findings that are errors or wait for a solve, in the compile's order
  public record Blocking(boolean lowered, List<Finding> findings) {
    /// Copies the findings.
    public Blocking {
      findings = List.copyOf(findings);
    }
  }

  /// The findings of this compile that are not warnings, and whether it lowered the assembly. Only
  /// a lowering gives a bound assembly its design. The world check can find a problem, such as a
  /// snapshot of another dimension, and stop before one.
  public Blocking blocking() {
    return new Blocking(
        bound.flatMap(Bound::design).isPresent(),
        findings.stream()
            .filter(diagnostic -> diagnostic.standing() != Finding.Standing.WARNING)
            .map(Diagnostic::finding)
            .toList());
  }

  /// The captured settings and constraints used to construct solve contexts.
  ///
  /// @param ownDigests gives the SHA-256 digest of an extension element's own members by its name,
  ///   which a solve that asked for the element as a peer depends on
  /// @param requires the components each solver can reach through its requirements
  /// @param names all named blocks in a design capture used to check a creation
  public record SolvedBinding(
      Metadata metadata,
      List<String> uses,
      SiteConstraints constraints,
      List<Element> elements,
      List<Setting> settings,
      Function<String, byte[]> ownDigests,
      Map<String, List<String>> requires,
      Set<String> names,
      Function<String, byte[]> namedDigests,
      Map<ReferencePlace.Target, ReferencePlace> calculations) {
    /// Copies the lists.
    public SolvedBinding {
      uses = List.copyOf(uses);
      elements = List.copyOf(elements);
      settings = List.copyOf(settings);
      Objects.requireNonNull(ownDigests);
      Objects.requireNonNull(namedDigests);
      requires = Map.copyOf(copyLists(requires));
      names = Set.copyOf(names);
      calculations = Map.copyOf(BoundCalculations.bind(calculations));
    }

    /// A binding with no available component calculations.
    public SolvedBinding(
        Metadata metadata,
        List<String> uses,
        SiteConstraints constraints,
        List<Element> elements,
        List<Setting> settings,
        Function<String, byte[]> ownDigests,
        Map<String, List<String>> requires,
        Set<String> names,
        Function<String, byte[]> namedDigests) {
      this(
          metadata,
          uses,
          constraints,
          elements,
          settings,
          ownDigests,
          requires,
          names,
          namedDigests,
          Map.of());
    }

    /// Attach the calculations from the same registration as the captured declarations.
    public SolvedBinding withCalculations(Map<ReferencePlace.Target, ReferencePlace> available) {
      return new SolvedBinding(
          metadata,
          uses,
          constraints,
          elements,
          settings,
          ownDigests,
          requires,
          names,
          namedDigests,
          available);
    }

    /// A binding without the data files needed for named digests.
    public SolvedBinding(
        Metadata metadata,
        List<String> uses,
        SiteConstraints constraints,
        List<Element> elements,
        List<Setting> settings,
        Function<String, byte[]> ownDigests,
        Map<String, List<String>> requires,
        Set<String> names) {
      this(
          metadata,
          uses,
          constraints,
          elements,
          settings,
          ownDigests,
          requires,
          names,
          name -> {
            throw new IllegalStateException("The binding holds no named digest of " + name);
          });
    }

    /// Adds the named digests from the same capture as the binding.
    public SolvedBinding withNamedDigests(Function<String, byte[]> digests) {
      return new SolvedBinding(
          metadata,
          uses,
          constraints,
          elements,
          settings,
          ownDigests,
          requires,
          names,
          digests,
          calculations);
    }

    /// A binding for a context that has no design questions.
    public SolvedBinding(
        Metadata metadata,
        List<String> uses,
        SiteConstraints constraints,
        List<Element> elements,
        List<Setting> settings,
        Function<String, byte[]> ownDigests) {
      this(metadata, uses, constraints, elements, settings, ownDigests, Map.of(), Set.of());
    }

    /// A binding for a context that records no peers, which asks for no digest.
    public SolvedBinding(
        Metadata metadata,
        List<String> uses,
        SiteConstraints constraints,
        List<Element> elements,
        List<Setting> settings) {
      this(
          metadata,
          uses,
          constraints,
          elements,
          settings,
          name -> {
            throw new IllegalStateException("The binding holds no digest of " + name);
          });
    }
  }

  /// The stored files a compile used and the outcome of each of its checks, in pipeline order.
  public record Status(Stored snapshot, Stored registry, List<Check> checks) {
    public Status {
      checks = List.copyOf(checks);
    }
  }

  /// What became of one stored file selection.
  public sealed interface Stored {
    /// Nothing is selected.
    record Unselected() implements Stored {}

    /// The selector names one stored file, which the compile read and used.
    record Loaded(String selector, String digest, String path) implements Stored {}

    /// The selector names no file, several files, or a file whose reader refuses it.
    record Unusable(String selector, Cause cause) implements Stored {}

    /// The selector names a readable file that cannot be used with this assembly.
    record Incompatible(String selector, String digest, String path, Cause cause)
        implements Stored {}
  }

  /// The stored files a check can require.
  public enum StoredName {
    SNAPSHOT,
    REGISTRY
  }

  /// The checks of an editor compile, in the order a status lists them.
  public enum CheckName {
    /// Reading `ae.lock` and loading the locked components and block packs.
    COMPONENTS,
    /// Parsing and binding every design file against the loaded kinds.
    SOURCE,
    /// Whether each read an extension element declares names an element that can be read.
    REFERENCES,
    /// Whether the block pack families' merges agree with the stored registry dump.
    REGISTRY,
    /// Lowering, composition, physical checks and planning against the stored snapshot.
    WORLD
  }

  /// What a check did.
  public enum CheckState {
    /// It ran and found nothing.
    PASSED,
    /// It ran and found at least one problem.
    PROBLEMS,
    /// It did not run because a stored file it requires is unselected or unusable.
    UNAVAILABLE,
    /// It did not run because a check it depends on found problems.
    BLOCKED
  }

  /// One check's state, and the stored files whose absence made it unavailable.
  public record Check(CheckName name, CheckState state, List<StoredName> missing) {
    public Check {
      missing = List.copyOf(missing);
    }
  }

  /// The component and kind of a checked aspect claim.
  public record Claim(String component, String kind) {}

  /// Each definition by full id, including definitions with no claimants, and each component's
  /// direct requirements. A transitive class loader dependency gives no right to use an aspect.
  public record Aspects(Map<String, List<Claim>> definitions, Map<String, List<String>> requires) {
    /// A capture with no checked registration. A registered component always has a requirements
    /// entry, even when it requires nothing.
    public static final Aspects UNAVAILABLE = new Aspects(Map.of(), Map.of());

    public Aspects {
      definitions = Map.copyOf(copyLists(definitions));
      requires = Map.copyOf(copyLists(requires));
    }

    /// A definition, a claim and a field requirement use the same full identity.
    public static String label(Aspect.Id id) {
      return id.component() + ":" + id.name().text();
    }

    /// Restore the full identity from its captured spelling.
    public static Aspect.Id id(String label) {
      int colon = label.indexOf(':');
      if (colon < 0) throw new IllegalArgumentException("an aspect needs its owner");
      return new Aspect.Id(label.substring(0, colon), new Name(label.substring(colon + 1)));
    }
  }

  /// The kinds, the groups of settings and the registry available to editor queries for this
  /// generation.
  ///
  /// @param libraryIds the path of each locked library's directory by the library's id, which a
  ///   data member that names a library's file looks up
  /// @param aspects checked aspect facts, absent for captures predating their retention
  /// @param sockets checked openings and word providers, absent for older captures
  public record Metadata(
      List<Kind> kinds,
      Map<String, List<String>> libraries,
      List<String> blockIds,
      List<Group> groups,
      BlockStates blockStates,
      Map<String, String> libraryIds,
      Optional<Aspects> aspects,
      Map<String, List<String>> kitNames,
      SocketFacts.Batch sockets) {
    /// Metadata captured before the socket summary was retained.
    public Metadata(
        List<Kind> kinds,
        Map<String, List<String>> libraries,
        List<String> blockIds,
        List<Group> groups,
        BlockStates blockStates,
        Map<String, String> libraryIds,
        Optional<Aspects> aspects,
        Map<String, List<String>> kitNames) {
      this(
          kinds,
          libraries,
          blockIds,
          groups,
          blockStates,
          libraryIds,
          aspects,
          kitNames,
          SocketFacts.Batch.UNAVAILABLE);
    }

    /// Registration metadata before the effective kits are read.
    public Metadata(
        List<Kind> kinds,
        Map<String, List<String>> libraries,
        List<String> blockIds,
        List<Group> groups,
        BlockStates blockStates,
        Map<String, String> libraryIds,
        Optional<Aspects> aspects) {
      this(
          kinds,
          libraries,
          blockIds,
          groups,
          blockStates,
          libraryIds,
          aspects,
          Map.of(),
          SocketFacts.Batch.UNAVAILABLE);
    }

    /// Names contributed by the successfully parsed kits of this assembly.
    public Metadata withKitNames(Map<String, List<String>> names) {
      return new Metadata(
          kinds, libraries, blockIds, groups, blockStates, libraryIds, aspects, names, sockets);
    }

    /// Copies the captured metadata, including each library's uses.
    public Metadata {
      Objects.requireNonNull(aspects, "aspects");
      Objects.requireNonNull(sockets, "sockets");
      kitNames = Map.copyOf(copyLists(kitNames));
      libraryIds = Map.copyOf(libraryIds);
      Objects.requireNonNull(blockStates, "blockStates");
      kinds = List.copyOf(kinds);
      var copy = new java.util.LinkedHashMap<String, List<String>>();
      libraries.forEach((path, uses) -> copy.put(path, List.copyOf(uses)));
      libraries = Map.copyOf(copy);
      blockIds = List.copyOf(blockIds);
      groups = List.copyOf(groups);
      for (var kind : kinds) {
        if (kind.referencePlace().isPresent()
            && !kind.referencePlace().orElseThrow().fits(kind, kinds, groups)) {
          throw new IllegalArgumentException(
              "reference place does not match the captured declarations");
        }
      }
    }

    /// Supplies the registration to authoring, marking a missing capture explicitly.
    public Aspects registeredAspects() {
      return aspects.orElse(Aspects.UNAVAILABLE);
    }

    /// An older capture without checked aspect facts.
    public Metadata(
        List<Kind> kinds,
        Map<String, List<String>> libraries,
        List<String> blockIds,
        List<Group> groups,
        BlockStates blockStates,
        Map<String, String> libraryIds) {
      this(kinds, libraries, blockIds, groups, blockStates, libraryIds, Optional.empty());
    }

    /// Metadata of components that declared no group of settings.
    public Metadata(List<Kind> kinds, Map<String, List<String>> libraries, List<String> blockIds) {
      this(kinds, libraries, blockIds, List.of());
    }

    /// Metadata that carries no block states.
    public Metadata(
        List<Kind> kinds,
        Map<String, List<String>> libraries,
        List<String> blockIds,
        List<Group> groups) {
      this(kinds, libraries, blockIds, groups, BlockStates.NONE);
    }

    /// Metadata of a world whose lock names no library by id.
    public Metadata(
        List<Kind> kinds,
        Map<String, List<String>> libraries,
        List<String> blockIds,
        List<Group> groups,
        BlockStates blockStates) {
      this(kinds, libraries, blockIds, groups, blockStates, Map.of());
    }
  }

  /// The properties each block of the selected registry dump takes, with the values each accepts,
  /// both in the dump's order. Blocks with no property are left out. Built from one compile's
  /// registry and never written to a checkpoint or a reply.
  public record BlockStates(Map<String, Map<String, List<String>>> properties) {
    public static final BlockStates NONE = new BlockStates(Map.of());

    /// Copies only the outer map, in order of block id (resource ids are ASCII, so this is code
    /// point order). The inner maps and lists come from the registry, which holds them immutable
    /// and in dump order; copying them would lose that order.
    public BlockStates {
      properties = Collections.unmodifiableMap(new TreeMap<>(properties));
    }

    /// The properties of a block, empty when the dump lists none or the block is not listed.
    public Optional<Map<String, List<String>>> of(String block) {
      return Optional.ofNullable(properties.get(block));
    }
  }

  /// One component's group of settings: the members a `settings` block named for it holds.
  ///
  /// @param component the id of the component that declared the group
  /// @param name the group's name, which a `settings` block is named for
  /// @param members the type of each setting
  /// @param optional the names of the settings a block may leave out
  /// @param choices the words of each setting of type `CHOICE`, in the order declared
  /// @param fields the fields of each setting of type `RECORDS`, in the order declared
  /// @param presentation display facts and ordered display groups for its settings
  public record Group(
      String component,
      String name,
      Map<String, String> members,
      Set<String> optional,
      Map<String, List<String>> choices,
      Map<String, List<Field>> fields,
      Presentation presentation) {
    /// Copies the parts, keeping the members in the order they were given.
    public Group {
      members = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(members));
      optional = Set.copyOf(optional);
      choices =
          java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(copyLists(choices)));
      fields =
          java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(copyLists(fields)));
    }

    /// A group's declarations without presentation facts.
    public Group(
        String component,
        String name,
        Map<String, String> members,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields) {
      this(component, name, members, optional, choices, fields, Presentation.EMPTY);
    }
  }

  /// The retained input tree and the owner's requirements, without the component's code.
  public record ReferenceDeclaration(
      String implementation, List<ReferencePlace.Path> inputs, List<String> requires) {
    /// Copies the inputs and the captured requirement closure.
    public ReferenceDeclaration {
      Objects.requireNonNull(implementation);
      inputs = List.copyOf(inputs);
      requires = List.copyOf(requires);
    }

    /// A retained path must still name the declared fields in the owner's scope.
    private boolean fits(Kind root, List<Kind> kinds, List<Group> groups) {
      if (Set.copyOf(requires).size() != requires.size()
          || requires.contains(root.component())
          || requires.stream().anyMatch(id -> !Forms.COMPONENT_ID.matcher(id).matches()))
        return false;
      return ReferencePlaceShape.fits(
          root.component(),
          implementation,
          inputs,
          Set.copyOf(requires),
          shape(root.members(), root.optional(), root.fields()),
          target ->
              kinds.stream()
                  .filter(k ->
                      k.component().equals(target.component()) && k.name().equals(target.kind()))
                  .map(k -> shape(k.members(), k.optional(), k.fields()))
                  .findFirst(),
          component ->
              groups.stream()
                  .filter(g -> g.component().equals(component))
                  .map(g -> shape(g.members(), g.optional(), g.fields()))
                  .findFirst()
                  .orElse(List.of()));
    }

    /// Both kinds and settings supply ordered fields with omission rules.
    private static List<ReferencePlaceShape.Field> shape(
        Map<String, String> members, Set<String> optional, Map<String, List<Field>> fields) {
      return members.entrySet().stream()
          .map(entry ->
              new ReferencePlaceShape.Field(
                  entry.getKey(),
                  entry.getValue(),
                  optional.contains(entry.getKey()),
                  fields.getOrDefault(entry.getKey(), List.of()).stream()
                      .map(field ->
                          new ReferencePlaceShape.Field(
                              field.name(), field.type(), field.optional(), List.of()))
                      .toList()))
          .toList();
    }
  }

  /// One component's kind: its member types in declaration order, the features it publishes, the
  /// reads its lowerer makes, and what its component says about it, if anything.
  ///
  /// @param optional the names of the members a block may leave out
  /// @param choices the words of each member of type `CHOICE`, in the order declared
  /// @param fields the fields of each member of type `RECORDS`, in the order declared
  /// @param solved the solved-data member names, or empty when the declaration was not captured
  /// @param peerAreas marked box members, mapped to an empty list for a top-level box or a list of
  ///   marked field names for a records member
  /// @param names the scope and use of each member of type `NAME`
  /// @param kits the names of the data file members that name a kit
  /// @param peerPlace the conservative bound for nearby peer questions, if given
  /// @param nestedBlocks the alternate spellings of records members
  /// @param values the kind's published values and permitted value reads
  public record Kind(
      String component,
      String name,
      Map<String, String> members,
      List<Feature> features,
      List<KindRead> reads,
      Optional<KindDocs> docs,
      Set<String> optional,
      Map<String, List<String>> choices,
      Map<String, List<Field>> fields,
      Optional<Set<String>> solved,
      Map<String, List<String>> peerAreas,
      Presentation presentation,
      Map<String, LocalNames> names,
      Set<String> kits,
      Optional<PeerPlace> peerPlace,
      Optional<ReferenceDeclaration> referencePlace,
      List<NestedBlock> nestedBlocks,
      Map<String, NameRule> rules,
      ValueDeclarations values) {
    /// Copies the parts, keeping the members in declaration order.
    public Kind {
      members = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(members));
      features = List.copyOf(features);
      reads = List.copyOf(reads);
      optional = Set.copyOf(optional);
      choices =
          java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(copyLists(choices)));
      fields =
          java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(copyLists(fields)));
      solved = solved.map(Set::copyOf);
      peerAreas = Map.copyOf(copyLists(peerAreas));
      names = Map.copyOf(names);
      kits = Set.copyOf(kits);
      nestedBlocks = List.copyOf(nestedBlocks);
      rules = Map.copyOf(rules);
      Objects.requireNonNull(values);
      if (peerPlace.isPresent() && referencePlace.isPresent()) {
        throw new IllegalArgumentException("a kind has only one place");
      }
      if (peerPlace.isPresent()
          && !PeerPlaceShape.fits(peerPlace.orElseThrow(), members, optional)) {
        throw new IllegalArgumentException("peer place does not match the kind");
      }
    }

    /// A kind without published values.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved,
        Map<String, List<String>> peerAreas,
        Presentation presentation,
        Map<String, LocalNames> names,
        Set<String> kits,
        Optional<PeerPlace> peerPlace,
        Optional<ReferenceDeclaration> referencePlace,
        List<NestedBlock> nestedBlocks,
        Map<String, NameRule> rules) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          peerAreas,
          presentation,
          names,
          kits,
          peerPlace,
          referencePlace,
          nestedBlocks,
          rules,
          ValueDeclarations.none());
    }

    /// A kind without additional name requirements.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved,
        Map<String, List<String>> peerAreas,
        Presentation presentation,
        Map<String, LocalNames> names,
        Set<String> kits,
        Optional<PeerPlace> peerPlace,
        Optional<ReferenceDeclaration> referencePlace,
        List<NestedBlock> nestedBlocks) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          peerAreas,
          presentation,
          names,
          kits,
          peerPlace,
          referencePlace,
          nestedBlocks,
          Map.of(),
          ValueDeclarations.none());
    }

    /// A kind without alternate record spellings or published values.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved,
        Map<String, List<String>> peerAreas,
        Presentation presentation,
        Map<String, LocalNames> names,
        Set<String> kits,
        Optional<PeerPlace> peerPlace,
        Optional<ReferenceDeclaration> referencePlace) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          peerAreas,
          presentation,
          names,
          kits,
          peerPlace,
          referencePlace,
          List.of(),
          Map.of(),
          ValueDeclarations.none());
    }

    /// A kind without a reference place.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved,
        Map<String, List<String>> peerAreas,
        Presentation presentation,
        Map<String, LocalNames> names,
        Set<String> kits,
        Optional<PeerPlace> peerPlace) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          peerAreas,
          presentation,
          names,
          kits,
          peerPlace,
          Optional.empty(),
          List.of(),
          Map.of(),
          ValueDeclarations.none());
    }

    /// A kind with no declared peer place.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved,
        Map<String, List<String>> peerAreas,
        Presentation presentation,
        Map<String, LocalNames> names,
        Set<String> kits) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          peerAreas,
          presentation,
          names,
          kits,
          Optional.empty(),
          Optional.empty(),
          List.of(),
          Map.of(),
          ValueDeclarations.none());
    }

    /// A kind with no member that names a kit.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved,
        Map<String, List<String>> peerAreas,
        Presentation presentation,
        Map<String, LocalNames> names) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          peerAreas,
          presentation,
          names,
          Set.of(),
          Optional.empty(),
          Optional.empty(),
          List.of(),
          Map.of(),
          ValueDeclarations.none());
    }

    /// A kind with no member of type `NAME` and none that names a kit.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved,
        Map<String, List<String>> peerAreas,
        Presentation presentation) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          peerAreas,
          presentation,
          Map.of(),
          Set.of(),
          Optional.empty(),
          Optional.empty(),
          List.of(),
          Map.of(),
          ValueDeclarations.none());
    }

    /// A kind with no member presentation.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved,
        Map<String, List<String>> peerAreas) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          peerAreas,
          Presentation.EMPTY,
          Map.of(),
          Set.of(),
          Optional.empty(),
          Optional.empty(),
          List.of(),
          Map.of(),
          ValueDeclarations.none());
    }

    /// The element's name or the library's file string that an element or data file member stands
    /// for when a block leaves it out, as the kind declares it.
    public Optional<String> namedDefault(String member) {
      String type = members.get(member);
      return "ELEMENT".equals(type) || "DATA_FILE".equals(type)
          ? presentation.member(member).text("default")
          : Optional.empty();
    }

    /// What an element of this kind names through a member: what its block writes, or else the
    /// default. All that follows the names of captured elements asks this, so that a default counts
    /// as named.
    public Optional<JsonValue> named(Element element, String member) {
      Value written = element.members().get(member);
      return written == null
          ? namedDefault(member).map(JsonString::new)
          : Optional.of(written.value());
    }

    /// Members an author can write, in declaration order.
    public Map<String, String> editableMembers() {
      Set<String> files = solved.orElse(Set.of());
      if (files.isEmpty()) return members;
      var editable = new LinkedHashMap<>(members);
      editable.keySet().removeAll(files);
      return Collections.unmodifiableMap(editable);
    }

    /// A kind with no peer-area declarations.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields,
        Optional<Set<String>> solved) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          solved,
          Map.of(),
          Presentation.EMPTY,
          Map.of(),
          Set.of(),
          Optional.empty(),
          Optional.empty(),
          List.of(),
          Map.of(),
          ValueDeclarations.none());
    }

    /// A kind whose solved-data declarations were not captured.
    public Kind(
        String component,
        String name,
        Map<String, String> members,
        List<Feature> features,
        List<KindRead> reads,
        Optional<KindDocs> docs,
        Set<String> optional,
        Map<String, List<String>> choices,
        Map<String, List<Field>> fields) {
      this(
          component,
          name,
          members,
          features,
          reads,
          docs,
          optional,
          choices,
          fields,
          Optional.empty(),
          Map.of(),
          Presentation.EMPTY,
          Map.of(),
          Set.of(),
          Optional.empty(),
          Optional.empty(),
          List.of(),
          Map.of(),
          ValueDeclarations.none());
    }
  }

  /// Captured presentation, separate from the shape used to bind, print and solve.
  public record Presentation(Map<String, MemberPresentation> members, List<JsonValue> groups) {
    public static final Presentation EMPTY = new Presentation(Map.of(), List.of());

    /// Presentation for the kernel's editable `cells` element.
    public static final Presentation CELLS =
        new Presentation(
            Map.of(
                "box",
                MemberPresentation.plain("Box", "Inclusive corners of the volume to fill."),
                "block",
                MemberPresentation.plain("Block", "Block that fills the volume."),
                "adopt",
                adoption(),
                "properties",
                MemberPresentation.plain(
                    "Properties",
                    "Block state, such as which way a door faces. A property left out keeps the"
                        + " block's default.")),
            List.of());

    /// Describes the single design word without changing the semantics of an absent adoption.
    private static MemberPresentation adoption() {
      var choice =
          new JsonObject(
              Map.of(
                  "word", new JsonString("in_place"),
                  "label", new JsonString("In place"),
                  "description", new JsonString("Adopt matching blocks without replacing them.")));
      return new MemberPresentation(
          new JsonObject(
              Map.of(
                  "label", new JsonString("Adoption"),
                  "description",
                      new JsonString(
                          "Whether to take ownership of matching blocks already in place."),
                  "choices", new JsonArray(List.of(choice)))),
          Map.of());
    }

    /// Copies the declarations and their ordered groups.
    public Presentation {
      members = Map.copyOf(members);
      groups = List.copyOf(groups);
    }

    /// The captured facts for a member, if the kind supplies any.
    public MemberPresentation member(String name) {
      return members.getOrDefault(name, MemberPresentation.EMPTY);
    }
  }

  /// Display facts of one member and any of its record fields.
  public record MemberPresentation(JsonObject facts, Map<String, JsonObject> fields) {
    public static final MemberPresentation EMPTY =
        new MemberPresentation(new JsonObject(Map.of()), Map.of());

    /// Copies the field facts.
    public MemberPresentation {
      fields = Map.copyOf(fields);
    }

    /// Captures plain labels and descriptions for kernel-authored declarations.
    public static MemberPresentation plain(String label, String description) {
      return new MemberPresentation(
          new JsonObject(
              Map.of("label", new JsonString(label), "description", new JsonString(description))),
          Map.of());
    }

    /// The presentation of one field within this member's records.
    public MemberPresentation field(String name) {
      JsonObject field = fields.get(name);
      return field == null ? EMPTY : new MemberPresentation(field, Map.of());
    }

    /// Plain display text for a named fact, if present.
    public Optional<String> text(String key) {
      return facts.members().get(key) instanceof JsonString text
          ? Optional.of(text.value())
          : Optional.empty();
    }
  }

  private static <T> Map<String, List<T>> copyLists(Map<String, List<T>> source) {
    var copy = new java.util.LinkedHashMap<String, List<T>>();
    source.forEach((key, values) -> copy.put(key, List.copyOf(values)));
    return copy;
  }

  /// A field of a member of type `RECORDS`.
  ///
  /// @param name the field's name
  /// @param type the type of the field's value
  /// @param optional whether a record may leave the field out
  /// @param choices the words of a field of type `CHOICE`, in the order declared, and none for a
  ///   field of another type
  public record Field(
      String name,
      String type,
      boolean optional,
      List<String> choices,
      Optional<LocalNames> names,
      NameRule rule,
      Optional<SocketFacts> socket) {
    /// Copies the choices.
    public Field {
      choices = List.copyOf(choices);
      Objects.requireNonNull(names, "names");
    }

    /// A field without a socket source.
    public Field(String name, String type, boolean optional, List<String> choices, Optional<LocalNames> names, NameRule rule) {
      this(name, type, optional, choices, names, rule, Optional.empty());
    }

    /// A field without an additional name requirement.
    public Field(
        String name,
        String type,
        boolean optional,
        List<String> choices,
        Optional<LocalNames> names) {
      this(name, type, optional, choices, names, NameRule.NONE);
    }

    /// A field that holds no local name.
    public Field(String name, String type, boolean optional, List<String> choices) {
      this(name, type, optional, choices, Optional.empty(), NameRule.NONE);
    }

    /// A field every record must hold, which holds no local name.
    public Field(String name, String type, List<String> choices) {
      this(name, type, false, choices);
    }
  }

  /// A present empty kind list requires any existing element. A nonempty aspect list requires a
  /// claim of at least one alternative. With neither, a reference stays unrestricted.
  public record NameRule(Optional<List<String>> kinds, boolean warn, List<Aspect.Id> aspects) {
    public static final NameRule NONE = new NameRule(Optional.empty(), false);

    /// Keep the original constructor for rules without aspect alternatives.
    public NameRule(Optional<List<String>> kinds, boolean warn) {
      this(kinds, warn, List.of());
    }

    /// Preserve declaration order and reject conflicting or duplicated requirements.
    public NameRule {
      kinds = kinds.map(List::copyOf);
      aspects = List.copyOf(aspects);
      if (!aspects.isEmpty()
          && (kinds.isPresent() || warn || Set.copyOf(aspects).size() != aspects.size())) {
        throw new IllegalArgumentException("invalid aspect requirement");
      }
    }

    /// Either form of target restriction also requires a supplied element to exist.
    public boolean requiresTarget() {
      return kinds.isPresent() || !aspects.isEmpty();
    }
  }

  /// What an element does with the name a member or a field of type `NAME` holds.
  public enum NameUse {
    /// The value defines the name in its scope.
    DEFINES,
    /// The value refers to a name the same element defines in the scope.
    REFERS,
    /// The value can match definitions in other elements and their kits.
    OPEN
  }

  /// The scope and use of a member or a field of type `NAME`, whose names are local to an element.
  public record LocalNames(String scope, NameUse use) {
    /// Requires both.
    public LocalNames {
      Objects.requireNonNull(scope, "scope");
      Objects.requireNonNull(use, "use");
    }
  }

  /// A feature a kind publishes and its type.
  public record Feature(String name, String type) {}

  /// What a kind's lowerer reads of the element one of its element members names.
  ///
  /// @param member the element member naming the publisher
  /// @param read what is read
  /// @param target the feature's or role's name, or the required solved member of a digest read
  public record KindRead(String member, ReadKind read, String target) {}

  /// What a read gives its reader.
  public enum ReadKind {
    /// A value the publisher's lowerer gave.
    FEATURE,
    /// The cells the publisher sets under a role.
    FACET,
    /// The cells composition awards the publisher under a role.
    COMPOSED_FACET,
    /// The digest of the publisher's members and files, which the editor shows in a kind's hover
    /// and explains a finding by.
    DIGEST
  }

  /// A component author's description of a kind and its members. The engine shows it as given and
  /// derives nothing from it.
  ///
  /// @param summary what an element of the kind is for
  /// @param members a description of each documented member, by name
  /// @param example a short design file block using the kind, when the author gives one
  public record KindDocs(String summary, Map<String, String> members, Optional<String> example) {
    /// Copies the member descriptions, keeping their order.
    public KindDocs {
      members = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(members));
    }
  }

  /// A finding and its effective standing, a downgrade included. Keep the original selection even
  /// when two refusals compare equal. A plan may have names of data files without their bytes.
  public record Diagnostic(
      Finding finding,
      Finding.Standing standing,
      Optional<StoredName> selection,
      List<String> dataPaths) {
    /// Retain only the paths observed by the operation.
    public Diagnostic {
      dataPaths = List.copyOf(dataPaths);
    }

    /// A finding with neither a stored selection nor a separate inventory of data paths.
    public Diagnostic(Finding finding, Finding.Standing standing) {
      this(finding, standing, Optional.empty(), List.of());
    }
  }

  /// Effective design bytes, retained independently of the caller and the filesystem.
  public static final class Source {
    private final byte[] bytes;

    /// Copies the effective bytes.
    public Source(byte[] bytes) {
      this.bytes = bytes.clone();
    }

    /// The effective bytes.
    public byte[] bytes() {
      return bytes.clone();
    }

    /// Compares retained bytes without copying either archive.
    public boolean sameBytes(Source other) {
      return Arrays.equals(bytes, other.bytes);
    }

    /// Compares the retained bytes with a fresh read.
    public boolean sameBytes(byte[] other) {
      return Arrays.equals(bytes, other);
    }
  }

  /// Inputs and elements of a successful binding, even when a later stage reports findings.
  ///
  /// @param design what every element plans to set, worked out when first asked for, and empty when
  ///   lowering did not complete
  public record Bound(
      List<Input> inputs,
      List<Element> elements,
      Optional<LazyDesign> design,
      List<Setting> settings,
      Optional<RegisteredLoad> registeredLoad,
      Optional<AuthoringCapture> authoring) {
    public Bound {
      inputs = List.copyOf(inputs);
      elements = List.copyOf(elements);
      settings = List.copyOf(settings);
    }

    /// A binding without captured authoring inputs.
    public Bound(
        List<Input> inputs,
        List<Element> elements,
        Optional<LazyDesign> design,
        List<Setting> settings,
        Optional<RegisteredLoad> registeredLoad) {
      this(inputs, elements, design, settings, registeredLoad, Optional.empty());
    }

    /// A binding without a captured registered load.
    public Bound(
        List<Input> inputs,
        List<Element> elements,
        Optional<LazyDesign> design,
        List<Setting> settings) {
      this(inputs, elements, design, settings, Optional.empty(), Optional.empty());
    }

    /// A binding with no captured settings.
    public Bound(List<Input> inputs, List<Element> elements, Optional<LazyDesign> design) {
      this(inputs, elements, design, List.of(), Optional.empty(), Optional.empty());
    }

    /// A binding whose elements were not lowered, so it has no design cells.
    public Bound(List<Input> inputs, List<Element> elements) {
      this(inputs, elements, Optional.empty(), List.of());
    }

    /// The retained recipe of a lowered design, when one was captured.
    public Optional<DesignRecipe> recipe() {
      return design.flatMap(LazyDesign::recipe);
    }
  }

  /// The files and element digests captured by the same binding as the editor's elements.
  public record AuthoringCapture(
      Map<String, Source> data,
      Map<String, Map<String, String>> files,
      Map<String, Source> own,
      Map<String, Source> named,
      Optional<SiteConstraints> constraints,
      Map<String, Source> texts) {
    /// Copies the maps of immutable sources. `texts` holds, for each element, the canonical JSON of
    /// the member texts its digests cover. Only the compile that produced the capture holds them:
    /// the checkpoint's stored form carries none, so a capture read from one has none.
    public AuthoringCapture {
      data = Map.copyOf(data);
      texts = Map.copyOf(texts);
      if (!texts.isEmpty() && !texts.keySet().equals(own.keySet())) {
        throw new IllegalArgumentException("authoring member texts do not match");
      }
      var copiedFiles = new java.util.LinkedHashMap<String, Map<String, String>>();
      files.forEach((name, members) -> copiedFiles.put(name, Map.copyOf(members)));
      files = Map.copyOf(copiedFiles);
      own = Map.copyOf(own);
      named = Map.copyOf(named);
      if (!files.keySet().equals(own.keySet()) || !own.keySet().equals(named.keySet())) {
        throw new IllegalArgumentException("authoring elements do not match");
      }
      Map<String, Source> capturedData = data;
      if (files.values().stream()
          .flatMap(members -> members.values().stream())
          .anyMatch(path -> !capturedData.containsKey(path))) {
        throw new IllegalArgumentException("authoring file was not captured");
      }
      if (own.values().stream().anyMatch(digest -> digest.bytes().length != 32)
          || named.values().stream().anyMatch(digest -> digest.bytes().length != 32)) {
        throw new IllegalArgumentException("authoring digest is not 32 bytes");
      }
    }

    /// An authoring capture without assembly constraints.
    public AuthoringCapture(
        Map<String, Source> data,
        Map<String, Map<String, String>> files,
        Map<String, Source> own,
        Map<String, Source> named) {
      this(data, files, own, named, Optional.empty(), Map.of());
    }

    /// An authoring capture that does not retain the texts its digests cover.
    public AuthoringCapture(
        Map<String, Source> data,
        Map<String, Map<String, String>> files,
        Map<String, Source> own,
        Map<String, Source> named,
        Optional<SiteConstraints> constraints) {
      this(data, files, own, named, constraints, Map.of());
    }
  }

  /// The assembly's bounds and named protections retained with an authoring capture.
  ///
  /// @param bounds the cells the assembly may write
  /// @param protections the box of every protection, by name
  /// @param world the selected snapshot, when the capture retains the selection
  /// @param registry the selected registry dump, when the capture retains the selection
  /// @param allows the elements each protection's `allows` names, by the protection's name, for
  ///   each protection that has the member
  public record SiteConstraints(
      Box bounds,
      Map<String, Box> protections,
      Optional<WorldSelection> world,
      Optional<RegistrySelection> registry,
      Map<String, Set<String>> allows) {
    /// Copies the protection boxes and the allowed names.
    public SiteConstraints {
      Objects.requireNonNull(bounds);
      protections = Map.copyOf(protections);
      var copies = new LinkedHashMap<String, Set<String>>();
      allows.forEach((name, elements) -> copies.put(name, Set.copyOf(elements)));
      allows = Map.copyOf(copies);
    }

    /// Every box in code point order, including those that let existing elements through.
    public SortedMap<String, Box> protectionsByName() {
      var ordered = new TreeMap<String, Box>(CodePointOrder.INSTANCE);
      ordered.putAll(protections);
      return Collections.unmodifiableSortedMap(ordered);
    }

    /// The boxes that would hold an element out, by protection name in code point order: those of
    /// every protection whose `allows` does not name it. Planning and a solve must agree on them,
    /// since a solver builds around what it is given.
    ///
    /// @param element the element's name
    public SortedMap<String, Box> against(String element) {
      var against = new TreeMap<String, Box>(CodePointOrder.INSTANCE);
      protections.forEach((name, box) -> {
        if (!allows.getOrDefault(name, Set.of()).contains(element)) {
          against.put(name, box);
        }
      });
      return Collections.unmodifiableSortedMap(against);
    }

    /// Site constraints whose protections let no element through.
    public SiteConstraints(
        Box bounds,
        Map<String, Box> protections,
        Optional<WorldSelection> world,
        Optional<RegistrySelection> registry) {
      this(bounds, protections, world, registry, Map.of());
    }

    /// Assembly constraints without a retained world selection.
    public SiteConstraints(Box bounds, Map<String, Box> protections) {
      this(bounds, protections, Optional.empty(), Optional.empty());
    }

    /// Site constraints without a retained registry selection.
    public SiteConstraints(
        Box bounds, Map<String, Box> protections, Optional<WorldSelection> world) {
      this(bounds, protections, world, Optional.empty(), Map.of());
    }
  }

  /// Whether a solve asked for the protections, which decides whether its context records them.
  public enum ProtectionsRead {
    /// The solver asked, so what it wrote may depend on the boxes it was given.
    ASKED,

    /// The solver never asked, so no protection can make what it wrote stale.
    NOT_ASKED
  }

  /// A selected checked registry dump, or an explicit absent selection.
  public sealed interface RegistrySelection
      permits RegistrySelection.Absent, RegistrySelection.Selected {
    /// No registry dump was selected.
    record Absent() implements RegistrySelection {}

    /// The selected stored file and its checked bytes.
    record Selected(String path, Source bytes) implements RegistrySelection {
      /// Requires the selected path and bytes.
      public Selected {
        Objects.requireNonNull(path);
        Objects.requireNonNull(bytes);
      }
    }
  }

  /// A selected stored snapshot and its checked tiles, or an explicit absent selection.
  public sealed interface WorldSelection permits WorldSelection.Absent, WorldSelection.Selected {
    /// No stored snapshot was selected.
    record Absent() implements WorldSelection {}

    /// The selected stored file and every checked tile, by path.
    record Selected(String path, Map<String, Source> files) implements WorldSelection {
      /// Copies the retained file map.
      public Selected {
        Objects.requireNonNull(path);
        files = Map.copyOf(files);
      }
    }
  }

  /// A locked library's file identities and exact checked descriptor.
  public record LibraryCapture(Map<String, String> manifest, Source descriptor) {
    /// Copies the file identities.
    public LibraryCapture {
      manifest = Map.copyOf(manifest);
    }
  }

  /// The exact registered component load and the components used by the world.
  public record RegisteredLoad(
      Map<String, String> fingerprints,
      List<String> uses,
      Optional<byte[]> lockBytes,
      Optional<Map<String, Source>> jars,
      Optional<Map<String, LibraryCapture>> libraries) {
    /// Copies and checks the captured load.
    public RegisteredLoad {
      fingerprints = Map.copyOf(fingerprints);
      uses = List.copyOf(uses);
      lockBytes = lockBytes.map(byte[]::clone);
      jars = jars.map(Map::copyOf);
      libraries = libraries.map(Map::copyOf);
      if (!fingerprints.keySet().containsAll(uses)
          || uses.stream().distinct().count() != uses.size()) {
        throw new IllegalArgumentException(
            "the world's uses must name distinct registered components");
      }
      fingerprints.forEach((id, fingerprint) -> {
        if (!Forms.COMPONENT_ID.matcher(id).matches()) {
          throw new IllegalArgumentException("invalid component id");
        }
        new Fingerprint(fingerprint);
      });
    }

    /// A load whose checked jar bytes were not retained.
    public RegisteredLoad(
        Map<String, String> fingerprints, List<String> uses, Optional<byte[]> lockBytes) {
      this(fingerprints, uses, lockBytes, Optional.empty(), Optional.empty());
    }

    /// A load whose checked library files were not retained.
    public RegisteredLoad(
        Map<String, String> fingerprints,
        List<String> uses,
        Optional<byte[]> lockBytes,
        Optional<Map<String, Source>> jars) {
      this(fingerprints, uses, lockBytes, jars, Optional.empty());
    }

    @Override
    public Optional<byte[]> lockBytes() {
      return lockBytes.map(byte[]::clone);
    }

    /// A checked registration can be reused only for the exact captured inputs, including the
    /// resolved paths of external archives and the contents of library descriptors.
    public boolean sameInputs(RegisteredLoad other) {
      return fingerprints.equals(other.fingerprints)
          && uses.equals(other.uses)
          && Arrays.equals(lockBytes.orElse(null), other.lockBytes.orElse(null))
          && jars.isPresent()
          && other.jars.isPresent()
          && sameArchives(jars.orElseThrow(), other.jars.orElseThrow())
          && libraries.isPresent()
          && other.libraries.isPresent()
          && sameLibraries(libraries.orElseThrow(), other.libraries.orElseThrow());
    }

    /// A path may identify a resolved external target.
    private static boolean sameArchives(Map<String, Source> left, Map<String, Source> right) {
      if (!left.keySet().equals(right.keySet())) return false;
      for (var entry : left.entrySet()) {
        var other = right.get(entry.getKey());
        if (other == null || !entry.getValue().sameBytes(other)) return false;
      }
      return true;
    }

    /// Library identity includes the descriptor bytes as well as each named file's identity.
    private static boolean sameLibraries(
        Map<String, LibraryCapture> left, Map<String, LibraryCapture> right) {
      if (!left.keySet().equals(right.keySet())) return false;
      for (var entry : left.entrySet()) {
        var library = entry.getValue();
        var other = right.get(entry.getKey());
        if (other == null
            || !library.manifest().equals(other.manifest())
            || !library.descriptor().sameBytes(other.descriptor())) return false;
      }
      return true;
    }
  }

  /// One input's kind, path and SHA-256 hex digest, or absence.
  public record Input(String kind, String path, Optional<String> digest) {}

  /// The state of a declared solved member in this binding, independent of source ranges.
  public enum SolveState {
    ABSENT,
    CURRENT,
    STALE,
    INVALID
  }

  /// A bound element's source range and its cells when lowering completed.
  public record Element(
      String name,
      String kind,
      String component,
      Place.Position start,
      Place.Position end,
      Place.Position nameStart,
      Place.Position nameEnd,
      Optional<Box> box,
      Optional<List<Cell>> cells,
      Map<String, Value> members,
      Map<String, SolveState> solved,
      Optional<SourceChain> origin) {
    public Element {
      cells = cells.map(List::copyOf);
      members = Map.copyOf(members);
      solved = Map.copyOf(solved);
    }

    /// An ordinary element with solved facts.
    public Element(
        String name,
        String kind,
        String component,
        Place.Position start,
        Place.Position end,
        Place.Position nameStart,
        Place.Position nameEnd,
        Optional<Box> box,
        Optional<List<Cell>> cells,
        Map<String, Value> members,
        Map<String, SolveState> solved) {
      this(
          name,
          kind,
          component,
          start,
          end,
          nameStart,
          nameEnd,
          box,
          cells,
          members,
          solved,
          Optional.empty());
    }

    /// A bound element without solved facts.
    public Element(
        String name,
        String kind,
        String component,
        Place.Position start,
        Place.Position end,
        Place.Position nameStart,
        Place.Position nameEnd,
        Optional<Box> box,
        Optional<List<Cell>> cells,
        Map<String, Value> members) {
      this(
          name,
          kind,
          component,
          start,
          end,
          nameStart,
          nameEnd,
          box,
          cells,
          members,
          Map.of(),
          Optional.empty());
    }

    /// An element with no captured members.
    public Element(
        String name,
        String kind,
        String component,
        Place.Position start,
        Place.Position end,
        Place.Position nameStart,
        Place.Position nameEnd,
        Optional<Box> box,
        Optional<List<Cell>> cells) {
      this(
          name,
          kind,
          component,
          start,
          end,
          nameStart,
          nameEnd,
          box,
          cells,
          Map.of(),
          Map.of(),
          Optional.empty());
    }
  }

  /// A bound value and its half-open source range in code points.
  public record Value(
      JsonValue value,
      Place.Position start,
      Place.Position end,
      List<RowSource> rowSources,
      Map<String, SourceChain> origins) {
    /// Paths are relative to the member. The empty path is the whole value.
    public Value {
      rowSources = List.copyOf(rowSources);
      origins = Map.copyOf(origins);
    }

    /// A written value with nested rows.
    public Value(JsonValue value, Place.Position start, Place.Position end, List<RowSource> rows) {
      this(value, start, end, rows, Map.of());
    }

    /// A value without expanded rows.
    public Value(JsonValue value, Place.Position start, Place.Position end) {
      this(value, start, end, List.of());
    }
  }

  /// A settings block and the values it explicitly holds.
  public record Setting(
      String group,
      String component,
      Place.Position start,
      Place.Position end,
      Map<String, Value> members) {
    public Setting {
      members = Map.copyOf(members);
    }
  }

  /// The inclusive bounds of an element's nonempty cell set.
  public record Box(long minX, long minY, long minZ, long maxX, long maxY, long maxZ) {}

  /// The action by which an element sets a cell.
  public enum Role {
    WRITE,
    CLEAR,
    ADOPT
  }

  /// A cell's coordinates, action and block id, absent for an adoption, and the name of the element
  /// written later in the same design file that takes the cell, when one does.
  public record Cell(
      long x, long y, long z, Role role, Optional<String> block, Optional<String> takenBy) {
    /// A cell no later element takes.
    public Cell(long x, long y, long z, Role role, Optional<String> block) {
      this(x, y, z, role, block, Optional.empty());
    }
  }
}
