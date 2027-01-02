package org.assemblyengine.engine.plan.element;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// One setting of an element's group as its lowerer, its rules and its report contributors read it.
/// A component never holds this object: it crosses to the component as a guarded proxy of
/// [Setting].
///
/// A read of a required setting the site gave no value refuses the element, and the refusal is
/// recorded before the read throws. Binding gives every required setting a value when the site
/// wrote a block for the group, so that happens only when it wrote none.
///
/// @param reads the element's reads of its group
/// @param declared the setting as the group declares it
/// @param value the value the site's block holds for it, empty when it holds none
record SettingView(SettingReads reads, Member declared, Optional<Site.MemberValue> value)
    implements Setting {
  @Override
  public boolean has() {
    if (declared.presence() == Member.Presence.REQUIRED) {
      throw new IllegalArgumentException(
          "settings " + reads.group() + " declares " + name() + " as required");
    }

    return value.isPresent();
  }

  @Override
  public Box box() {
    return held(Member.Type.BOX, Site.MemberValue.BoxValue.class).box();
  }

  @Override
  public long integer() {
    return held(Member.Type.INTEGER, Site.MemberValue.IntegerValue.class).value();
  }

  @Override
  public long integerOrDefault() {
    if (value.isPresent()) return integer();
    return fallback(Member.Type.INTEGER, MemberPresentation.IntegerValue.class).value();
  }

  @Override
  public String resourceId() {
    return held(Member.Type.RESOURCE_ID, Site.MemberValue.ResourceIdValue.class).id();
  }

  @Override
  public List<Position> positions() {
    return held(Member.Type.POSITIONS, Site.MemberValue.PositionsValue.class).positions();
  }

  @Override
  public List<Long> integers() {
    return held(Member.Type.INTEGERS, Site.MemberValue.IntegersValue.class).values();
  }

  @Override
  public int choice() {
    DeclaredDefaults.requireFixed(declared);
    return declared.choices().indexOf(choiceWord().text());
  }

  @Override
  public Name choiceWord() {
    return new Name(held(Member.Type.CHOICE, Site.MemberValue.ChoiceValue.class).word());
  }

  @Override
  public int choiceOrDefault() {
    DeclaredDefaults.requireFixed(declared);
    return declared.choices().indexOf(choiceWordOrDefault().text());
  }

  /// Reads a choice word for a member that may order its choices differently from this setting.
  @Override
  public Name choiceWordOrDefault() {
    return value.isPresent()
        ? choiceWord()
        : new Name(fallback(Member.Type.CHOICE, MemberPresentation.ChoiceValue.class).word());
  }

  @Override
  public Rational number() {
    return held(Member.Type.NUMBER, Site.MemberValue.NumberValue.class).value();
  }

  @Override
  public Rational numberOrDefault() {
    if (value.isPresent()) return number();
    return fallback(Member.Type.NUMBER, MemberPresentation.NumberValue.class).value();
  }

  @Override
  public int count() {
    return held(Member.Type.RECORDS, Site.MemberValue.RecordsValue.class).records().size();
  }

  @Override
  public RecordValue record(int index) {
    // The value comes first, so an absent list throws before the index is looked at.
    var records = held(Member.Type.RECORDS, Site.MemberValue.RecordsValue.class).records();
    if (index < 0 || index >= records.size()) {
      throw new IllegalArgumentException(
          "settings "
              + reads.group()
              + " holds no record "
              + index
              + " of "
              + name()
              + ", which has "
              + records.size());
    }

    return new RecordView("settings " + reads.group(), declared, records.get(index));
  }

  private String name() {
    return declared.name().text();
  }

  /// The value of the setting, which has the type the method reads.
  ///
  /// @throws IllegalArgumentException when the setting is of another type, which comes before any
  ///   check of absence
  /// @throws IllegalStateException when the site gave the setting no value
  private <V extends Site.MemberValue> V held(Member.Type type, Class<V> variant) {
    if (declared.type() != type) {
      throw new IllegalArgumentException(
          "settings " + reads.group() + " declares " + name() + " as " + declared.type());
    }
    if (value.isEmpty()) {
      throw absent();
    }

    return variant.cast(value.get());
  }

  /// Resolves a typed fallback without recording an ordinary missing-value refusal.
  private <S extends MemberPresentation.Scalar> S fallback(Member.Type type, Class<S> variant) {
    DeclaredDefaults.check(reads.declared(), declared, type);
    return variant.cast(DeclaredDefaults.require(reads.presentation().members(), declared));
  }

  /// The exception a read of a setting without a value throws. A required setting without a value
  /// refuses the element, and the refusal is recorded before the exception reaches the component.
  private IllegalStateException absent() {
    var absent =
        new IllegalStateException("settings " + reads.group() + " has no value for " + name());
    if (declared.presence() == Member.Presence.REQUIRED) {
      String named = name() + " in settings " + reads.group();
      reads.refusals().refuse(reads.element(), named, absent);
      reads.log().refuseSetting(named);
    }

    return absent;
  }
}
