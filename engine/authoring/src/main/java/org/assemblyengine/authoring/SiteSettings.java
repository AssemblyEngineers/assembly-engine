package org.assemblyengine.authoring;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.solve.InheritanceObservations;
import org.assemblyengine.engine.solve.MemberDefaultObservations;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.Scalar;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.jspecify.annotations.Nullable;

/// The settings of an assembly as the worker gives them to a part. A solver reads a setting of any
/// group, where a lowerer reads its own component's group alone, and the group of a name is the one
/// a component the world uses registered. A group that only components the world does not use
/// register reads as the group of the first of them in code point order of id, with every setting
/// absent, as a lowerer of such a component reads its own.
public final class SiteSettings {
  /// A fallback's identity follows the registration, even for groups with a shared name.
  private record DefaultRead(String component, String setting) {
    private static final Comparator<DefaultRead> ORDER =
        Comparator.comparing(DefaultRead::component, CodePointOrder.INSTANCE)
            .thenComparing(DefaultRead::setting, CodePointOrder.INSTANCE);

    private JsonValue row(JsonValue value) {
      return new JsonArray(List.of(new JsonString(component), new JsonString(setting), value));
    }
  }

  private final List<Component> components;
  private final Map<String, Map<String, JsonValue>> blocks;
  private final Map<DefaultRead, JsonValue> observed =
      new ConcurrentSkipListMap<>(DefaultRead.ORDER);
  private final @Nullable MemberDefaultObservations memberDefaults;
  private final @Nullable InheritanceObservations inheritance;

  /// A locked component as the settings see it.
  ///
  /// @param id the component's id
  /// @param used whether the world's `uses` lists it
  /// @param group the group of settings it registered, if any
  public record Component(String id, boolean used, Optional<SettingsDeclaration> group) {
    /// Checks the parts.
    public Component {
      Objects.requireNonNull(id, "a component needs its id");
      Objects.requireNonNull(group, "a component needs its group, empty for none");
    }

    /// Whether it registered a group of the name.
    boolean registers(Name name) {
      return group.filter(declared -> declared.group().equals(name)).isPresent();
    }
  }

  /// The settings of an assembly.
  ///
  /// @param components the locked components
  /// @param blocks the value of each setting each of the assembly's blocks holds, by setting name,
  ///   by the name of the block's group
  public SiteSettings(List<Component> components, Map<String, Map<String, JsonValue>> blocks) {
    this.components = ordered(components);
    this.blocks = Map.copyOf(blocks);
    this.memberDefaults = null;
    this.inheritance = null;
  }

  /// The settings and fallback recorder shared by all elements of a solve.
  public SiteSettings(
      List<Component> components,
      Map<String, Map<String, JsonValue>> blocks,
      MemberDefaultObservations memberDefaults) {
    this.components = ordered(components);
    this.blocks = Map.copyOf(blocks);
    this.memberDefaults = Objects.requireNonNull(memberDefaults);
    this.inheritance = new InheritanceObservations();
  }

  Optional<MemberDefaultObservations> memberDefaults() {
    return Optional.ofNullable(memberDefaults);
  }

  /// {@return the inheritance rows from this solve, empty when it made no omitted scalar lookup}
  public Optional<JsonArray> observedInheritance() {
    var recorder = inheritance;
    return recorder == null ? Optional.empty() : recorder.observation();
  }

  /// An omitted member can inherit an absent setting, or have no inheritance declaration at all.
  void observeInheritance(
      InheritanceObservations.Slot slot, InheritanceObservations.Answer answer) {
    if (inheritance != null) inheritance.observe(slot, answer);
  }

  private static List<Component> ordered(List<Component> components) {
    return components.stream()
        .sorted(Comparator.comparing(Component::id, CodePointOrder.INSTANCE))
        .toList();
  }

  /// A setting of any group, as a solver reads it.
  ///
  /// @throws IllegalArgumentException when no locked component registers the group, two or more
  ///   components the world uses register it, or the group declares no such setting
  public Setting setting(Name group, Name setting) {
    Objects.requireNonNull(group, "a setting needs its group");
    Objects.requireNonNull(setting, "a setting needs its name");
    List<Component> registering =
        components.stream().filter(component -> component.registers(group)).toList();
    if (registering.isEmpty()) {
      throw new IllegalArgumentException(
          "no locked component registers the settings " + group.text());
    }
    List<Component> used = registering.stream().filter(Component::used).toList();
    if (used.size() > 1) {
      throw new IllegalArgumentException(
          "the settings "
              + group.text()
              + " are registered by more than one used component: "
              + used.stream().map(Component::id).toList());
    }

    Component owner = used.isEmpty() ? registering.getFirst() : used.getFirst();
    return read(owner, setting, used.isEmpty() ? null : blocks.get(group.text()));
  }

  /// A setting of a component's own group, as its lowerer reads it.
  ///
  /// @throws IllegalArgumentException when the component registered no group, or its group declares
  ///   no such setting
  public Setting own(String component, Name setting) {
    return ownSetting(component, setting);
  }

  /// The completed fallback lookups for the solve context's `settingDefaults` member. Share this
  /// instance across the problem and its elements. An empty array records that the solve made no
  /// fallback lookups, which is evidence older contexts do not carry.
  public JsonArray observedDefaults() {
    return new JsonArray(
        observed.entrySet().stream().map(row -> row.getKey().row(row.getValue())).toList());
  }

  /// Retains the choice word for callers with a different declaration order.
  WorkerSetting ownSetting(String component, Name setting) {
    Objects.requireNonNull(setting, "a setting needs its name");
    Component owner =
        components.stream()
            .filter(candidate -> candidate.id().equals(component))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("no component " + component));
    Name group =
        owner
            .group()
            .orElseThrow(() -> new IllegalArgumentException(component + " registered no settings"))
            .group();
    // A component the world does not use has no block of its own, whatever block shares its name.
    return read(owner, setting, owner.used() ? blocks.get(group.text()) : null);
  }

  /// The setting a component's group declares, read from a block or from none.
  private WorkerSetting read(
      Component owner, Name setting, @Nullable Map<String, JsonValue> block) {
    SettingsDeclaration declaration = owner.group().orElseThrow();
    Member member =
        declaration.members().stream()
            .filter(candidate -> candidate.name().equals(setting))
            .findFirst()
            .orElseThrow(() ->
                new IllegalArgumentException(
                    "the settings "
                        + declaration.group().text()
                        + " declare no setting "
                        + setting.text()));
    return new WorkerSetting(
        declaration, member, block, fallback -> observeDefault(owner, member, fallback));
  }

  /// Required settings cannot have a registered default. For optional settings, a caught
  /// missing-default exception can affect the solve just as a returned value can.
  private void observeDefault(Component owner, Member member, @Nullable Scalar fallback) {
    if (member.presence() == Member.Presence.OPTIONAL) {
      observed.computeIfAbsent(
          new DefaultRead(owner.id(), member.name().text()),
          _ -> fallback == null ? JsonNull.NULL : encodeDefault(fallback));
    }
  }

  /// Uses the same scalar representation as captured group presentation. A choice word stays
  /// meaningful for both the setting's own choice order and the order of a member inheriting it.
  private static JsonValue encodeDefault(Scalar scalar) {
    return switch (scalar) {
      case MemberPresentation.IntegerValue(long value) -> new JsonInteger(value);
      case MemberPresentation.ChoiceValue(String word) -> new JsonString(word);
      case MemberPresentation.NumberValue(var value) ->
          new JsonString(
              value.denominator() == 1
                  ? Long.toString(value.numerator())
                  : value.numerator() + "/" + value.denominator());
      case MemberPresentation.ElementValue _, MemberPresentation.DataFileValue _ ->
          throw new IllegalStateException("a setting names no element and no file");
    };
  }
}
