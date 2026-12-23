package org.assemblyengine.engine.plan.lower;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.read.Value;

/// Checks what a kind's lowerer gave before [Lowering] resolves it: that every part has a role the
/// kind's component registered, that no two marks and no two slots share a name, that no part gives
/// a payload text the plan cannot use, and that the forms publish the kind's declared features.
///
/// A lowerer that breaks one of these rules is an extension fault, not a problem in a design, so
/// the element gets a finding of `AE3003` and the plan goes on. Its cause is the rule the earliest
/// form breaks, and a declared feature that no form gives only when no form breaks a rule. A form
/// that breaks several gives a role no component registered first, then a slot named twice, then a
/// payload text.
final class LoweringChecks {
  private LoweringChecks() {}

  /// The cause of the rule the forms break first, none when they break none.
  static Optional<Cause> breach(
      List<Form> forms,
      SortedMap<String, Role> roles,
      List<Member> declared,
      PartPayloads payloads) {
    var marks = new TreeSet<String>(CodePointOrder.INSTANCE);
    var slots = new TreeSet<String>(CodePointOrder.INSTANCE);
    var published = new TreeSet<String>(CodePointOrder.INSTANCE);

    for (Form form : forms) {
      Optional<Cause> breach =
          switch (form) {
            case Form.Solid solid -> breach(List.of(solid.part()), roles, payloads);
            case Form.GuardedSolid solid -> breach(List.of(solid.part()), roles, payloads);
            case Form.Clear _, Form.Removal _, Form.Terminal _, Form.Span _, Form.Carrier _ ->
                Optional.empty();
            case Form.Cells cells -> breach(cells.parts().values(), roles, payloads);
            case Form.Mark mark ->
                marks.add(mark.name().text())
                    ? Optional.empty()
                    : Optional.of(Cause.DUPLICATE_MARK);
            case Form.Stamp stamp -> breach(stamp.parts().values(), roles, payloads);
            case Form.Sweep sweep -> {
              List<Part> profile = parts(sweep);
              yield foreign(profile, roles)
                  .or(() ->
                      sweep.slots().stream().allMatch(slot -> slots.add(slot.name().text()))
                          ? Optional.empty()
                          : Optional.of(Cause.DUPLICATE_SLOT))
                  .or(() -> invalid(profile, payloads));
            }
            case Form.Columns columns -> breach(List.of(columns.part()), roles, payloads);
            case Form.Feature feature -> breach(feature, declared, published);
          };

      if (breach.isPresent()) {
        return breach;
      }
    }

    boolean missing =
        declared.stream().anyMatch(member -> !published.contains(member.name().text()));
    return missing ? Optional.of(Cause.MISSING_FEATURE) : Optional.empty();
  }

  /// The parts a sweep gives: those of the sections of its profile and of its keys, then each part
  /// of each brace's slope bands, those of its line and then those of its joints.
  static List<Part> parts(Form.Sweep sweep) {
    Stream<Section> sections =
        Stream.concat(
            sweep.profile().stream(),
            sweep.keys().stream().flatMap(key -> key.sections().stream()));
    Stream<Part> braces =
        sweep.braces().stream()
            .flatMap(brace -> Stream.concat(Stream.of(brace.parts()), brace.joints().stream()))
            .flatMap(
                bands -> Stream.of(bands.flat(), bands.gentle(), bands.diagonal(), bands.steep()));
    return Stream.concat(sections.map(Section::part), braces).toList();
  }

  /// The cause of the rule the parts break first: a role the kind's component did not register,
  /// then a payload text the plan cannot use. None when they break none.
  static Optional<Cause> breach(
      Collection<Part> parts, SortedMap<String, Role> roles, PartPayloads payloads) {
    return foreign(parts, roles).or(() -> invalid(parts, payloads));
  }

  /// `foreign_role` when a part has a role the kind's component did not register.
  private static Optional<Cause> foreign(Collection<Part> parts, SortedMap<String, Role> roles) {
    boolean registered =
        parts.stream().allMatch(part -> part.role().equals(roles.get(part.role().name().text())));
    return registered ? Optional.empty() : Optional.of(Cause.FOREIGN_ROLE);
  }

  /// `invalid_payload` when a part gives a payload text the plan cannot use.
  private static Optional<Cause> invalid(Collection<Part> parts, PartPayloads payloads) {
    return parts.stream().anyMatch(payloads::invalid)
        ? Optional.of(Cause.INVALID_PAYLOAD)
        : Optional.empty();
  }

  /// The cause of the rule a feature breaks, none when the kind declares it, it is the first of its
  /// name and its value is of the declared type. Adds its name to the published names.
  private static Optional<Cause> breach(
      Form.Feature feature, List<Member> declared, Set<String> published) {
    Optional<Member> member =
        declared.stream().filter(candidate -> candidate.name().equals(feature.name())).findFirst();
    if (member.isEmpty()) {
      return Optional.of(Cause.UNDECLARED_FEATURE);
    }

    if (!published.add(feature.name().text())) {
      return Optional.of(Cause.DUPLICATE_FEATURE);
    }

    return type(feature.value()) == member.get().type()
        ? Optional.empty()
        : Optional.of(Cause.FEATURE_TYPE);
  }

  /// The member type of a feature's value.
  private static Member.Type type(Value value) {
    return switch (value) {
      case Value.OfBox _ -> Member.Type.BOX;
      case Value.OfInteger _ -> Member.Type.INTEGER;
      case Value.OfResourceId _ -> Member.Type.RESOURCE_ID;
    };
  }
}
