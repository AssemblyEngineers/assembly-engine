package org.assemblyengine.engine.plan.element;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Read.OfComposedFacet;
import org.assemblyengine.extension.api.read.Read.OfDigest;
import org.assemblyengine.extension.api.read.Read.OfFacet;
import org.assemblyengine.extension.api.read.Read.OfFeature;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The element's block as its lowerer, its rules or its report contributors read it. It is apart
/// from [org.assemblyengine.engine.plan.lower.Lowering] so that the cell planner can hand a rule
/// the same element without naming the class that calls the lowerers.
///
/// @param extension the element
/// @param members the members its kind declares
/// @param reads what its lowerer is given of the elements its reads are of
/// @param data the bytes of each data file the site names, by path relative to the site
/// @param digests the digests of the site's elements
/// @param settings what the element reads of the settings of its component's group
/// @param presentation the kind's declarations that supply scalar fallbacks
public record ElementBlock(
    Site.Extension extension,
    List<Member> members,
    Reads reads,
    ElementData data,
    Digests digests,
    SettingReads settings,
    List<MemberPresentation.Declaration> presentation)
    implements Element {
  /// What a lowerer is given of the elements its reads are of. A read goes through a member that
  /// names one element or a list of them, and is given one value for each name, in the order of the
  /// names. A read through a member the design left out is of the member's default element, and one
  /// through such a member with no default has no publisher, so it has no value, and a lowerer that
  /// makes it is refused.
  ///
  /// @param declared the reads its kind declares
  /// @param features the value of each feature read
  /// @param facets the cells of each facet read
  /// @param composed the cells of each composed facet read
  /// @param log what the lowerer reads, which the element fills as the lowerer makes its reads
  public record Reads(
      List<Read> declared,
      Map<OfFeature, List<Value>> features,
      Map<OfFacet, List<SortedMap<Position, SetCell>>> facets,
      Map<OfComposedFacet, List<SortedMap<Position, SetCell>>> composed,
      ReadLog log) {
    /// Copies the lists and the maps, which are only looked up by key.
    public Reads {
      declared = List.copyOf(declared);
      features = copied(features);
      facets = copied(facets);
      composed = copied(composed);
    }

    private static <K, V> Map<K, List<V>> copied(Map<K, List<V>> map) {
      return map.entrySet().stream()
          .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
    }
  }

  /// Copies the member declarations.
  public ElementBlock {
    members = List.copyOf(members);
  }

  /// An element of a kind in a component that declared no group of settings, so that every read of
  /// a setting throws.
  public ElementBlock(
      Site.Extension extension,
      List<Member> members,
      Reads reads,
      Map<String, byte[]> data,
      Digests digests) {
    this(
        extension,
        members,
        reads,
        ElementData.raw(data),
        digests,
        GroupSettings.NONE.reads(extension, new SettingRefusals(), reads.log()),
        List.of());
  }

  /// The element as a rule or a report contributor reads it: its members and data files, and the
  /// digests of the elements the digest reads among the kind's reads are of. It has no feature or
  /// facet, since it waits for no other element, so it declares no read but those of a digest: a
  /// call for a feature or a facet is one the kind declares no read for, as it always was. What it
  /// reads refuses nothing, since the element is lowered already. It reads no setting.
  public static ElementBlock ofRule(
      Site.Extension extension,
      List<Member> members,
      List<Read> reads,
      Digests digests,
      Map<String, byte[]> data) {
    return ofRule(
        extension,
        members,
        reads,
        digests,
        ElementData.raw(data),
        GroupSettings.NONE.reads(extension, new SettingRefusals()),
        List.of());
  }

  /// The element as a rule or a report contributor reads it, with settings and declared defaults.
  public static ElementBlock ofRule(
      Site.Extension extension,
      List<Member> members,
      List<Read> reads,
      Digests digests,
      ElementData data,
      SettingReads settings,
      List<MemberPresentation.Declaration> presentation) {
    List<Read> digestReads = reads.stream().filter(OfDigest.class::isInstance).toList();
    var declared = new Reads(digestReads, Map.of(), Map.of(), Map.of(), new ReadLog());
    return new ElementBlock(extension, members, declared, data, digests, settings, presentation);
  }

  @Override
  public Name name() {
    return new Name(extension.name());
  }

  @Override
  public boolean has(Name member) {
    Objects.requireNonNull(member, "a member needs a name");

    Optional<Member> declared = declared(member);
    if (declared.isEmpty() || declared.get().presence() != Member.Presence.OPTIONAL) {
      throw new IllegalArgumentException(
          extension.kind() + " declares no optional member " + member.text());
    }

    return extension.members().containsKey(member.text());
  }

  @Override
  public long integerOrDefault(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.INTEGER);
    if (extension.members().get(member.name().text())
        instanceof Site.MemberValue.IntegerValue(long written)) {
      return written;
    }
    return ((MemberPresentation.IntegerValue) DeclaredDefaults.require(presentation, member))
        .value();
  }

  @Override
  public Rational numberOrDefault(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.NUMBER);
    if (extension.members().get(member.name().text())
        instanceof Site.MemberValue.NumberValue(Rational written)) {
      return written;
    }
    return ((MemberPresentation.NumberValue) DeclaredDefaults.require(presentation, member))
        .value();
  }

  @Override
  public int choiceOrDefault(Member member) {
    DeclaredDefaults.requireFixed(member);
    return member.choices().indexOf(choiceWordOrDefault(member).text());
  }

  @Override
  public Name choiceWordOrDefault(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.CHOICE);
    String word =
        extension.members().get(member.name().text())
                instanceof Site.MemberValue.ChoiceValue(String written)
            ? written
            : ((MemberPresentation.ChoiceValue) DeclaredDefaults.require(presentation, member))
                .word();
    return new Name(word);
  }

  @Override
  public Name elementOrDefault(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.ELEMENT);
    return new Name(orDefault(member, Site.MemberValue.ElementValue.class).name());
  }

  @Override
  public ByteBuffer dataFileOrDefault(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.DATA_FILE);
    String path = orDefault(member, Site.MemberValue.DataFileValue.class).path();
    return data.read(path, member.dataFileKind());
  }

  @Override
  public Kit kitOrDefault(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.DATA_FILE);
    requireKit(member);
    return data.kit(orDefault(member, Site.MemberValue.DataFileValue.class).path());
  }

  /// What the element names through a member, written or by default, or a refusal of the read.
  private <V extends Site.MemberValue> V orDefault(Member member, Class<V> variant) {
    String name = member.name().text();
    return variant.cast(
        extension
            .effective(name)
            .orElseThrow(() -> new IllegalArgumentException(name + " has no registered default")));
  }

  /// The value of a member as the element names it, which declared reads and digests follow: the
  /// default for a member left out that has one, and otherwise what [#value] gives or refuses.
  private <V extends Site.MemberValue> V followed(Member declared, Class<V> variant) {
    Site.Default standing = extension.defaults().get(declared.name().text());
    return standing == null ? value(declared, variant) : variant.cast(standing.value());
  }

  /// Refuses a kit read through a data file member that names no kit.
  private void requireKit(Member declared) {
    if (declared.dataFileKind() != Member.DataFileKind.KIT) {
      throw new IllegalArgumentException(
          extension.kind() + " declares no kit member " + declared.name().text());
    }
  }

  @Override
  public long integerOrSetting(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.INTEGER);
    return extension.members().get(member.name().text())
            instanceof Site.MemberValue.IntegerValue(long written)
        ? written
        : inherited(member).integerOrDefault();
  }

  @Override
  public Rational numberOrSetting(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.NUMBER);
    return extension.members().get(member.name().text())
            instanceof Site.MemberValue.NumberValue(Rational written)
        ? written
        : inherited(member).numberOrDefault();
  }

  @Override
  public int choiceOrSetting(Member member) {
    DeclaredDefaults.requireFixed(member);
    return member.choices().indexOf(choiceWordOrSetting(member).text());
  }

  @Override
  public Name choiceWordOrSetting(Member member) {
    DeclaredDefaults.check(members, member, Member.Type.CHOICE);
    return extension.members().get(member.name().text())
            instanceof Site.MemberValue.ChoiceValue(String written)
        ? new Name(written)
        : inherited(member).choiceWordOrDefault();
  }

  private SettingView inherited(Member member) {
    return settings.setting(DeclaredDefaults.inherited(presentation, member));
  }

  @Override
  public int choice(Name member) {
    Member declared = declared(member, Member.Type.CHOICE);
    DeclaredDefaults.requireFixed(declared);
    return declared.choices().indexOf(choiceWord(member).text());
  }

  @Override
  public Name choiceWord(Name member) {
    Member declared = declared(member, Member.Type.CHOICE);
    return new Name(value(declared, Site.MemberValue.ChoiceValue.class).word());
  }

  @Override
  public int count(Name member) {
    Objects.requireNonNull(member, "a member needs a name");

    Member declared =
        declared(member)
            .filter(found ->
                found.type() == Member.Type.RECORDS || found.type() == Member.Type.ELEMENTS)
            .orElseThrow(() ->
                new IllegalArgumentException(
                    extension.kind() + " declares no list member " + member.text()));
    return declared.type() == Member.Type.RECORDS
        ? value(declared, Site.MemberValue.RecordsValue.class).records().size()
        : value(declared, Site.MemberValue.ElementsValue.class).names().size();
  }

  @Override
  public RecordValue record(Name member, int index) {
    Member declared = declared(member, Member.Type.RECORDS);

    // The member comes first, so an absent list throws before the index is looked at.
    var records = value(declared, Site.MemberValue.RecordsValue.class).records();
    int at = inRange(member, index, records.size());

    var fields =
        DeclaredDefaults.find(presentation, declared)
            .map(MemberPresentation.Declaration::fields)
            .orElse(List.of());
    return new RecordView(
        extension.kind(), declared, records.get(at), fields, Optional.of(settings));
  }

  @Override
  public Setting setting(Name setting) {
    return settings.setting(setting);
  }

  @Override
  public Name element(Name member) {
    // The binder gives an element member only a well-formed name.
    return new Name(value(member, Member.Type.ELEMENT, Site.MemberValue.ElementValue.class).name());
  }

  @Override
  public Name name(Name member) {
    // The binder gives a name member only a well-formed name.
    return new Name(value(member, Member.Type.NAME, Site.MemberValue.NameValue.class).name());
  }

  @Override
  public Name element(Name member, int index) {
    Member declared = declared(member, Member.Type.ELEMENTS);

    // The member comes first, so an absent list throws before the index is looked at.
    var names = value(declared, Site.MemberValue.ElementsValue.class).names();
    return new Name(names.get(inRange(member, index, names.size())));
  }

  @Override
  public ByteBuffer dataFile(Name member) {
    Member declared = declared(member, Member.Type.DATA_FILE);
    String path = value(declared, Site.MemberValue.DataFileValue.class).path();
    return data.read(path, declared.dataFileKind());
  }

  @Override
  public ByteBuffer dataFileDigest(Name member) {
    Member declared = declared(member, Member.Type.DATA_FILE);
    String path = followed(declared, Site.MemberValue.DataFileValue.class).path();
    return readOnly(Digests.file(data.read(path, declared.dataFileKind())));
  }

  @Override
  public Kit kit(Name member) {
    Member declared = declared(member, Member.Type.DATA_FILE);
    requireKit(declared);
    return data.kit(value(declared, Site.MemberValue.DataFileValue.class).path());
  }

  @Override
  public ByteBuffer digest() {
    return readOnly(digests.own(extension.name()));
  }

  @Override
  public ByteBuffer digestOf(Name member) {
    Member declared = digested(member, Member.Type.ELEMENT);

    // The member comes first, so an absent one throws before anything else is looked at.
    String named = followed(declared, Site.MemberValue.ElementValue.class).name();
    return readOnly(digests.named(named));
  }

  @Override
  public ByteBuffer digestOf(Name member, int index) {
    Member declared = digested(member, Member.Type.ELEMENTS);

    // The member comes first, so an absent list throws before the index is looked at.
    var names = value(declared, Site.MemberValue.ElementsValue.class).names();
    return readOnly(digests.named(names.get(inRange(member, index, names.size()))));
  }

  /// The member a digest read is through, which the kind declares.
  ///
  /// @param type the type the member must have: `ELEMENT` for a call without an index and
  ///   `ELEMENTS` for one with
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no digest read through the member, or
  ///   declares the member with the other type
  private Member digested(Name member, Member.Type type) {
    Objects.requireNonNull(member, "a digest read needs a member");

    // The registry accepts a read only through a member the kind declares.
    Optional<Member> declared = declared(member).filter(found -> found.type() == type);
    if (declared.isEmpty()
        || reads.declared().stream()
            .noneMatch(read -> read instanceof OfDigest digest && digest.member().equals(member))) {
      throw new IllegalArgumentException(
          extension.kind()
              + " declares no read of the digest of a "
              + type
              + " member "
              + member.text());
    }

    return declared.get();
  }

  /// A buffer of its own over the bytes of a digest, which it cannot write, so moving one buffer's
  /// position moves no other.
  private static ByteBuffer readOnly(byte[] digest) {
    return ByteBuffer.wrap(digest).asReadOnlyBuffer();
  }

  @Override
  public Value feature(Name member, Name feature) {
    Objects.requireNonNull(member, "a feature read needs a member");
    Objects.requireNonNull(feature, "a feature read needs a feature");

    var read = new OfFeature(member, feature);
    return served(read, Member.Type.ELEMENT, reads.features()).getFirst();
  }

  @Override
  public Value feature(Name member, int index, Name feature) {
    Objects.requireNonNull(member, "a feature read needs a member");
    Objects.requireNonNull(feature, "a feature read needs a feature");

    var read = new OfFeature(member, feature);
    List<Value> values = served(read, Member.Type.ELEMENTS, reads.features());
    return values.get(inRange(member, index, values.size()));
  }

  @Override
  public Facet facet(Name member, RoleName role) {
    Objects.requireNonNull(member, "a facet read needs a member");
    Objects.requireNonNull(role, "a facet read needs a role");

    var read = new OfFacet(member, role);
    SortedMap<Position, SetCell> cells =
        served(read, Member.Type.ELEMENT, reads.facets()).getFirst();
    reads.log().facet(read, 0);

    return new CellFacet(cells);
  }

  @Override
  public Facet facet(Name member, int index, RoleName role) {
    Objects.requireNonNull(member, "a facet read needs a member");
    Objects.requireNonNull(role, "a facet read needs a role");

    var read = new OfFacet(member, role);
    List<SortedMap<Position, SetCell>> cells = served(read, Member.Type.ELEMENTS, reads.facets());
    int at = inRange(member, index, cells.size());
    reads.log().facet(read, at);

    return new CellFacet(cells.get(at));
  }

  @Override
  public Facet composedFacet(Name member, RoleName role) {
    Objects.requireNonNull(member, "a composed facet read needs a member");
    Objects.requireNonNull(role, "a composed facet read needs a role");

    var read = new OfComposedFacet(member, role);
    return new CellFacet(served(read, Member.Type.ELEMENT, reads.composed()).getFirst());
  }

  @Override
  public Facet composedFacet(Name member, int index, RoleName role) {
    Objects.requireNonNull(member, "a composed facet read needs a member");
    Objects.requireNonNull(role, "a composed facet read needs a role");

    var read = new OfComposedFacet(member, role);
    List<SortedMap<Position, SetCell>> cells = served(read, Member.Type.ELEMENTS, reads.composed());
    return new CellFacet(cells.get(inRange(member, index, cells.size())));
  }

  @Override
  public Box box(Name member) {
    return value(member, Member.Type.BOX, Site.MemberValue.BoxValue.class).box();
  }

  @Override
  public long integer(Name member) {
    return value(member, Member.Type.INTEGER, Site.MemberValue.IntegerValue.class).value();
  }

  @Override
  public Rational number(Name member) {
    return value(member, Member.Type.NUMBER, Site.MemberValue.NumberValue.class).value();
  }

  @Override
  public List<Position> positions(Name member) {
    return value(member, Member.Type.POSITIONS, Site.MemberValue.PositionsValue.class).positions();
  }

  @Override
  public List<Long> integers(Name member) {
    return value(member, Member.Type.INTEGERS, Site.MemberValue.IntegersValue.class).values();
  }

  @Override
  public String resourceId(Name member) {
    return value(member, Member.Type.RESOURCE_ID, Site.MemberValue.ResourceIdValue.class).id();
  }

  /// What the engine gave a declared read, one value for each name of its member. A read the kind
  /// does not declare, or declares through a member of the other type, is a mistake of the caller,
  /// and a read through an optional member the design left out has no value: it refuses the
  /// element, and throws.
  ///
  /// @param type the type the read's member must have: `ELEMENT` for a call without an index and
  ///   `ELEMENTS` for one with
  /// @throws IllegalArgumentException when the kind declares no read of that type through the
  ///   member
  /// @throws IllegalStateException when the design left the member out
  private <R extends Read, T> List<T> served(R read, Member.Type type, Map<R, List<T>> given) {
    boolean declared =
        reads.declared().contains(read)
            && declared(read.member()).filter(found -> found.type() == type).isPresent();
    if (!declared) {
      throw new IllegalArgumentException(
          extension.kind() + " declares no read " + read + " through a " + type + " member");
    }

    List<T> values = given.get(read);
    if (values == null) {
      reads.log().refuse();
      throw new IllegalStateException(
          extension.kind() + " has no value for the optional member " + read.member().text());
    }

    return values;
  }

  /// The index, after checking that it names one of the items of a list.
  ///
  /// @throws IllegalArgumentException when the index is negative or not below the count
  private int inRange(Name member, int index, int count) {
    if (index < 0 || index >= count) {
      throw new IllegalArgumentException(
          extension.kind()
              + " holds no item "
              + index
              + " of "
              + member.text()
              + ", which has "
              + count);
    }

    return index;
  }

  /// The member the kind declares by the name, of any type and presence.
  private Optional<Member> declared(Name member) {
    return members.stream().filter(declared -> declared.name().equals(member)).findFirst();
  }

  /// The member the kind declares with the type.
  ///
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  private Member declared(Name member, Member.Type type) {
    Objects.requireNonNull(member, "a member needs a name");

    return declared(member)
        .filter(declared -> declared.type() == type)
        .orElseThrow(() ->
            new IllegalArgumentException(
                extension.kind() + " declares no " + type + " member " + member.text()));
  }

  /// The value of a member the kind declares with the type, which binding gave the variant of that
  /// type.
  ///
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the member is optional and the design left it out
  private <V extends Site.MemberValue> V value(Name member, Member.Type type, Class<V> variant) {
    return value(declared(member, type), variant);
  }

  /// The value of a declared member, which is absent only for an optional member the design left
  /// out. A required member is always bound, so its absence is an engine fault. A lowerer that
  /// reads the names of an optional element member the design left out is refused, since the
  /// element has no publisher to read.
  private <V extends Site.MemberValue> V value(Member declared, Class<V> variant) {
    String name = declared.name().text();
    Site.MemberValue value = extension.members().get(name);
    if (value == null && declared.presence() == Member.Presence.OPTIONAL) {
      if (declared.type() == Member.Type.ELEMENT || declared.type() == Member.Type.ELEMENTS) {
        reads.log().refuse();
      }
      throw new IllegalStateException(
          extension.kind() + " has no value for the optional member " + name);
    }
    if (value == null) {
      throw new EngineFault("bound-member-is-set", name + " was bound without a value");
    }

    return variant.cast(value);
  }

  /// A facet as a lowerer reads it: cells and their composed contents.
  ///
  /// @param cells the cells, from the bottom up
  private record CellFacet(SortedMap<Position, SetCell> cells) implements Facet {
    private CellFacet {
      cells = Collections.unmodifiableSortedMap(new TreeMap<>(cells));
    }

    @Override
    public boolean sets(Position at) {
      return cells.containsKey(Objects.requireNonNull(at, "a facet's cell needs a position"));
    }

    @Override
    public BlockState content(Position at) {
      SetCell cell = cells.get(Objects.requireNonNull(at, "a facet's cell needs a position"));
      if (cell == null) {
        throw new IllegalArgumentException("the facet does not hold " + at);
      }

      return new BlockState(cell.block(), cell.properties());
    }

    @Override
    public boolean isEmpty() {
      return cells.isEmpty();
    }

    @Override
    public Box bounds() {
      return Boxes.around(cells.keySet())
          .orElseThrow(() -> new IllegalStateException("an empty facet has no bounds"));
    }
  }
}
