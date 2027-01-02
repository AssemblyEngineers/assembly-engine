package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// The declaration of a writable member, record field, assembly setting or published feature.
///
/// At registration, a choice must declare a socket or a nonempty list of unique words with the
/// spelling of a [Name]. A records member must declare a nonempty list of uniquely named fields. The written list
/// of records can be empty. Field and feature types depend on where the member is declared. See
/// [Type#RECORDS], [SettingsDeclaration] and [ElementKind].
///
/// Record equality compares all components, including choice and field order. Presentation lives on
/// the owning kind or settings group and leaves member equality unchanged. Attachments and fallback
/// reads match the complete declaration by equality.
///
/// @param name the name used in the enclosing declaration
/// @param type the shape of a written value or published feature
/// @param presence whether the enclosing element, record or settings block may omit the value.
///   Published features must be required
/// @param choices the words a member of type [Type#CHOICE] takes, in the order declared, and none
///   for a member of another type
/// @param fields the fields of each record of a member of type [Type#RECORDS], in the order
///   declared, and none for a member of another type
/// @param dataFileKind how a data file is read. Only an optional [Type#DATA_FILE] can use
///   [DataFileKind#SOLVED], and only a [Type#DATA_FILE] can use [DataFileKind#KIT]
/// @param peerArea whether a box marks an area visible to peer solvers
/// @param names the scope and use of a member of type [Type#NAME], and empty for a member of
///   another type
/// @param elementKinds absent for no kind or existence requirement, present and empty for any
///   existing element, or present with the accepted design kind names in declaration order
/// @param warnOnUnmatchedName whether an unmatched open word should give a warning
/// @param requiredAspects the alternative claims in declaration order, or empty for no aspect
///   requirement. Requires extension API 0.5.34
/// @param choiceSocket the source of a socket choice, with no fixed words. Requires extension API
///   0.5.41
public record Member(
    Name name,
    Type type,
    Presence presence,
    List<String> choices,
    List<Member> fields,
    DataFileKind dataFileKind,
    boolean peerArea,
    Optional<LocalNames> names,
    Optional<List<Name>> elementKinds,
    boolean warnOnUnmatchedName,
    List<Aspect.Id> requiredAspects,
    Optional<Socket<?>> choiceSocket) {
  /// How a member of type [Type#NAME] takes part in its element's names. Names are local to one
  /// element, and each scope of that element holds its own.
  ///
  /// @param scope the group of names the value belongs to
  /// @param use whether the value defines a name, refers to a local one or uses an open scope
  public record LocalNames(Name scope, Use use) {
    /// What an element does with the name a value holds.
    public enum Use {
      /// The value defines the name in its scope, where an element defines each name once.
      DEFINES,
      /// The value refers to a name the same element defines in the scope.
      REFERS,
      /// The value can match definitions in other elements and their kits.
      OPEN
    }

    /// Checks that both parts are given.
    ///
    /// @throws NullPointerException if the scope or the use is null
    public LocalNames {
      Objects.requireNonNull(scope, "local names need a scope");
      Objects.requireNonNull(use, "local names need a use");
    }
  }

  /// The interpretation of a data file member.
  public enum DataFileKind {
    /// The file is read as supplied.
    RAW,
    /// The file contains a captured solve and its context.
    SOLVED,
    /// The file is a kit, whose name ends in `.aekit`. Its bytes are read as supplied, as for
    /// [#RAW], and [Element#kit(Name)] gives it as a kit too.
    KIT
  }

  /// The types available for member declarations.
  public enum Type {
    /// A box written with inclusive `min` and `max` positions or with `at` and positive `size`.
    BOX,
    /// An integer in the signed 64-bit range.
    INTEGER,
    /// A string holding a resource id.
    RESOURCE_ID,
    /// The name of an element in the assembly. At element scope, a kind can declare reads through
    /// it.
    ELEMENT,
    /// The path of a file under the assembly's `data/` directory, read through
    /// [Element#dataFile(Name)].
    DATA_FILE,
    /// An ordered list of positions.
    POSITIONS,
    /// One of the declared or offered words. Only a fixed choice has a zero-based index.
    CHOICE,
    /// An ordered list of records. Element and part fields may be required or optional and use
    /// [Type#BOX], [Type#INTEGER], [Type#NUMBER], [Type#RESOURCE_ID], [Type#CHOICE], [Type#ELEMENT]
    /// or [Type#NAME]. [SettingsDeclaration] defines the narrower rules for settings fields. Read
    /// each record through [Element#record(Name, int)] or [Setting#record(int)].
    RECORDS,
    /// An exact number a design writes as an integer, a decimal such as `6.25` or a fraction such
    /// as `1/6`, which a lowerer reads as a [Rational].
    NUMBER,
    /// An ordered list of element names. The kind can declare reads through the list, addressed by
    /// the zero-based index of each name.
    ELEMENTS,
    /// A list of integers, each in the signed 64-bit range, which may be empty and may repeat an
    /// integer. A lowerer reads it through [Element#integers(Name)].
    INTEGERS,
    /// A bare word that names something local to its element, with the scope and use of
    /// [Member#names()]. It never refers to an element, so it gives no read, dependency or wait.
    /// Element and part kinds may declare it. A lowerer reads it through [Element#name(Name)].
    NAME
  }

  /// Whether a written element, record or settings block must supply a value.
  public enum Presence {
    /// The enclosing block or record must supply a value.
    REQUIRED,
    /// The value may be absent. Use the relevant presence check or a scalar fallback accessor.
    OPTIONAL
  }

  /// Takes unmodifiable copies of the lists. Registration checks whether the declaration is valid
  /// in its enclosing kind or settings group. Requires extension API 0.5.41.
  ///
  /// @throws NullPointerException when a part, a choice or a field is null
  /// @throws IllegalArgumentException for choices on a non-choice member, fields on a non-records
  ///   member, solved data on anything other than an optional data file, a kit on anything other
  ///   than a data file, a peer-area role on a non-box member, a name member without local names or
  ///   local names on another type, a target requirement on a non-reference, repeated alternatives
  ///   or both kind and aspect requirements
  public Member {
    Objects.requireNonNull(name, "a member needs a name");
    Objects.requireNonNull(type, "a member needs a type");
    Objects.requireNonNull(presence, "a member needs a presence");
    Objects.requireNonNull(dataFileKind, "a member needs a data file kind");
    Objects.requireNonNull(names, "a member needs its local names or none");
    if ((type == Type.NAME) != names.isPresent()) {
      throw new IllegalArgumentException("exactly a member of type NAME has local names");
    }
    elementKinds = elementKinds.map(List::copyOf);
    requiredAspects = List.copyOf(requiredAspects);
    if (elementKinds.isPresent() && !requiredAspects.isEmpty()) {
      throw new IllegalArgumentException("give only one target requirement");
    }
    if (elementKinds.isPresent() || !requiredAspects.isEmpty()) {
      checkTarget(type, elementKinds.orElse(List.of()), requiredAspects);
    }
    if (warnOnUnmatchedName
        && names.filter(local -> local.use() == LocalNames.Use.OPEN).isEmpty()) {
      throw new IllegalArgumentException("only an open name can warn about a missing match");
    }
    choices = List.copyOf(Objects.requireNonNull(choices, "a member needs its choices"));
    if (choiceSocket.isPresent() && (type != Type.CHOICE || !choices.isEmpty())) {
      throw new IllegalArgumentException("a socket must be the only source of a choice");
    }
    fields = List.copyOf(Objects.requireNonNull(fields, "a member needs its fields"));
    if (type != Type.CHOICE && !choices.isEmpty()) {
      throw new IllegalArgumentException("only a member of type CHOICE has choices");
    }
    if (type != Type.RECORDS && !fields.isEmpty()) {
      throw new IllegalArgumentException("only a member of type RECORDS has fields");
    }
    checkDataFile(type, presence, dataFileKind);
    if (peerArea && type != Type.BOX) {
      throw new IllegalArgumentException("only a member of type BOX can declare a peer area");
    }
  }

  /// Creates a member with the given target requirements and no choice socket.
  ///
  /// @param name the member name
  /// @param type the type of the member
  /// @param presence whether a value can be omitted
  /// @param choices the fixed choice words
  /// @param fields the record fields
  /// @param dataFileKind how to read a data file
  /// @param peerArea whether a box is visible to peer solvers
  /// @param names the local name rules
  /// @param elementKinds the target kind requirements
  /// @param warnOnUnmatchedName whether to warn about an unmatched open name
  /// @param requiredAspects the target aspect alternatives
  public Member(
      Name name,
      Type type,
      Presence presence,
      List<String> choices,
      List<Member> fields,
      DataFileKind dataFileKind,
      boolean peerArea,
      Optional<LocalNames> names,
      Optional<List<Name>> elementKinds,
      boolean warnOnUnmatchedName,
      List<Aspect.Id> requiredAspects) {
    this(name, type, presence, choices, fields, dataFileKind, peerArea, names, elementKinds,
        warnOnUnmatchedName, requiredAspects, Optional.empty());
  }

  /// The two parts of an extension use different interfaces for the same socket. Compare the
  /// declared identity across loaders. Registration checks the actual interface separately.
  @Override
  public boolean equals(Object other) {
    return other instanceof Member member
        && name.equals(member.name)
        && type == member.type
        && presence == member.presence
        && choices.equals(member.choices)
        && fields.equals(member.fields)
        && dataFileKind == member.dataFileKind
        && peerArea == member.peerArea
        && names.equals(member.names)
        && elementKinds.equals(member.elementKinds)
        && warnOnUnmatchedName == member.warnOnUnmatchedName
        && requiredAspects.equals(member.requiredAspects)
        && socketIdentity().equals(member.socketIdentity());
  }

  @Override
  public int hashCode() {
    return Objects.hash(name, type, presence, choices, fields, dataFileKind, peerArea, names,
        elementKinds, warnOnUnmatchedName, requiredAspects, socketIdentity());
  }

  private Optional<String> socketIdentity() {
    return choiceSocket.map(socket -> socket.component() + "." + socket.name().text());
  }

  /// A kit needs a file and solved data needs an optional file.
  private static void checkDataFile(Type type, Presence presence, DataFileKind dataFileKind) {
    if (dataFileKind == DataFileKind.SOLVED
        && (type != Type.DATA_FILE || presence != Presence.OPTIONAL)) {
      throw new IllegalArgumentException("solved data must be an optional DATA_FILE member");
    }
    if (dataFileKind == DataFileKind.KIT && type != Type.DATA_FILE) {
      throw new IllegalArgumentException("a kit must be a DATA_FILE member");
    }
  }

  /// An empty kind list requires existence alone. Each alternative must be distinct.
  private static void checkTarget(Type type, List<Name> kinds, List<Aspect.Id> aspects) {
    if (type != Type.ELEMENT && type != Type.ELEMENTS) {
      throw new IllegalArgumentException("only element references can require a target");
    }
    if (Set.copyOf(kinds).size() != kinds.size()) {
      throw new IllegalArgumentException("accepted kinds must be distinct");
    }
    if (Set.copyOf(aspects).size() != aspects.size()) {
      throw new IllegalArgumentException("required aspects must be distinct");
    }
  }

  /// Creates a member with the given kind and warning requests and no aspect requirement.
  ///
  /// @param name the member name in the enclosing declaration
  /// @param type the value or feature type
  /// @param presence whether the value can be omitted
  /// @param choices the declared words for a choice, otherwise empty
  /// @param fields the record fields in declaration order, otherwise empty
  /// @param dataFileKind how to read a data file
  /// @param peerArea whether a box is visible to peer solvers
  /// @param names the scope and use of a name, otherwise empty
  /// @param elementKinds the accepted kinds, empty for existence alone, absent for no requirement
  /// @param warnOnUnmatchedName whether an unmatched open word should give a warning
  public Member(
      Name name,
      Type type,
      Presence presence,
      List<String> choices,
      List<Member> fields,
      DataFileKind dataFileKind,
      boolean peerArea,
      Optional<LocalNames> names,
      Optional<List<Name>> elementKinds,
      boolean warnOnUnmatchedName) {
    this(
        name,
        type,
        presence,
        choices,
        fields,
        dataFileKind,
        peerArea,
        names,
        elementKinds,
        warnOnUnmatchedName,
        List.of());
  }

  /// Creates a member with the given local names and no lookup requirement or warning request.
  ///
  /// @param name the member name in the enclosing declaration
  /// @param type the value or feature type
  /// @param presence whether the value can be omitted
  /// @param choices the declared words for a choice, otherwise empty
  /// @param fields the record fields in declaration order, otherwise empty
  /// @param dataFileKind how to read a data file
  /// @param peerArea whether a box is visible to peer solvers
  /// @param names the scope and use of a name, otherwise empty
  public Member(
      Name name,
      Type type,
      Presence presence,
      List<String> choices,
      List<Member> fields,
      DataFileKind dataFileKind,
      boolean peerArea,
      Optional<LocalNames> names) {
    this(
        name,
        type,
        presence,
        choices,
        fields,
        dataFileKind,
        peerArea,
        names,
        Optional.empty(),
        false,
        List.of());
  }

  /// Require each supplied reference to name an existing element. Requires extension API 0.5.33.
  ///
  /// @return a copy with the existence requirement
  /// @throws IllegalArgumentException for a non-reference or a second requirement
  public Member requiringElement() {
    return withKinds(List.of());
  }

  /// Require each supplied reference to name an element of one of these kinds. Requires extension
  /// API 0.5.33. A kind need not be installed when the component registers.
  ///
  /// @param kinds the accepted design words in declaration order
  /// @return a copy with the kind requirement
  /// @throws IllegalArgumentException for a non-reference, a second requirement, no kinds or
  ///   repeats
  /// @throws NullPointerException for a null array or entry
  public Member acceptingKinds(Name... kinds) {
    if (kinds.length == 0) throw new IllegalArgumentException("give at least one kind");
    return withKinds(List.of(kinds));
  }

  /// Require each supplied reference to name an element whose kind claims at least one alternative.
  /// Requires extension API 0.5.34. Each aspect must be defined by this component or a direct
  /// requirement. The reader still checks the actual values and their relationships.
  ///
  /// @param alternatives the accepted aspect IDs in declaration order
  /// @return a copy with the aspect requirement
  /// @throws IllegalArgumentException for a non-reference, a second requirement, no alternatives or
  ///   repeats
  /// @throws NullPointerException for a null array or entry
  public Member needing(Aspect.Id... alternatives) {
    if (alternatives.length == 0) throw new IllegalArgumentException("give at least one aspect");
    checkUnrestricted();
    return new Member(
        name,
        type,
        presence,
        choices,
        fields,
        dataFileKind,
        peerArea,
        names,
        Optional.empty(),
        false,
        List.of(alternatives));
  }

  /// The accepted alternatives, in declaration order. Requires extension API 0.5.34.
  ///
  /// @return the immutable list, empty for a member without an aspect requirement
  @Override
  public List<Aspect.Id> requiredAspects() {
    return requiredAspects;
  }

  /// A second request must never replace the first.
  private void checkUnrestricted() {
    if (elementKinds.isPresent() || !requiredAspects.isEmpty()) {
      throw new IllegalArgumentException("already requires a target");
    }
  }

  /// Require an existing element, limiting its kind when the list is nonempty.
  private Member withKinds(List<Name> kinds) {
    checkUnrestricted();
    return new Member(
        name,
        type,
        presence,
        choices,
        fields,
        dataFileKind,
        peerArea,
        names,
        Optional.of(kinds),
        false);
  }

  /// Warn when no definition in the assembly or its effective kits matches the word in its scope.
  /// Requires extension API 0.5.33.
  ///
  /// @return a copy with the warning request
  /// @throws IllegalArgumentException for anything but an open name or a second request
  public Member warningOnUnmatchedName() {
    if (warnOnUnmatchedName) throw new IllegalArgumentException("already warns on unmatched names");
    return new Member(
        name, type, presence, choices, fields, dataFileKind, peerArea, names, elementKinds, true);
  }

  /// Prepares presentation for this member to register with its owner.
  ///
  /// @param facts editor metadata or a scalar fallback for this member
  /// @return presentation for this member with an empty list of field presentations
  /// @throws NullPointerException if the facts are null
  public MemberPresentation.Declaration withPresentation(MemberPresentation facts) {
    return new MemberPresentation.Declaration(this, facts, List.of());
  }

  /// Creates a member that holds no local name, so of any type but [Type#NAME].
  ///
  /// @param name the name used in the enclosing declaration
  /// @param type the shape of the value
  /// @param presence whether the design must supply the value
  /// @param choices design words in index order for a choice, otherwise empty
  /// @param fields declarations in field order for a records member, otherwise empty
  /// @param dataFileKind how a data file is read, [DataFileKind#RAW] for other types
  /// @param peerArea whether a box marks an area visible to peer solvers
  /// @throws NullPointerException if any argument or list entry is null
  /// @throws IllegalArgumentException for the type [Type#NAME], and as the canonical constructor
  ///   throws it
  public Member(
      Name name,
      Type type,
      Presence presence,
      List<String> choices,
      List<Member> fields,
      DataFileKind dataFileKind,
      boolean peerArea) {
    this(
        name,
        type,
        presence,
        choices,
        fields,
        dataFileKind,
        peerArea,
        Optional.empty(),
        Optional.empty(),
        false,
        List.of());
  }

  /// Creates a member with no peer-area role.
  ///
  /// @param name the name used in the enclosing declaration
  /// @param type the shape of the value
  /// @param presence whether the design must supply the value
  /// @param choices design words in index order for a choice, otherwise empty
  /// @param fields declarations in field order for a records member, otherwise empty
  /// @param dataFileKind how a data file is read, [DataFileKind#RAW] for other types
  /// @throws NullPointerException if any argument or list entry is null
  /// @throws IllegalArgumentException for choices or fields on the wrong type, or solved data on
  ///   anything other than an optional data file
  public Member(
      Name name,
      Type type,
      Presence presence,
      List<String> choices,
      List<Member> fields,
      DataFileKind dataFileKind) {
    this(name, type, presence, choices, fields, dataFileKind, false);
  }

  /// Creates a member with raw data file handling and no peer-area role.
  ///
  /// @param name the name used in the enclosing declaration
  /// @param type the shape of the value
  /// @param presence whether the design must supply the value
  /// @param choices design words in index order for a choice, otherwise empty
  /// @param fields declarations in field order for a records member, otherwise empty
  /// @throws NullPointerException if any argument or list entry is null
  /// @throws IllegalArgumentException for choices on a non-choice member or fields on a non-records
  ///   member
  public Member(
      Name name, Type type, Presence presence, List<String> choices, List<Member> fields) {
    this(name, type, presence, choices, fields, DataFileKind.RAW);
  }

  /// Creates a member with no record fields, raw data file handling and no peer-area role.
  ///
  /// @param name the member's name
  /// @param type the type of the member's value
  /// @param presence whether the design must supply the value
  /// @param choices design words in index order for a choice, otherwise empty
  /// @throws NullPointerException when the name, the type, the presence or the choices are null, or
  ///   a choice is
  /// @throws IllegalArgumentException when the type is not [Type#CHOICE] and the choices are not
  ///   empty
  public Member(Name name, Type type, Presence presence, List<String> choices) {
    this(name, type, presence, choices, List.of());
  }

  /// Creates a required member with no choices or fields. Use [#choice(Name, String...)] or
  /// [#records(Name, Member...)] to declare a registrable choice or records member.
  ///
  /// @param name the member's name
  /// @param type the type of the member's value
  /// @throws NullPointerException when the name or the type is null
  public Member(Name name, Type type) {
    this(name, type, Presence.REQUIRED, List.of(), List.of());
  }

  /// Creates a required member with no choices or fields, as [#Member(Name, Type)] does.
  ///
  /// @param name the member's name
  /// @param type the type of the member's value
  /// @return the member
  /// @throws NullPointerException when the name or the type is null
  public static Member required(Name name, Type type) {
    return new Member(name, type);
  }

  /// Creates an optional member with no choices or fields. To keep those lists, use
  /// [#optional(Member)] on a complete declaration.
  ///
  /// @param name the member's name
  /// @param type the type of the member's value
  /// @return the member
  /// @throws NullPointerException when the name or the type is null
  public static Member optional(Name name, Type type) {
    return new Member(name, type, Presence.OPTIONAL, List.of(), List.of());
  }

  /// Makes an existing declaration optional, keeping its type-specific details.
  ///
  /// @param member the declaration whose choices, fields and other details are retained
  /// @return a declaration whose presence is [Presence#OPTIONAL] and whose other components match
  ///   the original
  /// @throws NullPointerException when the member is null
  public static Member optional(Member member) {
    Objects.requireNonNull(member, "a member needs a member to make optional");
    return new Member(
        member.name,
        member.type,
        Presence.OPTIONAL,
        member.choices,
        member.fields,
        member.dataFileKind,
        member.peerArea,
        member.names,
        member.elementKinds,
        member.warnOnUnmatchedName,
        member.requiredAspects,
        member.choiceSocket);
  }

  /// A required member of type [Type#NAME] whose value defines a name in a scope.
  ///
  /// @param name the member's name
  /// @param scope the scope the name is defined in
  /// @return the member
  /// @throws NullPointerException when the name or the scope is null
  public static Member definesName(Name name, Name scope) {
    return localName(name, new LocalNames(scope, LocalNames.Use.DEFINES));
  }

  /// A required member of type [Type#NAME] whose value refers to a name its element defines in a
  /// scope.
  ///
  /// @param name the member's name
  /// @param scope the scope the name is looked up in
  /// @return the member
  /// @throws NullPointerException when the name or the scope is null
  public static Member refersToName(Name name, Name scope) {
    return localName(name, new LocalNames(scope, LocalNames.Use.REFERS));
  }

  /// A required member of type [Type#NAME] whose value can match names across the assembly.
  ///
  /// @param name the member's name
  /// @param scope the scope the name belongs to
  /// @return the member
  /// @throws NullPointerException when the name or the scope is null
  public static Member openName(Name name, Name scope) {
    return localName(name, new LocalNames(scope, LocalNames.Use.OPEN));
  }

  /// The required name member the three factories share.
  private static Member localName(Name name, LocalNames names) {
    return new Member(
        name,
        Type.NAME,
        Presence.REQUIRED,
        List.of(),
        List.of(),
        DataFileKind.RAW,
        false,
        Optional.of(names));
  }

  /// A required box visible to peer solvers, as a member or a record field.
  ///
  /// @param name the name used for the box in the design
  /// @return a required [Type#BOX] declaration marked as a peer area
  /// @throws NullPointerException if the name is null
  public static Member peerArea(Name name) {
    return new Member(
        name, Type.BOX, Presence.REQUIRED, List.of(), List.of(), DataFileKind.RAW, true);
  }

  /// An optional data file whose contents are a captured solve and its context.
  ///
  /// @param name the member name used to refer to the captured solve
  /// @return a [Type#DATA_FILE] declaration read as [DataFileKind#SOLVED]
  /// @throws NullPointerException if the name is null
  public static Member solvedDataFile(Name name) {
    return new Member(
        name, Type.DATA_FILE, Presence.OPTIONAL, List.of(), List.of(), DataFileKind.SOLVED);
  }

  /// A required member that names a kit, which [Element#kit(Name)] reads. Use [#optional(Member)]
  /// for a kit that a design may leave out. A component that declares it declares extension API
  /// 0.5.24 or later.
  ///
  /// @param name the member name
  /// @return a [Type#DATA_FILE] declaration read as [DataFileKind#KIT]
  /// @throws NullPointerException if the name is null
  public static Member kitFile(Name name) {
    return new Member(
        name, Type.DATA_FILE, Presence.REQUIRED, List.of(), List.of(), DataFileKind.KIT);
  }

  /// A required member of type [Type#CHOICE], whose value is one of the words given.
  ///
  /// @param name the member's name
  /// @param values the words in index order. Registration requires a nonempty list of unique words
  ///   with the spelling of a [Name]
  /// @return a required choice declaration
  /// @throws NullPointerException when the name or the values are null, or a value is
  public static Member choice(Name name, String... values) {
    Objects.requireNonNull(values, "a choice needs its values");
    return new Member(name, Type.CHOICE, Presence.REQUIRED, List.of(values), List.of());
  }

  /// A required choice from a socket opened by this component or a direct requirement.
  ///
  /// @param name the member name
  /// @param socket the source of the words
  /// @return a choice with no fixed words
  /// @since 0.5.41
  public static Member choice(Name name, Socket<?> socket) {
    return new Member(name, Type.CHOICE, Presence.REQUIRED, List.of(), List.of(), DataFileKind.RAW,
        false, Optional.empty(), Optional.empty(), false, List.of(), Optional.of(socket));
  }

  /// Declares a required list whose records share the given field declarations.
  ///
  /// @param name the member's name
  /// @param fields the fields in declaration order. Registration requires at least one field,
  ///   unique field names and types allowed by the enclosing kind or settings group
  /// @return a required records declaration
  /// @throws NullPointerException when the name or the fields are null, or a field is
  public static Member records(Name name, Member... fields) {
    Objects.requireNonNull(fields, "a records member needs its fields");
    return new Member(name, Type.RECORDS, Presence.REQUIRED, List.of(), List.of(fields));
  }

  /// A required member of type [Type#NUMBER].
  ///
  /// @param name the member's name
  /// @return the member
  /// @throws NullPointerException when the name is null
  public static Member number(Name name) {
    return new Member(name, Type.NUMBER);
  }

  /// A required member of type [Type#ELEMENTS], whose value is a list of the names of elements.
  ///
  /// @param name the member's name
  /// @return the member
  /// @throws NullPointerException when the name is null
  public static Member elements(Name name) {
    return new Member(name, Type.ELEMENTS);
  }

  /// A required member of type [Type#INTEGERS], whose value is a list of integers.
  ///
  /// @param name the member's name
  /// @return the member
  /// @throws NullPointerException when the name is null
  public static Member integers(Name name) {
    return new Member(name, Type.INTEGERS);
  }
}
