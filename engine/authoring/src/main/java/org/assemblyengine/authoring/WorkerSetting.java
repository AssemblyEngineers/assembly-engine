package org.assemblyengine.authoring;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.solve.InheritanceObservations.Source;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.Scalar;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// One setting as the worker gives it to a part: the value the assembly's block of its group holds,
/// read as a lowerer reads a setting of its own group. A typed read checks the type before any
/// check of absence. A required setting has no `has`, since a written block holds it, and its read
/// when the assembly writes no block of the group throws an [IllegalStateException] whose message
/// is the setting's name, ` in settings ` and the group's name, the words that name the block to
/// write.
final class WorkerSetting implements Setting {
  private final Name group;
  private final Member member;
  private final boolean blockWritten;
  private final @Nullable JsonValue value;
  private final SettingsDeclaration declaration;
  private final Consumer<@Nullable Scalar> observeFallback;

  /// A setting of a group.
  ///
  /// @param block the value of each setting the assembly's block of the group holds, by name, or
  ///   null when the assembly writes no block of the group that the setting is read from
  WorkerSetting(
      SettingsDeclaration declaration,
      Member member,
      @Nullable Map<String, JsonValue> block,
      Consumer<@Nullable Scalar> observeFallback) {
    this.declaration = declaration;
    this.group = declaration.group();
    this.member = member;
    this.blockWritten = block != null;
    this.value = block == null ? null : block.get(member.name().text());
    this.observeFallback = observeFallback;
  }

  @Override
  public boolean has() {
    if (member.presence() == Member.Presence.REQUIRED) {
      throw new IllegalArgumentException(
          member.name().text() + " in settings " + group.text() + " is required, so it is held");
    }
    return value != null;
  }

  /// The component's registered group, even where a different group shares this setting name.
  Source source(String component) {
    return new Source(component, group.text(), member.name().text());
  }

  @Override
  public Box box() {
    return read(Member.Type.BOX, Values::box);
  }

  @Override
  public long integer() {
    return read(Member.Type.INTEGER, Values::integer);
  }

  @Override
  public long integerOrDefault() {
    return value != null
        ? integer()
        : ((MemberPresentation.IntegerValue) fallback(Member.Type.INTEGER)).value();
  }

  @Override
  public String resourceId() {
    return read(Member.Type.RESOURCE_ID, Values::string);
  }

  @Override
  public List<Position> positions() {
    return read(Member.Type.POSITIONS, Values::positions);
  }

  @Override
  public List<Long> integers() {
    return read(Member.Type.INTEGERS, Values::integers);
  }

  @Override
  public int choice() {
    return read(Member.Type.CHOICE, Values::choice);
  }

  @Override
  public int choiceOrDefault() {
    Values.requireFixed(member);
    return member.choices().indexOf(choiceWordOrDefault().text());
  }

  /// Reads the word itself so inheriting declarations can use their own order.
  @Override
  public Name choiceWord() {
    return read(Member.Type.CHOICE, Values::choiceWord);
  }

  @Override
  public Name choiceWordOrDefault() {
    return value != null
        ? choiceWord()
        : new Name(((MemberPresentation.ChoiceValue) fallback(Member.Type.CHOICE)).word());
  }

  @Override
  public Rational number() {
    return read(Member.Type.NUMBER, Values::number);
  }

  @Override
  public Rational numberOrDefault() {
    return value != null
        ? number()
        : ((MemberPresentation.NumberValue) fallback(Member.Type.NUMBER)).value();
  }

  @Override
  public int count() {
    return read(Member.Type.RECORDS, Values::array).size();
  }

  @Override
  public RecordValue record(int index) {
    List<JsonValue> records = read(Member.Type.RECORDS, Values::array);
    return new WorkerRecord(member, records.get(Values.index(index, records.size())), Map.of());
  }

  /// Resolves a typed fallback from the registered declaration.
  private MemberPresentation.Scalar fallback(Member.Type type) {
    Values.checkDeclaration(declaration.members(), member, type);
    var registered =
        declaration.presentation().members().stream()
            .filter(entry -> entry.member().equals(member))
            .findFirst()
            .flatMap(entry -> entry.facts().defaultValue());
    observeFallback.accept(registered.orElse(null));
    return registered.orElseThrow(
        () -> new IllegalArgumentException(member.name().text() + " has no registered default"));
  }

  /// Reads the value as its type, refusing another type before any check of absence.
  private <T> T read(Member.Type type, BiFunction<Member, JsonValue, T> reader) {
    if (member.type() != type) {
      throw new IllegalArgumentException(
          member.name().text() + " in settings " + group.text() + " is of type " + member.type());
    }
    JsonValue held = value;
    if (held != null) {
      return reader.apply(member, held);
    }
    if (member.presence() == Member.Presence.REQUIRED && !blockWritten) {
      throw new IllegalStateException(member.name().text() + " in settings " + group.text());
    }
    throw new IllegalStateException(
        "the assembly gives "
            + member.name().text()
            + " in settings "
            + group.text()
            + " no value");
  }
}
