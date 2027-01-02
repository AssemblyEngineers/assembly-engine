package org.assemblyengine.engine.registry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.ChoiceValue;
import org.assemblyengine.extension.api.MemberPresentation.DataFileValue;
import org.assemblyengine.extension.api.MemberPresentation.ElementValue;
import org.assemblyengine.extension.api.MemberPresentation.IntegerValue;
import org.assemblyengine.extension.api.MemberPresentation.NumberValue;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.TakeOutDeclaration;

/// The load gave no finding.
///
/// @param registrations each element kind each component registered, by name and then component id
///   in code point order
/// @param components the id of each component the lock locks, in code point order, which a site's
///   `uses` may name
/// @param families each family of each block pack, as a read gives them
/// @param conditions the terminal-seam and captured-support conditions the components declared, in
///   code point order of the component ids and then in the order each declared them
/// @param rules the rules the components registered, in code point order of the component ids, then
///   of the element kinds, then of the rule names
/// @param reports the report contributors the components registered, in code point order of the
///   component ids and then of the contributor names
/// @param roles the name of each role each component registered, by component id, for the
///   components that registered any, which an `owns` block may list
/// @param settings the group of settings each component that declared one registered, by component
///   id, which a `settings` block is named for
/// @param libraries the `uses` of each locked library by the path of its directory relative to the
///   site, `.ae/libraries/<digest>`, which governs its design files
/// @param lockBytes the bytes the load parsed, or empty when the lock was absent
/// @param jarBytes the exact bytes checked for each jar, by path
/// @param fingerprints the component fingerprints from the lock this load registered, when captured
/// @param takeOuts how the elements of each component that declared a take-out are taken out, by
///   component id
/// @param requires the components in each registered component's transitive closure
/// @param aspects the checked definitions, claims and direct requirements
/// @param sockets every checked opening, absent when registration facts are unavailable
public record Loaded(
    List<Registration> registrations,
    List<String> components,
    List<Family> families,
    Conditions conditions,
    List<Rules.Registered> rules,
    List<Reports.Registered> reports,
    Map<String, Set<String>> roles,
    Map<String, SettingsDeclaration> settings,
    Map<String, List<String>> libraries,
    Optional<byte[]> lockBytes,
    Map<String, byte[]> jarBytes,
    Optional<Map<String, Fingerprint>> fingerprints,
    Map<String, EditorResult.LibraryCapture> capturedLibraries,
    Map<String, TakeOutDeclaration> takeOuts,
    Map<String, List<String>> requires,
    Optional<EditorResult.Aspects> aspects,
    SocketFacts.Batch sockets) {
  /// Copies the registrations, the ids, the families, the rules, the contributors, the roles, the
  /// groups of settings, the libraries, the take-outs and the requirements.
  public Loaded {
    java.util.Objects.requireNonNull(aspects, "aspects");
    java.util.Objects.requireNonNull(sockets, "sockets");
    registrations = List.copyOf(registrations);
    components = List.copyOf(components);
    families = List.copyOf(families);
    rules = List.copyOf(rules);
    reports = List.copyOf(reports);
    roles = inCodePointOrder(roles);
    settings = inCodePointOrder(settings);
    libraries = inCodePointOrder(libraries);
    lockBytes = lockBytes.map(byte[]::clone);
    jarBytes = Collections.unmodifiableSortedMap(new TreeMap<>(copyBytes(jarBytes)));
    fingerprints = fingerprints.map(Loaded::inCodePointOrder);
    capturedLibraries = inCodePointOrder(capturedLibraries);
    takeOuts = inCodePointOrder(takeOuts);
    var closure = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    requires.forEach((id, ids) -> closure.put(id, List.copyOf(ids)));
    requires = Collections.unmodifiableMap(closure);
  }

  /// A load constructed before socket facts were retained.
  public Loaded(
      List<Registration> registrations,
      List<String> components,
      List<Family> families,
      Conditions conditions,
      List<Rules.Registered> rules,
      List<Reports.Registered> reports,
      Map<String, Set<String>> roles,
      Map<String, SettingsDeclaration> settings,
      Map<String, List<String>> libraries,
      Optional<byte[]> lockBytes,
      Map<String, byte[]> jarBytes,
      Optional<Map<String, Fingerprint>> fingerprints,
      Map<String, EditorResult.LibraryCapture> capturedLibraries,
      Map<String, TakeOutDeclaration> takeOuts,
      Map<String, List<String>> requires,
      Optional<EditorResult.Aspects> aspects) {
    this(
        registrations,
        components,
        families,
        conditions,
        rules,
        reports,
        roles,
        settings,
        libraries,
        lockBytes,
        jarBytes,
        fingerprints,
        capturedLibraries,
        takeOuts,
        requires,
        aspects,
        SocketFacts.Batch.UNAVAILABLE);
  }

  /// A load constructed without captured component fingerprints or take-outs.
  public Loaded(
      List<Registration> registrations,
      List<String> components,
      List<Family> families,
      Conditions conditions,
      List<Rules.Registered> rules,
      List<Reports.Registered> reports,
      Map<String, Set<String>> roles,
      Map<String, SettingsDeclaration> settings,
      Map<String, List<String>> libraries,
      Optional<byte[]> lockBytes,
      Map<String, byte[]> jarBytes) {
    this(
        registrations,
        components,
        families,
        conditions,
        rules,
        reports,
        roles,
        settings,
        libraries,
        lockBytes,
        jarBytes,
        Optional.empty(),
        Map.of(),
        Map.of(),
        Map.of(),
        Optional.empty(),
        SocketFacts.Batch.UNAVAILABLE);
  }

  @Override
  public Optional<byte[]> lockBytes() {
    return lockBytes.map(byte[]::clone);
  }

  @Override
  public Map<String, byte[]> jarBytes() {
    return Collections.unmodifiableSortedMap(new TreeMap<>(copyBytes(jarBytes)));
  }

  /// Copies the captured bytes in path order.
  private static SortedMap<String, byte[]> copyBytes(Map<String, byte[]> bytes) {
    var copy = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    bytes.forEach((path, value) -> copy.put(path, value.clone()));
    return Collections.unmodifiableSortedMap(copy);
  }

  private static <V> Map<String, V> inCodePointOrder(Map<String, V> map) {
    var copy = new TreeMap<String, V>(CodePointOrder.INSTANCE);
    copy.putAll(map);
    return Collections.unmodifiableSortedMap(copy);
  }

  /// The current calculations, keyed by the kind whose place they bound.
  public Map<ReferencePlace.Target, ReferencePlace> referencePlaces() {
    var places = new LinkedHashMap<ReferencePlace.Target, ReferencePlace>();
    for (var kind : registrations) {
      kind.referencePlace()
          .ifPresent(
              place -> places.put(new ReferencePlace.Target(kind.component(), kind.name()), place));
    }
    return Map.copyOf(places);
  }

  /// What binding knows of the load: each locked component, and the members and value types of each
  /// element kind it registered.
  public Kinds kinds() {
    var byComponent =
        new TreeMap<String, Map<String, Map<String, Kinds.Declared>>>(CodePointOrder.INSTANCE);
    components.forEach(id -> byComponent.put(id, new TreeMap<>(CodePointOrder.INSTANCE)));
    var blocks = new TreeMap<String, List<NestedBlock>>(CodePointOrder.INSTANCE);

    for (Registration registration : registrations) {
      if (!registration.nestedBlocks().isEmpty()) {
        blocks
            .computeIfAbsent(registration.component(), _ -> new ArrayList<>())
            .addAll(registration.nestedBlocks());
      }
      // The editor lists a kind's members in the order the kind declares them.
      var members = new LinkedHashMap<String, Kinds.Declared>();
      var presentation = registration.presentation().members();
      registration
          .members()
          .forEach(member -> members.put(member.name().text(), declared(member, presentation)));

      // A part element names its host and its slot beside the members its kind declares, which
      // the registry refuses a part kind for declaring itself.
      if (registration.isPartKind()) {
        members.put(Lowers.Parts.HOST, Kinds.Declared.required(Kinds.Type.ELEMENT));
        members.put(Lowers.Parts.SLOT, Kinds.Declared.required(Kinds.Type.SLOT));
      }

      ComponentRegistry.known(byComponent, registration.component())
          .put(registration.name(), members);
    }

    var groups = new TreeMap<String, Kinds.Group>(CodePointOrder.INSTANCE);
    settings.forEach((component, declaration) -> {
      var members = new LinkedHashMap<String, Kinds.Declared>();
      declaration
          .members()
          .forEach(member -> members.put(member.name().text(), declared(member, List.of())));
      groups.put(component, new Kinds.Group(declaration.group().text(), members));
    });

    return new Kinds(byComponent, roles, libraries, groups, libraryIds(), blocks, aspects);
  }

  /// The directory of each locked library by its id, from the lock this load parsed.
  private Map<String, String> libraryIds() {
    var ids = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    lockBytes
        .map(bytes -> Lock.inspect(bytes).result())
        .ifPresent(result -> {
          if (result instanceof Reading.Accepted<Lock>(var lock)) {
            lock.libraries()
                .forEach((id, fingerprint) ->
                    libraries.keySet().stream()
                        .filter(path -> path.endsWith("/" + fingerprint.digits()))
                        .findFirst()
                        .ifPresent(path -> ids.put(id, path)));
          }
        });
    return ids;
  }

  /// The element or file a kind's member stands for when a block leaves it out, as the member's
  /// presentation declares it. The other defaults are read where their members are.
  private static Optional<String> byDefault(
      List<MemberPresentation.Declaration> presentation, Member member) {
    return presentation.stream()
        .filter(declaration -> declaration.member().equals(member))
        .findFirst()
        .flatMap(declaration -> declaration.facts().defaultValue())
        .flatMap(value ->
            switch (value) {
              case ElementValue(var name) -> Optional.of(name.text());
              case DataFileValue(String file) -> Optional.of(file);
              case IntegerValue _, NumberValue _, ChoiceValue _ -> Optional.empty();
            });
  }

  /// A member as binding and the editor see it.
  private Kinds.Declared declared(
      Member member, List<MemberPresentation.Declaration> presentation) {
    return new Kinds.Declared(
        type(member),
        member.presence() == Member.Presence.OPTIONAL,
        words(member),
        member.fields().stream()
            .map(field ->
                new Kinds.Field(
                    field.name().text(),
                    type(field),
                    field.presence() == Member.Presence.OPTIONAL,
                    words(field),
                    field.names(),
                    rule(field),
                    field.choiceSocket().map(sockets::find)))
            .toList(),
        member.dataFileKind() == Member.DataFileKind.SOLVED,
        member.names(),
        member.dataFileKind() == Member.DataFileKind.KIT,
        byDefault(presentation, member),
        rule(member),
        member.choiceSocket().map(sockets::find));
  }

  private List<String> words(Member member) {
    return member.choiceSocket().map(sockets::find).map(SocketFacts::words).orElseGet(member::choices);
  }

  /// Keep the target requirements and warning policy together for binding and editor queries.
  private static org.assemblyengine.engine.editor.EditorResult.NameRule rule(Member member) {
    return new org.assemblyengine.engine.editor.EditorResult.NameRule(
        member.elementKinds().map(kinds -> kinds.stream().map(name -> name.text()).toList()),
        member.warnOnUnmatchedName(),
        member.requiredAspects());
  }

  /// The type of a member's value as binding and the editor name it.
  private static Kinds.Type type(Member member) {
    return switch (member.type()) {
      case BOX -> Kinds.Type.BOX;
      case INTEGER -> Kinds.Type.INTEGER;
      case RESOURCE_ID -> Kinds.Type.RESOURCE_ID;
      case ELEMENT -> Kinds.Type.ELEMENT;
      case DATA_FILE -> Kinds.Type.DATA_FILE;
      case POSITIONS -> Kinds.Type.POSITIONS;
      case CHOICE -> Kinds.Type.CHOICE;
      case RECORDS -> Kinds.Type.RECORDS;
      case NUMBER -> Kinds.Type.NUMBER;
      case ELEMENTS -> Kinds.Type.ELEMENTS;
      case INTEGERS -> Kinds.Type.INTEGERS;
      case NAME -> Kinds.Type.NAME;
    };
  }
}
