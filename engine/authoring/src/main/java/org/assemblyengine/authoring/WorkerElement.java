package org.assemblyengine.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.assemblyengine.authoring.kernel.KernelElement;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.solve.InheritanceObservations;
import org.assemblyengine.engine.solve.InheritanceObservations.Source;
import org.assemblyengine.engine.solve.MemberDefaultObservations.Slot;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// An element as the worker gives it to a tool or a solver. It reads members, its own component's
/// settings, element names, data files and digests as a lowerer's element does: a read of a member
/// the kind does not declare with the read's type throws an [IllegalArgumentException], and a read
/// of a member the element does not hold an [IllegalStateException]. No plan runs in the worker, so
/// a read of a feature, a facet or a composed facet throws an [IllegalStateException].
///
/// A peer of the target is one without its files. It has no data file member, and a read of a file,
/// of a kit or of a digest through a member throws as one of a member the element does not hold,
/// whether or not the element or its kind's default names a file. What a saved solve records of a
/// peer is its own digest, which covers neither.
final class WorkerElement implements KernelElement {
  private final ElementValues values;
  private final SiteSettings settings;
  private final Runnable digestRead;
  private final Access files;
  private final Runnable forbiddenRead;

  /// What the reader of an element may learn of its files.
  enum Access {
    /// The target, a named element and an element a tool session reads.
    FILES,
    /// A peer of the target.
    NO_FILES,
    /// A values-only reference permits design reads but refuses any attempt to read a file.
    VALUES_ONLY
  }

  /// Reads the captured values, running `digestRead` each time the element's digest is read.
  WorkerElement(ElementValues values, SiteSettings settings, Runnable digestRead, Access files) {
    this(values, settings, digestRead, files, () -> {});
  }

  /// Remember a denied file read even when the solver catches its exception.
  WorkerElement(
      ElementValues values,
      SiteSettings settings,
      Runnable digestRead,
      Access files,
      Runnable forbiddenRead) {
    this.values = values;
    this.settings = settings;
    this.digestRead = digestRead;
    this.files = files;
    this.forbiddenRead = forbiddenRead;
  }

  @Override
  public List<Member> members() {
    return values.members();
  }

  @Override
  public Name name() {
    return values.name();
  }

  @Override
  public long integerOrDefault(Member member) {
    return withDefault(member, Member.Type.INTEGER, Values::integer);
  }

  @Override
  public Rational numberOrDefault(Member member) {
    return withDefault(member, Member.Type.NUMBER, Values::number);
  }

  @Override
  public int choiceOrDefault(Member member) {
    Values.requireFixed(member);
    return withDefault(member, Member.Type.CHOICE, Values::choice);
  }

  @Override
  public Name choiceWordOrDefault(Member member) {
    return withDefault(member, Member.Type.CHOICE, Values::choiceWord);
  }

  @Override
  public Name elementOrDefault(Member member) {
    Values.checkDeclaration(values.members(), member, Member.Type.ELEMENT);
    return Values.name(member, namedOrDefault(member));
  }

  @Override
  public ByteBuffer dataFileOrDefault(Member member) {
    Values.checkDeclaration(values.members(), member, Member.Type.DATA_FILE);
    withhold(member.name().text());
    namedOrDefault(member);
    return file(member);
  }

  @Override
  public Kit kitOrDefault(Member member) {
    Values.checkDeclaration(values.members(), member, Member.Type.DATA_FILE);
    requireKit(member);
    withhold(member.name().text());
    namedOrDefault(member);
    return heldKit(member);
  }

  /// What the element names through a member: what it holds, or else the registered default.
  private JsonValue namedOrDefault(Member member) {
    String name = member.name().text();
    JsonValue written = values.values().get(name);
    if (written != null) {
      return written;
    }
    var facts = values.presentation().member(name).facts();
    // A lookup is recorded before it can be refused, since a solver can catch the refusal.
    observeDefault(member, null, facts);
    return Values.defaultValue(member, facts);
  }

  /// Makes way for a digest through a member, which covers the default of one left out. A member
  /// with no default is refused as one left out. A solved file has none to record.
  private void follow(Member member) {
    String name = member.name().text();
    if (values.values().containsKey(name) || member.dataFileKind() == Member.DataFileKind.SOLVED) {
      held(member);
      return;
    }
    var facts = values.presentation().member(name).facts();
    observeDefault(member, null, facts);
    if (!facts.members().containsKey("default")) {
      held(member);
    }
  }

  @Override
  public long integerOrSetting(Member member) {
    Values.checkDeclaration(values.members(), member, Member.Type.INTEGER);
    JsonValue written = values.values().get(member.name().text());
    return written == null
        ? inherited(member, WorkerSetting::integerOrDefault)
        : Values.integer(member, written);
  }

  @Override
  public Rational numberOrSetting(Member member) {
    Values.checkDeclaration(values.members(), member, Member.Type.NUMBER);
    JsonValue written = values.values().get(member.name().text());
    return written == null
        ? inherited(member, WorkerSetting::numberOrDefault)
        : Values.number(member, written);
  }

  @Override
  public int choiceOrSetting(Member member) {
    Values.requireFixed(member);
    return member.choices().indexOf(choiceWordOrSetting(member).text());
  }

  @Override
  public Name choiceWordOrSetting(Member member) {
    Values.checkDeclaration(values.members(), member, Member.Type.CHOICE);
    JsonValue written = values.values().get(member.name().text());
    return written == null
        ? inherited(member, WorkerSetting::choiceWordOrDefault)
        : Values.choiceWord(member, written);
  }

  /// The member path stops at its name, unlike a field path in a records member.
  private <T> T inherited(Member member, Function<WorkerSetting, T> read) {
    String name = member.name().text();
    var slot = new InheritanceObservations.Slot(values.name().text(), name);
    return inherited(member, slot, values.presentation().member(name).facts(), read);
  }

  /// Observe the result even if the solver catches a refusal. The source becomes known before the
  /// typed read, so an absent setting stays distinct from a member that inherits nothing.
  <T> T inherited(
      Member member,
      InheritanceObservations.Slot slot,
      JsonObject facts,
      Function<WorkerSetting, T> read) {
    Optional<Source> source = Optional.empty();
    JsonValue value = JsonNull.NULL;
    try {
      var setting = settings.ownSetting(values.component(), Values.inheritedName(member, facts));
      source = Optional.of(setting.source(values.component()));
      T result = read.apply(setting);
      value = encode(member, facts, result);
      return result;
    } finally {
      settings.observeInheritance(
          slot, new InheritanceObservations.Answer(member.type(), source, value));
    }
  }

  /// The answer has the member's choice order and the exact fraction returned to the solver.
  private static JsonValue encode(Member member, JsonObject facts, Object value) {
    return switch (value) {
      case Long integer -> new JsonInteger(integer);
      case Name choice ->
          org.assemblyengine.engine.solve.SavedChoice.observed(member.choices(), facts, choice.text());
      case Rational number ->
          new JsonArray(
              List.of(new JsonInteger(number.numerator()), new JsonInteger(number.denominator())));
      default -> throw new IllegalArgumentException("unsupported inherited value");
    };
  }

  /// Selects a written value or a fallback from the kind in the retained binding.
  private <T> T withDefault(
      Member member, Member.Type type, BiFunction<Member, JsonValue, T> read) {
    Values.checkDeclaration(values.members(), member, type);
    String name = member.name().text();
    JsonValue written = values.values().get(name);
    if (written != null) {
      return read.apply(member, written);
    }
    var facts = values.presentation().member(name).facts();
    return registeredDefault(member, null, facts, read);
  }

  /// A solver can catch a missing-default refusal and finish. A present value goes through the
  /// typed reader first, preserving its validation and exception.
  <T> T registeredDefault(
      Member scalar,
      @Nullable Name records,
      JsonObject facts,
      BiFunction<Member, JsonValue, T> read) {
    if (!facts.members().containsKey("default")) {
      observeDefault(scalar, records, facts);
    }
    T value = read.apply(scalar, Values.defaultValue(scalar, facts));
    observeDefault(scalar, records, facts);
    return value;
  }

  /// Every record instance reaches the same registered field through its records member.
  private void observeDefault(Member scalar, @Nullable Name records, JsonObject facts) {
    if (scalar.presence() == Member.Presence.OPTIONAL) {
      settings
          .memberDefaults()
          .ifPresent(observations -> {
            String element = values.name().text();
            var slot =
                records == null
                    ? new Slot(element, scalar.name().text(), Optional.empty())
                    : new Slot(element, records.text(), Optional.of(scalar.name().text()));
            observations.observe(slot, scalar.type().name(), scalar.choices(), facts);
          });
    }
  }

  @Override
  public boolean has(Name member) {
    Member declared = declared(member);
    // A peer holds no data file, a required one included.
    if (files != Access.FILES && declared.type() == Member.Type.DATA_FILE) return false;
    if (declared.presence() == Member.Presence.REQUIRED) {
      throw new IllegalArgumentException(
          member.text() + " is required, so " + values.name().text() + " holds it");
    }
    return values.values().containsKey(member.text());
  }

  @Override
  public Box box(Name member) {
    return read(member, Member.Type.BOX, Values::box);
  }

  @Override
  public long integer(Name member) {
    return read(member, Member.Type.INTEGER, Values::integer);
  }

  @Override
  public List<Position> positions(Name member) {
    return read(member, Member.Type.POSITIONS, Values::positions);
  }

  @Override
  public List<Long> integers(Name member) {
    return read(member, Member.Type.INTEGERS, Values::integers);
  }

  @Override
  public String resourceId(Name member) {
    return read(member, Member.Type.RESOURCE_ID, Values::string);
  }

  @Override
  public int choice(Name member) {
    return read(member, Member.Type.CHOICE, Values::choice);
  }

  @Override
  public Name choiceWord(Name member) {
    return read(member, Member.Type.CHOICE, Values::choiceWord);
  }

  @Override
  public int count(Name member) {
    Member declared = declared(member);
    if (declared.type() != Member.Type.RECORDS && declared.type() != Member.Type.ELEMENTS) {
      throw new IllegalArgumentException(member.text() + " is of type " + declared.type());
    }
    return Values.array(declared, held(declared)).size();
  }

  @Override
  public RecordValue record(Name member, int index) {
    Member declared = typed(member, Member.Type.RECORDS);
    List<JsonValue> records = Values.array(declared, held(declared));
    var fields = values.presentation().member(member.text()).fields();
    return new WorkerRecord(
        declared, records.get(Values.index(index, records.size())), fields, this, index);
  }

  @Override
  public Rational number(Name member) {
    return read(member, Member.Type.NUMBER, Values::number);
  }

  @Override
  public Setting setting(Name setting) {
    return settings.own(values.component(), Objects.requireNonNull(setting, "a setting's name"));
  }

  @Override
  public Name element(Name member) {
    return read(member, Member.Type.ELEMENT, Values::name);
  }

  @Override
  public Name name(Name member) {
    return read(member, Member.Type.NAME, Values::name);
  }

  @Override
  public Name element(Name member, int index) {
    Member declared = typed(member, Member.Type.ELEMENTS);
    List<JsonValue> names = Values.array(declared, held(declared));
    return Values.name(declared, names.get(Values.index(index, names.size())));
  }

  @Override
  public ByteBuffer dataFile(Name member) {
    Member declared = typed(member, Member.Type.DATA_FILE);
    withhold(member.text());
    held(declared);
    return file(declared);
  }

  @Override
  public ByteBuffer dataFileDigest(Name member) {
    Member declared = typed(member, Member.Type.DATA_FILE);
    withhold(member.text());
    follow(declared);
    return ByteBuffer.wrap(Engine.dataFileDigest(file(declared))).asReadOnlyBuffer();
  }

  /// The bytes the worker was given for a data file member, or for its default.
  private ByteBuffer file(Member member) {
    String name = member.name().text();
    ByteBuffer bytes = values.dataFiles().get(name);
    if (bytes == null) {
      throw new IllegalStateException("the worker was not given the file of " + name);
    }
    if (member.dataFileKind() == Member.DataFileKind.SOLVED) {
      ByteBuffer copy = bytes.duplicate();
      byte[] file = new byte[copy.remaining()];
      copy.get(file);
      return Engine.solvedPayload(file, name);
    }
    return bytes.duplicate();
  }

  @Override
  public Kit kit(Name member) {
    Member declared = typed(member, Member.Type.DATA_FILE);
    requireKit(declared);
    withhold(member.text());
    held(declared);
    return heldKit(declared);
  }

  /// Refuses a kit read through a data file member that names no kit.
  private void requireKit(Member member) {
    if (member.dataFileKind() != Member.DataFileKind.KIT) {
      throw new IllegalArgumentException(
          "the kind of "
              + values.name().text()
              + " declares no kit member "
              + member.name().text());
    }
  }

  /// The values of an element are given only with the kit of each kit member it names.
  private Kit heldKit(Member member) {
    return Objects.requireNonNull(
        values.kits().get(member.name().text()), "a named kit member has a kit");
  }

  @Override
  public ByteBuffer digest() {
    digestRead.run();
    return values.digest().duplicate();
  }

  @Override
  public ByteBuffer digestOf(Name member) {
    Member declared = digested(member);
    if (declared.type() != Member.Type.ELEMENT) {
      throw new IllegalArgumentException(member.text() + " holds a list of names");
    }
    withhold(member.text());
    follow(declared);
    return digests(member).getFirst().duplicate();
  }

  @Override
  public ByteBuffer digestOf(Name member, int index) {
    Member declared = digested(member);
    if (declared.type() != Member.Type.ELEMENTS) {
      throw new IllegalArgumentException(member.text() + " holds one name");
    }
    withhold(member.text());
    held(declared);
    List<ByteBuffer> digests = digests(member);
    return digests.get(Values.index(index, digests.size())).duplicate();
  }

  @Override
  public Value feature(Name member, Name feature) {
    throw noPlan(member, feature.text());
  }

  @Override
  public Value feature(Name member, int index, Name feature) {
    throw noPlan(member, feature.text());
  }

  @Override
  public Facet facet(Name member, RoleName role) {
    throw noPlan(member, role.text());
  }

  @Override
  public Facet facet(Name member, int index, RoleName role) {
    throw noPlan(member, role.text());
  }

  @Override
  public Facet composedFacet(Name member, RoleName role) {
    throw noPlan(member, role.text());
  }

  @Override
  public Facet composedFacet(Name member, int index, RoleName role) {
    throw noPlan(member, role.text());
  }

  /// Reads a member of a type, refusing another type before any check of absence.
  private <T> T read(Name member, Member.Type type, BiFunction<Member, JsonValue, T> reader) {
    Member declared = typed(member, type);
    return reader.apply(declared, held(declared));
  }

  /// The member the kind declares with the type.
  private Member typed(Name member, Member.Type type) {
    Member declared = declared(member);
    if (declared.type() != type) {
      throw new IllegalArgumentException(member.text() + " is of type " + declared.type());
    }
    return declared;
  }

  /// The member the kind declares under the name.
  private Member declared(Name member) {
    Objects.requireNonNull(member, "a member's name");
    return values.members().stream()
        .filter(candidate -> candidate.name().equals(member))
        .findFirst()
        .orElseThrow(() ->
            new IllegalArgumentException(
                "the kind of " + values.name().text() + " declares no " + member.text()));
  }

  /// The value of a member the element holds.
  private JsonValue held(Member member) {
    JsonValue value = values.values().get(member.name().text());
    if (value == null) {
      throw leftOut(member.name().text());
    }
    return value;
  }

  /// Refuses a read that a peer's files would decide.
  private void withhold(String member) {
    if (files == Access.VALUES_ONLY) {
      forbiddenRead.run();
      throw new IllegalArgumentException("Cannot read " + member + " through a values-only member");
    }
    if (files == Access.NO_FILES) throw leftOut(member);
  }

  private IllegalStateException leftOut(String member) {
    return new IllegalStateException(values.name().text() + " leaves out " + member);
  }

  /// An element member whose digest the kind reads.
  private Member digested(Name member) {
    Member declared = declared(member);
    if (!values.digests().containsKey(member.text())) {
      throw new IllegalArgumentException("the kind reads no digest through " + member.text());
    }
    return declared;
  }

  /// The digests of the elements an element member names, which the worker was given for each.
  private List<ByteBuffer> digests(Name member) {
    List<ByteBuffer> digests = values.digests().get(member.text());
    if (digests == null || digests.isEmpty()) {
      throw new IllegalStateException("the worker was not given the digests of " + member.text());
    }
    return digests;
  }

  /// The refusal of a read that needs a plan, which never runs in the worker.
  private static IllegalStateException noPlan(Name member, String what) {
    Objects.requireNonNull(member, "a member's name");
    return new IllegalStateException(
        "no plan runs in the worker, so " + what + " through " + member.text() + " is not read");
  }
}
