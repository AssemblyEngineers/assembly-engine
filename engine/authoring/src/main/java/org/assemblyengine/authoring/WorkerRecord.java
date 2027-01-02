package org.assemblyengine.authoring;

import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.InheritanceObservations.Slot;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;

/// One record of a member or setting of type `RECORDS`, read field by field as a lowerer reads it.
final class WorkerRecord implements RecordValue {
  private final Member member;
  private final JsonValue record;
  private final Map<String, JsonObject> presentation;
  private final @Nullable WorkerElement owner;
  private final int index;

  /// A record of the member, as an object with one member for each field.
  WorkerRecord(Member member, JsonValue record, Map<String, JsonObject> presentation) {
    this(member, record, presentation, null, 0);
  }

  /// A record of an element member that may inherit a setting of its component.
  WorkerRecord(
      Member member,
      JsonValue record,
      Map<String, JsonObject> presentation,
      @Nullable WorkerElement owner,
      int index) {
    this.member = member;
    this.record = record;
    this.presentation = presentation;
    this.owner = owner;
    this.index = index;
  }

  @Override
  public long integerOrDefault(Member field) {
    return withDefault(field, Member.Type.INTEGER, Values::integer);
  }

  @Override
  public Rational numberOrDefault(Member field) {
    return withDefault(field, Member.Type.NUMBER, Values::number);
  }

  @Override
  public int choiceOrDefault(Member field) {
    Values.requireFixed(field);
    return withDefault(field, Member.Type.CHOICE, Values::choice);
  }

  @Override
  public Name choiceWordOrDefault(Member field) {
    return withDefault(field, Member.Type.CHOICE, Values::choiceWord);
  }

  @Override
  public long integerOrSetting(Member field) {
    JsonValue written = written(field, Member.Type.INTEGER);
    return written == null
        ? inherited(field, WorkerSetting::integerOrDefault)
        : Values.integer(field, written);
  }

  @Override
  public Rational numberOrSetting(Member field) {
    JsonValue written = written(field, Member.Type.NUMBER);
    return written == null
        ? inherited(field, WorkerSetting::numberOrDefault)
        : Values.number(field, written);
  }

  @Override
  public int choiceOrSetting(Member field) {
    Values.requireFixed(field);
    return field.choices().indexOf(choiceWordOrSetting(field).text());
  }

  @Override
  public Name choiceWordOrSetting(Member field) {
    JsonValue written = written(field, Member.Type.CHOICE);
    return written == null
        ? inherited(field, WorkerSetting::choiceWordOrDefault)
        : Values.choiceWord(field, written);
  }

  /// Only a record of an element can inherit a setting, through that element's component.
  private <T> T inherited(Member field, Function<WorkerSetting, T> read) {
    var element = owner;
    if (element == null)
      throw new IllegalArgumentException(field.name().text() + " inherits no setting");
    var slot = new Slot(element.name().text(), member.name().text(), index, field.name().text());
    return element.inherited(field, slot, facts(field), read);
  }

  /// Selects a written field or a fallback from this records member's presentation.
  private <T> T withDefault(Member field, Member.Type type, BiFunction<Member, JsonValue, T> read) {
    JsonValue written = written(field, type);
    if (written != null) return read.apply(field, written);
    var facts = facts(field);
    return owner == null
        ? read.apply(field, Values.defaultValue(field, facts))
        : owner.registeredDefault(field, member.name(), facts, read);
  }

  private JsonObject facts(Member field) {
    return presentation.getOrDefault(
        field.name().text(), EditorResult.MemberPresentation.EMPTY.facts());
  }

  /// Determines whether a valid field declaration has a value in the record.
  private @Nullable JsonValue written(Member field, Member.Type type) {
    Values.checkDeclaration(member.fields(), field, type);
    String name = field.name().text();
    if (!(record instanceof JsonObject(var fields))) {
      throw new IllegalArgumentException(member.name().text() + " does not hold a record");
    }
    return fields.get(name);
  }

  @Override
  public boolean has(Name field) {
    Objects.requireNonNull(field, "a field needs a name");
    boolean declaredOptional =
        member.fields().stream()
            .anyMatch(candidate ->
                candidate.name().equals(field) && candidate.presence() == Member.Presence.OPTIONAL);
    if (!declaredOptional) {
      throw new IllegalArgumentException(
          member.name().text() + " declares no optional field " + field.text());
    }
    return record instanceof JsonObject(var fields) && fields.containsKey(field.text());
  }

  @Override
  public Rational number(Name field) {
    return read(field, Member.Type.NUMBER, Values::number);
  }

  @Override
  public Name element(Name field) {
    return read(field, Member.Type.ELEMENT, Values::name);
  }

  @Override
  public Name name(Name field) {
    return read(field, Member.Type.NAME, Values::name);
  }

  @Override
  public Box box(Name field) {
    return read(field, Member.Type.BOX, Values::box);
  }

  @Override
  public long integer(Name field) {
    return read(field, Member.Type.INTEGER, Values::integer);
  }

  @Override
  public String resourceId(Name field) {
    return read(field, Member.Type.RESOURCE_ID, Values::string);
  }

  @Override
  public int choice(Name field) {
    return read(field, Member.Type.CHOICE, Values::choice);
  }

  @Override
  public Name choiceWord(Name field) {
    return read(field, Member.Type.CHOICE, Values::choiceWord);
  }

  /// Reads a field the member declares with the type. A record holds every required field, and an
  /// optional field it left out has no value.
  private <T> T read(Name field, Member.Type type, BiFunction<Member, JsonValue, T> reader) {
    Objects.requireNonNull(field, "a field needs a name");
    Member declared =
        member.fields().stream()
            .filter(candidate -> candidate.name().equals(field) && candidate.type() == type)
            .findFirst()
            .orElseThrow(() ->
                new IllegalArgumentException(
                    member.name().text() + " declares no field " + field.text() + " of " + type));
    if (record instanceof JsonObject(var fields)) {
      JsonValue value = fields.get(field.text());
      if (value != null) {
        return reader.apply(declared, value);
      }
    }
    if (declared.presence() == Member.Presence.OPTIONAL) {
      throw new IllegalStateException(
          "a record of "
              + member.name().text()
              + " has no value for the optional field "
              + field.text());
    }
    throw new IllegalArgumentException(
        "a record of " + member.name().text() + " holds no field " + field.text());
  }
}
