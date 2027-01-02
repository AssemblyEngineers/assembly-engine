package org.assemblyengine.engine.registry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.language.BuiltIn;
import org.assemblyengine.engine.schema.PeerPlaceShape;
import org.assemblyengine.engine.solve.Sockets;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.FinishedRuleDeclaration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ReportDeclaration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.SeamCondition;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.Socket;
import org.assemblyengine.extension.api.SupportCondition;
import org.assemblyengine.extension.api.TakeOutDeclaration;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.Side;
import org.jspecify.annotations.Nullable;

/// The [Registry] one component registers into during its one call to `register`, in the step of a
/// load that runs component code. It keeps what it accepts and the cause of each registration it
/// refuses, and refuses every call once that `register` returns, so a component that keeps it
/// cannot register after the load has reported.
///
/// A registration breaks at most one rule as the recorder sees it: the first, in the order each
/// method checks them, so a kind named `site` that also repeats a member is refused only as a
/// kernel name. Refusals of one cause and one kind are one refusal, however often they repeat.
final class Recorder implements Registry {
  /// The kernel block types, which no element kind may be named after.
  static final Set<String> KERNEL = Set.copyOf(BuiltIn.types());

  // The words of a choice are names of the language.
  private static final Pattern CHOICE_VALUE = Pattern.compile("[a-z][a-z0-9_]*");

  /// What a field of a records member may be: the types a design writes as one token or a box, and
  /// whether the field may be optional. An element kind's fields may be optional and hold a number
  /// or an element's name, and a group of settings' fields may not.
  ///
  /// @param types the types a field may have, none of them a list, a record or a file
  /// @param optionalAllowed whether a field may be left out of a record
  private record FieldRules(Set<Member.Type> types, boolean optionalAllowed) {}

  private static final FieldRules KIND_FIELDS =
      new FieldRules(
          Set.of(
              Member.Type.BOX,
              Member.Type.INTEGER,
              Member.Type.NUMBER,
              Member.Type.RESOURCE_ID,
              Member.Type.CHOICE,
              Member.Type.ELEMENT,
              Member.Type.NAME),
          true);
  private static final FieldRules SETTING_FIELDS =
      new FieldRules(
          Set.of(Member.Type.BOX, Member.Type.INTEGER, Member.Type.RESOURCE_ID, Member.Type.CHOICE),
          false);

  /// An element kind the registry accepted: the members its elements hold, the features they
  /// publish, the reads its lowerer makes, and what lowers its elements.
  ///
  /// @param members the members, in the order the component gave them
  /// @param features the features, in the order the component gave them
  /// @param reads the reads, in the order the component gave them
  /// @param lowers the lowerer, or a part kind's part lowerer
  /// @param place the conservative bound for nearby peer questions, if given
  record Kind(
      List<Member> members,
      List<Member> features,
      List<Read> reads,
      Lowers lowers,
      MemberPresentation.Kind presentation,
      Optional<PeerPlace> place,
      Optional<ReferencePlace> referencePlace,
      List<Aspect.Id> aspects,
      ValueDeclarations values) {}

  /// A registration the recorder refused: the code, the cause, and the name of the element kind or
  /// the group of settings it is for, which the finding names.
  ///
  /// @param code the code of the finding
  /// @param cause why it was refused
  /// @param kind the element kind's name, or the group's
  record Refusal(Code code, Cause cause, String kind) {
    static final Comparator<Refusal> ORDER =
        Comparator.comparing((Refusal refusal) -> refusal.code().text(), CodePointOrder.INSTANCE)
            .thenComparing((Refusal refusal) -> refusal.cause().text(), CodePointOrder.INSTANCE)
            .thenComparing(Refusal::kind, CodePointOrder.INSTANCE);

    /// The refusal of an element kind or another registration: the shape of a member or a feature
    /// is `AE8014`, a feature of type `NUMBER` is `AE8015`, and any other is `AE8008`.
    Refusal(Cause cause, String kind) {
      this(codeOfKind(cause), cause, kind);
    }

    /// The refusal of a group of settings: its own rules are `AE8016` and the shape of a member is
    /// `AE8014`.
    static Refusal ofGroup(Cause cause, String group) {
      return new Refusal(
          Code.SETTINGS_REGISTRATION.causes().contains(cause)
              ? Code.SETTINGS_REGISTRATION
              : Code.MEMBER_SHAPE,
          cause,
          group);
    }

    /// The code of the finding for the cause of an element kind or another registration.
    private static Code codeOfKind(Cause cause) {
      if (Code.NUMBER_REGISTRATION.causes().contains(cause)) {
        return Code.NUMBER_REGISTRATION;
      }
      return Code.MEMBER_SHAPE.causes().contains(cause) ? Code.MEMBER_SHAPE : Code.REGISTRATION;
    }
  }

  private final String component;
  private final String segment;
  private final Sockets sockets;
  private boolean usesSockets;
  private boolean socketChoices;
  // Kind presentation waits until registration ends so it sees the final settings group.
  private final SortedMap<String, Kind> accepted = new TreeMap<>(CodePointOrder.INSTANCE);

  // Whether the first registration of each kind name was an `elementKind`, whatever its refusal:
  // a later kind of that name is a duplicate, and a rule or a contributor is for an element kind
  // only when this says so.
  private final SortedMap<String, Boolean> registered = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedSet<Refusal> refused = new TreeSet<>(Refusal.ORDER);
  private final SortedMap<String, Role> roles = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedSet<String> repeatedRoles = new TreeSet<>(CodePointOrder.INSTANCE);
  private final List<Seam> seams = new ArrayList<>();
  private final List<Support> supports = new ArrayList<>();
  private final List<NestedBlock> nestedBlocks = new ArrayList<>();
  private final List<Aspect> aspects = new ArrayList<>();
  private final SortedMap<String, SortedMap<String, Declared>> rules =
      new TreeMap<>(CodePointOrder.INSTANCE);

  // By name alone, since the name is the last part of the contributor's file, which the
  // component's id begins.
  private final SortedMap<String, Contributor> contributors =
      new TreeMap<>(CodePointOrder.INSTANCE);
  private boolean closed;

  // Whether the component made a `settings` call, whatever its refusal: a later call is a duplicate
  // group.
  private boolean grouped;
  private @Nullable SettingsDeclaration group;

  // The take-out waits until registration ends, so it may come before what it names. The choices
  // are those of every kind the component declared, a refused one among them, since its own
  // finding says what is wrong with it.
  private @Nullable TakeOutDeclaration takeOut;
  private final Set<Choice> choices = new LinkedHashSet<>();

  /// A value a member of a kind can be given.
  private record Choice(String member, String value) {}

  /// A recorder for the component whose id ends in the segment, which names its roles.
  Recorder(String segment) {
    this(segment, new Sockets());
  }

  Recorder(String component, Sockets sockets) {
    this.component = component;
    this.segment = ComponentArchives.segment(component);
    this.sockets = sockets;
  }

  @Override
  public <T> Offers<T> socket(Socket<T> socket) {
    open();
    Objects.requireNonNull(socket, "a socket is null");
    usesSockets = true;
    return sockets.open(component, socket);
  }

  @Override
  public <T> void offer(Socket<T> socket, Name word, T implementation) {
    open();
    Objects.requireNonNull(socket, "a socket is null");
    Objects.requireNonNull(word, "an offer needs a word");
    Objects.requireNonNull(implementation, "an offer needs an implementation");
    usesSockets = true;
    sockets.offer(component, socket, word, implementation);
  }

  boolean usesSockets() {
    return usesSockets;
  }

  /// Registers an element kind, or refuses it for the first rule it breaks. After the name,
  /// duplicate member and duplicate feature checks, it refuses `ELEMENT` and `POSITIONS` features,
  /// invalid and repeated reads, member and feature shape violations, and finally `NUMBER` and
  /// `DATA_FILE` features, in that order. The data file check follows feature presence so an
  /// optional solved feature still gives `optional_feature`.
  ///
  /// A data-only kind has no lowerer to publish a feature or make a read, so it is checked and kept
  /// as a kind of its members alone.
  @Override
  public void elementKind(ElementKind kind) {
    open();
    register(kind, null, null);
  }

  /// Applies the same registration checks and then validates the declared place.
  @Override
  public void elementKind(ElementKind kind, PeerPlace place) {
    open();
    register(kind, Objects.requireNonNull(place, "a peer place is null"), null);
  }

  /// Reference paths can name kinds registered later or by another component.
  @Override
  public void elementKindWithReferencePlace(ElementKind kind, ReferencePlace place) {
    open();
    register(kind, null, Objects.requireNonNull(place, "a reference place is null"));
  }

  /// An ordinary kind and one with a place share the same namespace and refusal order.
  private void register(
      ElementKind kind, @Nullable PeerPlace bound, @Nullable ReferencePlace reference) {
    Objects.requireNonNull(kind, "an element kind is null");
    var place = Optional.ofNullable(bound);
    String name = kind.name().text();
    List<Member> features = kind.dataOnly() ? List.of() : kind.features();
    List<Read> reads = kind.dataOnly() ? List.of() : kind.reads();
    Optional<Cause> cause =
        named(name)
            .or(() -> repeated(kind.members(), Cause.DUPLICATE_MEMBER))
            .or(() -> repeated(features, Cause.DUPLICATE_FEATURE))
            .or(() -> elementFeature(features))
            .or(() -> positionsFeature(features))
            .or(() -> strayRead(kind.members(), reads))
            .or(() -> repeatedRead(reads))
            .or(() -> memberShape(kind.members(), features, KIND_FIELDS))
            .or(() -> numberFeature(features))
            .or(() -> dataFileFeature(features))
            .or(() -> valueShape(kind))
            .or(() ->
                place
                    .filter(value -> !PeerPlaceShape.fits(value, kind.members()))
                    .map(_ -> Cause.INVALID_PEER_PLACE));
    declared(kind.members());
    registered.putIfAbsent(name, true);
    if (cause.isPresent()) {
      refused.add(new Refusal(cause.orElseThrow(), name));
      return;
    }

    Lowers lowers =
        kind.dataOnly()
            ? new Lowers.DataOnly()
            : new Lowers.Forms(kind.lowerer(), kind.requiresEmptyForms());
    accepted.put(
        name,
        new Kind(
            kind.members(),
            features,
            reads,
            lowers,
            kind.presentation(),
            place,
            Optional.ofNullable(reference),
            kind.aspects(),
            kind.values()));
  }

  /// Publications belong to solved files. Values-only access belongs to a direct reference.
  private static Optional<Cause> valueShape(ElementKind kind) {
    for (var publication : kind.values().publications()) {
      if (!kind.members().contains(Member.solvedDataFile(publication.member()))) {
        return Optional.of(Cause.INVALID_VALUE_DECLARATION);
      }
    }
    for (var member : kind.values().valuesOnly()) {
      if (kind.reads().stream()
          .anyMatch(read -> read instanceof Read.OfDigest && read.member().equals(member))) {
        return Optional.of(Cause.INVALID_VALUE_DECLARATION);
      }
      if (kind.members().stream()
          .noneMatch(m ->
              m.name().equals(member)
                  && (m.type() == Member.Type.ELEMENT || m.type() == Member.Type.ELEMENTS))) {
        return Optional.of(Cause.INVALID_VALUE_DECLARATION);
      }
    }
    return Optional.empty();
  }

  /// Registers a part kind, or refuses it for the first rule it breaks: a kernel name, a name
  /// registered before as either kind, two members alike, or a member named `on` or `slot`, which
  /// every part element holds beside its kind's members.
  @Override
  public void partKind(PartKind kind) {
    open();
    Objects.requireNonNull(kind, "a part kind is null");
    String name = kind.name().text();
    Optional<Cause> cause =
        named(name)
            .or(() -> repeated(kind.members(), Cause.DUPLICATE_MEMBER))
            .or(() -> reservedMember(kind.members()))
            .or(() -> memberShape(kind.members(), List.of(), KIND_FIELDS));
    declared(kind.members());
    registered.putIfAbsent(name, false);
    if (cause.isPresent()) {
      refused.add(new Refusal(cause.orElseThrow(), name));
      return;
    }

    accepted.put(
        name,
        new Kind(
            kind.members(),
            List.of(),
            List.of(),
            new Lowers.Parts(kind.lowerer()),
            kind.presentation(),
            Optional.empty(),
            Optional.empty(),
            List.of(),
            ValueDeclarations.none()));
  }

  /// Keeps the choices of a kind's members, which a take-out names one of.
  private void declared(List<Member> members) {
    socketChoices |= members.stream().anyMatch(Recorder::usesSocket);
    members.stream()
        .filter(member -> member.type() == Member.Type.CHOICE)
        .forEach(member ->
            member
                .choices()
                .forEach(value -> choices.add(new Choice(member.name().text(), value))));
  }

  private static boolean usesSocket(Member member) {
    return member.choiceSocket().isPresent() || member.fields().stream().anyMatch(Recorder::usesSocket);
  }

  boolean usesSocketChoices() {
    return socketChoices;
  }

  /// The refusal a kind's name alone gives: a kernel block type, or a name this component
  /// registered before, whatever that registration's refusal.
  private Optional<Cause> named(String name) {
    if (KERNEL.contains(name)) {
      return Optional.of(Cause.KERNEL_NAME);
    }
    if (registered.containsKey(name)) {
      return Optional.of(Cause.DUPLICATE);
    }
    return Optional.empty();
  }

  /// The cause given when two members of a list share a name.
  private static Optional<Cause> repeated(List<Member> members, Cause cause) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Member member : members) {
      if (!names.add(member.name().text())) {
        return Optional.of(cause);
      }
    }
    return Optional.empty();
  }

  /// A feature of type `ELEMENT`, whose value would be an element's name.
  private static Optional<Cause> elementFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.ELEMENT)
        ? Optional.of(Cause.ELEMENT_FEATURE)
        : Optional.empty();
  }

  private static Optional<Cause> positionsFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.POSITIONS)
        ? Optional.of(Cause.POSITIONS_FEATURE)
        : Optional.empty();
  }

  /// A read through a member that is not one of the kind's members of type `ELEMENT` or `ELEMENTS`,
  /// required or optional.
  private static Optional<Cause> strayRead(List<Member> members, List<Read> reads) {
    return reads.stream()
            .anyMatch(read ->
                members.stream()
                    .noneMatch(member ->
                        member.name().equals(read.member())
                            && (member.type() == Member.Type.ELEMENT
                                || member.type() == Member.Type.ELEMENTS)))
        ? Optional.of(Cause.NOT_ELEMENT_MEMBER)
        : Optional.empty();
  }

  /// The first rule about the shape of a member or a feature that a kind breaks, in the order of
  /// the rules: a feature that is a choice, records, an element list, an integer list, a local name
  /// or optional, then a choice, of a member or of a field, with no value, a value twice, or a
  /// value that is no name, then a records member with no field, a disallowed field type, an
  /// optional field where only required fields are allowed, or two fields alike, and last a local
  /// name that refers to a scope nothing defines.
  private static Optional<Cause> memberShape(
      List<Member> members, List<Member> features, FieldRules rules) {
    var records = members.stream().filter(member -> member.type() == Member.Type.RECORDS).toList();
    var choices =
        Stream.concat(members.stream(), records.stream().flatMap(rows -> rows.fields().stream()))
            .filter(member -> member.type() == Member.Type.CHOICE && member.choiceSocket().isEmpty())
            .toList();
    return choiceFeature(features)
        .or(() -> recordsFeature(features))
        .or(() -> elementsFeature(features))
        .or(() -> integersFeature(features))
        .or(() -> nameFeature(features))
        .or(() -> optionalFeature(features))
        .or(() -> choiceValues(choices, List::isEmpty, Cause.EMPTY_CHOICE))
        .or(() ->
            choiceValues(
                choices,
                values -> Set.copyOf(values).size() != values.size(),
                Cause.DUPLICATE_CHOICE))
        .or(() ->
            choiceValues(
                choices,
                values -> !values.stream().allMatch(value -> CHOICE_VALUE.matcher(value).matches()),
                Cause.MALFORMED_CHOICE))
        .or(() -> recordFields(records, List::isEmpty, Cause.EMPTY_RECORD))
        .or(() ->
            recordFields(
                records,
                fields -> fields.stream().anyMatch(field -> !rules.types().contains(field.type())),
                Cause.FIELD_TYPE))
        .or(() ->
            recordFields(
                records,
                fields ->
                    !rules.optionalAllowed()
                        && fields.stream()
                            .anyMatch(field -> field.presence() == Member.Presence.OPTIONAL),
                Cause.OPTIONAL_FIELD))
        .or(() ->
            recordFields(
                records,
                fields -> repeated(fields, Cause.DUPLICATE_FIELD).isPresent(),
                Cause.DUPLICATE_FIELD))
        .or(() -> undefinedScope(members, records));
  }

  /// A member or a field that refers to a local name of a scope that no member or field of the kind
  /// defines, so that no element of the kind could bind it.
  private static Optional<Cause> undefinedScope(List<Member> members, List<Member> records) {
    var names =
        Stream.concat(members.stream(), records.stream().flatMap(rows -> rows.fields().stream()))
            .flatMap(member -> member.names().stream())
            .toList();
    var defined =
        names.stream()
            .filter(local -> local.use() == Member.LocalNames.Use.DEFINES)
            .map(Member.LocalNames::scope)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    return names.stream()
            .anyMatch(local ->
                local.use() == Member.LocalNames.Use.REFERS && !defined.contains(local.scope()))
        ? Optional.of(Cause.UNDEFINED_SCOPE)
        : Optional.empty();
  }

  /// A feature of type `CHOICE`, whose value would be one of a design's words.
  private static Optional<Cause> choiceFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.CHOICE)
        ? Optional.of(Cause.CHOICE_FEATURE)
        : Optional.empty();
  }

  /// A feature of type `RECORDS`, whose value would be a list of a design's records.
  private static Optional<Cause> recordsFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.RECORDS)
        ? Optional.of(Cause.RECORDS_FEATURE)
        : Optional.empty();
  }

  /// A feature of type `ELEMENTS`, whose value would be a list of a design's element names.
  private static Optional<Cause> elementsFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.ELEMENTS)
        ? Optional.of(Cause.ELEMENTS_FEATURE)
        : Optional.empty();
  }

  /// A feature of type `INTEGERS`, whose value would be a list of a design's integers.
  private static Optional<Cause> integersFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.INTEGERS)
        ? Optional.of(Cause.INTEGERS_FEATURE)
        : Optional.empty();
  }

  /// A feature of type `NAME`, whose value would be a word local to one element's design.
  private static Optional<Cause> nameFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.NAME)
        ? Optional.of(Cause.NAME_FEATURE)
        : Optional.empty();
  }

  /// The cause given when the fields of any records member break the rule.
  private static Optional<Cause> recordFields(
      List<Member> records, Predicate<List<Member>> breaks, Cause cause) {
    return records.stream().anyMatch(rows -> breaks.test(rows.fields()))
        ? Optional.of(cause)
        : Optional.empty();
  }

  /// A feature of type `NUMBER`, which no element hands to another.
  private static Optional<Cause> numberFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.NUMBER)
        ? Optional.of(Cause.NUMBER_FEATURE)
        : Optional.empty();
  }

  /// A data file supplies captured bytes to its own lowerer. No feature value can carry them.
  private static Optional<Cause> dataFileFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.type() == Member.Type.DATA_FILE)
        ? Optional.of(Cause.DATA_FILE_FEATURE)
        : Optional.empty();
  }

  /// A feature a lowerer need not give.
  private static Optional<Cause> optionalFeature(List<Member> features) {
    return features.stream().anyMatch(feature -> feature.presence() == Member.Presence.OPTIONAL)
        ? Optional.of(Cause.OPTIONAL_FEATURE)
        : Optional.empty();
  }

  /// The cause given when the values of any choice break the rule.
  private static Optional<Cause> choiceValues(
      List<Member> choices, Predicate<List<String>> breaks, Cause cause) {
    return choices.stream().anyMatch(choice -> breaks.test(choice.choices()))
        ? Optional.of(cause)
        : Optional.empty();
  }

  /// Two reads that are equal.
  private static Optional<Cause> repeatedRead(List<Read> reads) {
    // A digest read and its marked form still declare the same edge.
    var distinct =
        reads.stream()
            .map(read ->
                read instanceof Read.OfDigest digest ? new Read.OfDigest(digest.member()) : read)
            .distinct()
            .count();
    return distinct == reads.size() ? Optional.empty() : Optional.of(Cause.DUPLICATE_READ);
  }

  /// A member of a part kind named `on` or `slot`.
  private static Optional<Cause> reservedMember(List<Member> members) {
    return members.stream()
            .map(member -> member.name().text())
            .anyMatch(name -> name.equals(Lowers.Parts.HOST) || name.equals(Lowers.Parts.SLOT))
        ? Optional.of(Cause.RESERVED_MEMBER)
        : Optional.empty();
  }

  /// Registers a role named after the component's last id segment, refusing a name this component
  /// declared before, whatever its class and scope. A refused role is still given, since a load
  /// that refuses one gives no registration and so lowers nothing.
  @Override
  public Role role(RoleDeclaration declaration) {
    open();
    Objects.requireNonNull(declaration, "a role is null");
    String name = declaration.name().text();
    var role =
        new Role(
            new RoleName(segment + ":" + name),
            declaration.spatialClass(),
            declaration.scope(),
            declaration.runningWater());
    if (roles.putIfAbsent(name, role) != null) {
      repeatedRoles.add(name);
    }
    return role;
  }

  /// Declares a terminal-seam condition, refusing one with no kind and no block, which no seam cell
  /// could meet.
  @Override
  public void seamCondition(SeamCondition condition) {
    open();
    Objects.requireNonNull(condition, "a seam condition is null");
    String kind = condition.kind().text();
    if (condition.kinds().isEmpty() && condition.blocks().isEmpty()) {
      refused.add(new Refusal(Cause.EMPTY_SEAM, kind));
      return;
    }
    if (!condition.blocks().stream().allMatch(ScalarText::isWhole)) {
      refused.add(new Refusal(Cause.MALFORMED_BLOCK, kind));
      return;
    }

    seams.add(
        new Seam(
            kind,
            condition.kinds().stream().map(owner -> owner.text()).toList(),
            condition.blocks()));
  }

  /// Declares a captured-support condition, refusing one with no block whose sturdy face does not
  /// meet it, which no neighbor could meet.
  @Override
  public void supportCondition(SupportCondition condition) {
    open();
    Objects.requireNonNull(condition, "a support condition is null");
    String kind = condition.kind().text();
    boolean sturdy = condition.sturdyFace() == SupportCondition.SturdyFace.MEETS;
    if (condition.blocks().isEmpty() && !sturdy) {
      refused.add(new Refusal(Cause.EMPTY_SUPPORT, kind));
      return;
    }
    if (!condition.blocks().stream().allMatch(ScalarText::isWhole)) {
      refused.add(new Refusal(Cause.MALFORMED_BLOCK, kind));
      return;
    }

    supports.add(
        new Support(
            kind, condition.role().name().text(), condition.side(), condition.blocks(), sturdy));
  }

  /// Registers a rule, refusing one for a name whose first registration by this component, before
  /// the call, was not an element kind's, and one whose name the kind already has a rule of.
  @Override
  public void rule(RuleDeclaration declaration) {
    open();
    Objects.requireNonNull(declaration, "a rule is null");
    registerRule(
        new Declared(
            declaration.kind().text(),
            declaration.name().text(),
            declaration.margin(),
            declaration.rule()));
  }

  @Override
  public void finishedRule(FinishedRuleDeclaration declaration) {
    open();
    Objects.requireNonNull(declaration, "a finished rule is null");
    registerRule(
        new Declared(
            declaration.kind().text(),
            declaration.name().text(),
            declaration.height(),
            declaration.rule(),
            true));
  }

  /// Both sorts of rule share one name space and one call order.
  private void registerRule(Declared declaration) {
    String kind = declaration.kind();
    if (!registered.getOrDefault(kind, false)) {
      refused.add(new Refusal(Cause.UNKNOWN_KIND, kind));
      return;
    }

    var byName = rules.computeIfAbsent(kind, _ -> new TreeMap<>(CodePointOrder.INSTANCE));
    if (byName.putIfAbsent(declaration.name(), declaration) != null) {
      refused.add(new Refusal(Cause.DUPLICATE_RULE, kind));
    }
  }

  /// A rule as the component declared it.
  ///
  /// @param kind the element kind's name
  /// @param name the rule's name among the rules of the kind
  /// @param margin the face steps or upward distance from the cells of an element
  /// @param rule what checks each element of the kind
  /// @param finished whether this is a finished-plan check
  record Declared(String kind, String name, int margin, Rule rule, boolean finished) {
    Declared(String kind, String name, int margin, Rule rule) {
      this(kind, name, margin, rule, false);
    }
  }

  /// The rules this component declared, by element kind and then by name, each in code point order.
  List<Declared> rules() {
    var declared = new ArrayList<Declared>();
    rules.values().forEach(byName -> declared.addAll(byName.values()));
    return Collections.unmodifiableList(declared);
  }

  /// Registers a report contributor, refusing one for a name whose first registration by this
  /// component, before the call, was not an element kind's, and one whose name the component
  /// already gave a contributor, for whatever kind.
  @Override
  public void report(ReportDeclaration declaration) {
    open();
    Objects.requireNonNull(declaration, "a report contributor is null");
    String kind = declaration.kind().text();
    String name = declaration.name().text();
    if (!registered.getOrDefault(kind, false)) {
      refused.add(new Refusal(Cause.UNKNOWN_KIND, kind));
      return;
    }

    if (contributors.putIfAbsent(name, new Contributor(kind, name, declaration.contributor()))
        != null) {
      refused.add(new Refusal(Cause.DUPLICATE_REPORT, kind));
    }
  }

  /// Registers the component's group of settings, or refuses it for the first rule it breaks: a
  /// group registered before by this component whatever that group's refusal, two settings alike, a
  /// setting that names a data file, an element or a local name, or a rule of the member shapes,
  /// which is the one a choice, a records member or a field of one breaks first.
  @Override
  public void settings(SettingsDeclaration declaration) {
    open();
    Objects.requireNonNull(declaration, "a group of settings is null");
    String name = declaration.group().text();
    List<Member> members = declaration.members();
    Optional<Cause> cause =
        duplicateGroup()
            .or(() -> repeated(members, Cause.DUPLICATE_MEMBER))
            .or(() ->
                settingOfType(members, Cause.DATA_FILE_SETTING, Set.of(Member.Type.DATA_FILE)))
            .or(() ->
                settingOfType(
                    members,
                    Cause.ELEMENT_SETTING,
                    Set.of(Member.Type.ELEMENT, Member.Type.ELEMENTS)))
            .or(() -> settingOfType(members, Cause.NAME_SETTING, Set.of(Member.Type.NAME)))
            .or(() -> memberShape(members, List.of(), SETTING_FIELDS));
    boolean first = !grouped;
    grouped = true;
    if (cause.isPresent()) {
      refused.add(Refusal.ofGroup(cause.get(), name));
    } else if (first) {
      if (members.stream().anyMatch(Recorder::usesSocket)) {
        socketChoices = true;
        group = declaration;
        return;
      }
      var invalid = PresentationChecks.settings(members, declaration.presentation());
      if (invalid.isPresent()) {
        var reason = invalid.orElseThrow();
        refused.add(Refusal.ofGroup(reason.cause(), name + "." + reason.subject()));
      } else {
        group = declaration;
      }
    }
  }

  /// The cause given when this component registered a group of settings before.
  private Optional<Cause> duplicateGroup() {
    return grouped ? Optional.of(Cause.DUPLICATE_GROUP) : Optional.empty();
  }

  /// The cause given when a setting is of one of the types, which a group cannot hold.
  private static Optional<Cause> settingOfType(
      List<Member> members, Cause cause, Set<Member.Type> types) {
    return members.stream().anyMatch(member -> types.contains(member.type()))
        ? Optional.of(cause)
        : Optional.empty();
  }

  /// Declares how the component's elements are taken out, refusing a second declaration at once.
  /// The first is checked when `register` returns.
  @Override
  public void takeOut(TakeOutDeclaration declaration) {
    open();
    Objects.requireNonNull(declaration, "a take-out is null");
    if (takeOut != null) {
      refused.add(new Refusal(Cause.DUPLICATE_TAKE_OUT, declaration.member().text()));
      return;
    }

    takeOut = declaration;
  }

  /// Refuses the take-out for the first rule it breaks: it lists no role, or one twice, or one the
  /// component did not register, or no kind declares its member as a choice with its value.
  private void checkTakeOut() {
    TakeOutDeclaration declared = takeOut;
    if (declared == null) return;

    List<Role> listed = declared.roles();
    Cause cause;
    if (listed.isEmpty()) {
      cause = Cause.EMPTY_TAKE_OUT;
    } else if (Set.copyOf(listed).size() < listed.size()) {
      cause = Cause.DUPLICATE_TAKE_OUT_ROLE;
    } else if (!roles.values().containsAll(listed)) {
      cause = Cause.UNKNOWN_TAKE_OUT_ROLE;
    } else if (!choices.contains(new Choice(declared.member().text(), declared.value()))) {
      cause = Cause.UNKNOWN_TAKE_OUT_MEMBER;
    } else {
      return;
    }

    refused.add(new Refusal(cause, declared.member().text()));
  }

  /// The take-out this component declared, when it declared one.
  Optional<TakeOutDeclaration> declaredTakeOut() {
    return Optional.ofNullable(takeOut);
  }

  /// A report contributor as the component declared it.
  ///
  /// @param kind the element kind's name
  /// @param name the contributor's name, which names its file
  /// @param contributor what reports on each element of the kind
  record Contributor(String kind, String name, ReportContributor contributor) {}

  /// The report contributors this component declared, by name in code point order.
  List<Contributor> contributors() {
    return List.copyOf(contributors.values());
  }

  /// A terminal-seam condition as the component declared it.
  ///
  /// @param kind the element kind's name
  /// @param kinds the names of the element kinds that may own a seam cell
  /// @param blocks the block ids a seam cell may hold
  record Seam(String kind, List<String> kinds, List<String> blocks) {}

  /// A captured-support condition as the component declared it.
  ///
  /// @param kind the element kind's name
  /// @param role the role's full name
  /// @param side the side of a cell of the role that it leans on
  /// @param blocks the block ids the neighbor may hold
  /// @param sturdy whether a neighbor with a sturdy face toward the cell meets it
  record Support(String kind, String role, Side side, List<String> blocks, boolean sturdy) {}

  /// A claim may precede its definition in this or another component.
  @Override
  public void aspect(Aspect aspect) {
    open();
    aspects.add(Objects.requireNonNull(aspect, "an aspect is null"));
  }

  List<Aspect> aspects() {
    return List.copyOf(aspects);
  }

  /// Resolve words after registration, when the kind and every parent are available.
  @Override
  public void nestedBlock(NestedBlock block) {
    open();
    nestedBlocks.add(Objects.requireNonNull(block, "a nested block is null"));
  }

  /// The block words declared for a kind, in declaration order.
  List<NestedBlock> nestedBlocks(String kind) {
    return nestedBlocks.stream().filter(block -> block.kind().text().equals(kind)).toList();
  }

  /// The seam conditions this component declared, in the order it declared them.
  List<Seam> seams() {
    return Collections.unmodifiableList(seams);
  }

  /// The support conditions this component declared, in the order it declared them.
  List<Support> supports() {
    return Collections.unmodifiableList(supports);
  }

  /// Refuses a call once the component's `register` has returned, before any argument is read. The
  /// exception is the one the registry's contract gives the component, not a fault of the engine.
  ///
  /// @throws IllegalStateException when it has returned
  void open() {
    if (closed) {
      throw new IllegalStateException("the component registers only while register runs");
    }
  }

  /// Refuses later calls, checks the take-out and checks kind presentation in order against the
  /// accepted settings.
  void close() {
    closed = true;
    if (!socketChoices) finish();
  }

  /// Choices can refer to a later component. Check the complete batch before presentation.
  void resolve(Sockets.Source source, List<Finding> findings) {
    int before = findings.size();
    if (group != null) {
      checkChoices(source, group.members(), group.presentation().members(), findings);
    }
    for (var kind : accepted.values()) {
      checkChoices(source, kind.members(), kind.presentation().members(), findings);
      kind.members().stream().filter(member -> member.choiceSocket().isPresent())
          .forEach(member -> sockets.words(member).forEach(word ->
              choices.add(new Choice(member.name().text(), word))));
    }
    if (before != findings.size()) return;
    if (group != null) {
      var invalid = new PresentationChecks(sockets::words)
          .registeredSettings(group.members(), group.presentation());
      if (invalid.isPresent()) {
        var reason = invalid.orElseThrow();
        refused.add(Refusal.ofGroup(reason.cause(), group.group().text() + "." + reason.subject()));
        group = null;
      }
    }
    finish();
  }

  private void checkChoices(Sockets.Source source, List<Member> members,
      List<MemberPresentation.Declaration> declarations, List<Finding> findings) {
    for (var member : members) {
      var presentation = declarations.stream().filter(entry -> entry.member().equals(member)).findFirst();
      sockets.choice(source, member, presentation.map(MemberPresentation.Declaration::facts))
          .ifPresent(findings::add);
      if (!member.fields().isEmpty()) {
        checkChoices(source, member.fields(),
            presentation.map(MemberPresentation.Declaration::fields).orElse(List.of()), findings);
      }
    }
  }

  private void finish() {
    checkTakeOut();
    for (var block : nestedBlocks) {
      String kind = block.kind().text();
      if (!accepted.containsKey(kind)) {
        refused.add(new Refusal(Cause.UNKNOWN_KIND, kind));
      } else if (!NestedBlockChecks.valid(
          block, accepted.get(kind).members(), nestedBlocks(kind))) {
        refused.add(new Refusal(Cause.INVALID_NESTED_BLOCK, kind));
      }
    }
    List<Member> settings = group == null ? List.of() : group.members();

    var kinds = accepted.entrySet().iterator();
    while (kinds.hasNext()) {
      var entry = kinds.next();
      Kind kind = entry.getValue();
      Optional<PresentationChecks.Refusal> invalid =
          new PresentationChecks(sockets::words)
              .registeredKind(kind.members(), kind.presentation(), settings);
      if (invalid.isEmpty()) continue;

      var reason = invalid.orElseThrow();
      refused.add(new Refusal(reason.cause(), entry.getKey() + "." + reason.subject()));
      kinds.remove();
    }
  }

  /// Check record fields too, since a component may opt in only inside a row.
  boolean usesFieldNames() {
    return accepted.values().stream()
        .flatMap(kind -> kind.members().stream())
        .anyMatch(Recorder::usesFieldNames);
  }

  private static boolean usesFieldNames(Member member) {
    return member.elementKinds().isPresent()
        || member.warnOnUnmatchedName()
        || member.fields().stream().anyMatch(Recorder::usesFieldNames);
  }

  /// A requirement can appear only on a record field, even when the containing kind has none.
  boolean usesFieldAspects() {
    return accepted.values().stream()
            .flatMap(kind -> kind.members().stream())
            .anyMatch(Recorder::usesFieldAspects)
        || (group != null && group.members().stream().anyMatch(Recorder::usesFieldAspects));
  }

  private static boolean usesFieldAspects(Member member) {
    return !member.requiredAspects().isEmpty()
        || member.fields().stream().anyMatch(Recorder::usesFieldAspects);
  }

  /// The element kinds this component registered and the registry accepted, each once, by name.
  SortedMap<String, Kind> accepted() {
    return Collections.unmodifiableSortedMap(accepted);
  }

  /// Each registration the registry refused, once for each cause and kind, by cause and then by
  /// kind in code point order.
  SortedSet<Refusal> refused() {
    return Collections.unmodifiableSortedSet(refused);
  }

  /// The group of settings this component registered and the registry accepted.
  Optional<SettingsDeclaration> group() {
    return Optional.ofNullable(group);
  }

  /// The roles this component registered, by their names within it, the first of each name.
  SortedMap<String, Role> roles() {
    return Collections.unmodifiableSortedMap(roles);
  }

  /// Each role name this component declared more than once, which the registry refuses.
  SortedSet<String> repeatedRoles() {
    return Collections.unmodifiableSortedSet(repeatedRoles);
  }
}
