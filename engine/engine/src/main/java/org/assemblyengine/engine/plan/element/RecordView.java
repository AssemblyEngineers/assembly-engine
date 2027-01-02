package org.assemblyengine.engine.plan.element;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;

/// One record of a member of type [Member.Type#RECORDS] as a lowerer reads it. Binding gave every
/// field the member declares a value of the field's type, except an optional field the record left
/// out, so a read fails only for a field the member does not declare with that type, or for an
/// optional field the record does not hold. A lowerer never holds this object: it crosses to a
/// component as a guarded proxy of [RecordValue].
///
/// @param kind the name of the element kind that declares the member, for a message
/// @param member the records member, which declares the fields
/// @param values the value binding accepted for each field the record holds, by name
/// @param presentation the field declarations that supply scalar fallbacks
/// @param settings the component's settings when this is an element's record
record RecordView(
    String kind,
    Member member,
    Map<String, Site.MemberValue> values,
    List<MemberPresentation.Declaration> presentation,
    Optional<SettingReads> settings)
    implements RecordValue {
  /// Copies the values.
  RecordView {
    values = Map.copyOf(values);
  }

  /// A record of a site setting has no declared defaults.
  RecordView(String kind, Member member, Map<String, Site.MemberValue> values) {
    this(kind, member, values, List.of(), Optional.empty());
  }

  @Override
  public long integerOrDefault(Member field) {
    DeclaredDefaults.check(member.fields(), field, Member.Type.INTEGER);
    if (values.get(field.name().text()) instanceof Site.MemberValue.IntegerValue(long written)) {
      return written;
    }
    return ((MemberPresentation.IntegerValue) DeclaredDefaults.require(presentation, field))
        .value();
  }

  @Override
  public Rational numberOrDefault(Member field) {
    DeclaredDefaults.check(member.fields(), field, Member.Type.NUMBER);
    if (values.get(field.name().text()) instanceof Site.MemberValue.NumberValue(Rational written)) {
      return written;
    }
    return ((MemberPresentation.NumberValue) DeclaredDefaults.require(presentation, field)).value();
  }

  @Override
  public int choiceOrDefault(Member field) {
    DeclaredDefaults.requireFixed(field);
    return field.choices().indexOf(choiceWordOrDefault(field).text());
  }

  @Override
  public Name choiceWordOrDefault(Member field) {
    DeclaredDefaults.check(member.fields(), field, Member.Type.CHOICE);
    String word =
        values.get(field.name().text()) instanceof Site.MemberValue.ChoiceValue(String written)
            ? written
            : ((MemberPresentation.ChoiceValue) DeclaredDefaults.require(presentation, field))
                .word();
    return new Name(word);
  }

  @Override
  public long integerOrSetting(Member field) {
    DeclaredDefaults.check(member.fields(), field, Member.Type.INTEGER);
    return values.get(field.name().text()) instanceof Site.MemberValue.IntegerValue(long written)
        ? written
        : inherited(field).integerOrDefault();
  }

  @Override
  public Rational numberOrSetting(Member field) {
    DeclaredDefaults.check(member.fields(), field, Member.Type.NUMBER);
    return values.get(field.name().text()) instanceof Site.MemberValue.NumberValue(Rational written)
        ? written
        : inherited(field).numberOrDefault();
  }

  @Override
  public int choiceOrSetting(Member field) {
    DeclaredDefaults.requireFixed(field);
    return field.choices().indexOf(choiceWordOrSetting(field).text());
  }

  @Override
  public Name choiceWordOrSetting(Member field) {
    DeclaredDefaults.check(member.fields(), field, Member.Type.CHOICE);
    return values.get(field.name().text())
            instanceof Site.MemberValue.ChoiceValue(String written)
        ? new Name(written)
        : inherited(field).choiceWordOrDefault();
  }

  private SettingView inherited(Member field) {
    Name name = DeclaredDefaults.inherited(presentation, field);
    return settings.orElseThrow().setting(name);
  }

  @Override
  public boolean has(Name field) {
    Objects.requireNonNull(field, "a field needs a name");

    boolean declaredOptional =
        member.fields().stream()
            .anyMatch(declared ->
                declared.name().equals(field) && declared.presence() == Member.Presence.OPTIONAL);
    if (!declaredOptional) {
      throw new IllegalArgumentException(
          kind + " declares no optional field " + field.text() + " of " + member.name().text());
    }

    return values.containsKey(field.text());
  }

  @Override
  public Rational number(Name field) {
    return value(field, Member.Type.NUMBER, Site.MemberValue.NumberValue.class).value();
  }

  @Override
  public Name element(Name field) {
    return new Name(value(field, Member.Type.ELEMENT, Site.MemberValue.ElementValue.class).name());
  }

  @Override
  public Name name(Name field) {
    return new Name(value(field, Member.Type.NAME, Site.MemberValue.NameValue.class).name());
  }

  @Override
  public Box box(Name field) {
    return value(field, Member.Type.BOX, Site.MemberValue.BoxValue.class).box();
  }

  @Override
  public long integer(Name field) {
    return value(field, Member.Type.INTEGER, Site.MemberValue.IntegerValue.class).value();
  }

  @Override
  public String resourceId(Name field) {
    return value(field, Member.Type.RESOURCE_ID, Site.MemberValue.ResourceIdValue.class).id();
  }

  @Override
  public int choice(Name field) {
    Member declared = declared(field, Member.Type.CHOICE);
    DeclaredDefaults.requireFixed(declared);
    return declared.choices().indexOf(choiceWord(field).text());
  }

  @Override
  public Name choiceWord(Name field) {
    Member declared = declared(field, Member.Type.CHOICE);
    return new Name(value(declared, Site.MemberValue.ChoiceValue.class).word());
  }

  /// The field the member declares with the type.
  ///
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no field of that name and type
  private Member declared(Name field, Member.Type type) {
    Objects.requireNonNull(field, "a field needs a name");

    return member.fields().stream()
        .filter(declared -> declared.name().equals(field) && declared.type() == type)
        .findFirst()
        .orElseThrow(() ->
            new IllegalArgumentException(
                kind
                    + " declares no "
                    + type
                    + " field "
                    + field.text()
                    + " of "
                    + member.name().text()));
  }

  private <V extends Site.MemberValue> V value(Name field, Member.Type type, Class<V> variant) {
    return value(declared(field, type), variant);
  }

  /// The value of a declared field, which every record holds once binding raised no finding unless
  /// the field is optional.
  ///
  /// @throws IllegalStateException when the field is optional and the record left it out
  private <V extends Site.MemberValue> V value(Member declared, Class<V> variant) {
    Site.MemberValue value = values.get(declared.name().text());
    if (value == null && declared.presence() == Member.Presence.OPTIONAL) {
      throw new IllegalStateException(
          kind + " has no value for the optional field " + declared.name().text());
    }
    if (value == null) {
      throw new EngineFault(
          "bound-field-is-set", declared.name().text() + " was bound without a value");
    }

    return variant.cast(value);
  }
}
