package org.assemblyengine.engine.plan.lower;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.read.Value;

/// Checks what a kind's lowerer gave before [Lowering] resolves it: that every part has a role the
/// kind's component registered, that no two marks and no two slots share a name, that no part gives
/// a block or a payload text the plan cannot hold, that no tag or listed block id holds half of a
/// surrogate pair, and that the forms publish the kind's declared features.
///
/// A lowerer that breaks one of these rules is an extension fault, not a problem in a design, so
/// the element gets a finding of `AE3003` and the plan goes on. Its cause is the rule the earliest
/// form breaks, and a declared feature that no form gives only when no form breaks a rule. A form
/// that breaks several gives a role no component registered first, then a slot named twice, then a
/// block id, a property of a block, a payload text and a tag.
///
/// Blocks are checked for their form only. Whether the registry lists one is judged on the cells a
/// plan sets, but the composition cannot hold a block that fails here at all.
final class LoweringChecks {
  // A property name or value of a block state, as a plan and the sync protocol hold one.
  private static final Pattern PROPERTY_WORD = Pattern.compile("[a-z0-9_]{1,64}");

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
            case Form.GuardedSolid solid ->
                breach(List.of(solid.part()), solid.over(), roles, payloads);
            case Form.Clear _, Form.Terminal _, Form.Span _, Form.Carrier _ -> Optional.empty();
            case Form.Removal removal -> breach(List.of(), removal.blocks(), roles, payloads);
            case Form.Cells cells -> breach(cells.parts().values(), roles, payloads);
            case Form.Mark mark ->
                marks.add(mark.name().text())
                    ? breach(List.of(), passed(mark.at()), roles, payloads)
                    : Optional.of(Cause.DUPLICATE_MARK);
            case Form.Stamp stamp ->
                breach(stamp.parts().values(), passed(stamp.origin()), roles, payloads);
            case Form.Sweep sweep -> {
              List<Part> profile = parts(sweep);
              List<String> passes =
                  sweep.path().stream().flatMap(anchor -> passed(anchor).stream()).toList();
              yield foreign(profile, roles)
                  .or(() ->
                      sweep.slots().stream().allMatch(slot -> slots.add(slot.name().text()))
                          ? Optional.empty()
                          : Optional.of(Cause.DUPLICATE_SLOT))
                  .or(() -> unheld(profile, passes, payloads));
            }
            case Form.Columns columns ->
                breach(List.of(columns.part()), columns.passes(), roles, payloads);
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
  /// then content the plan cannot hold. None when they break none.
  static Optional<Cause> breach(
      Collection<Part> parts, SortedMap<String, Role> roles, PartPayloads payloads) {
    return breach(parts, List.of(), roles, payloads);
  }

  /// As [#breach(Collection, SortedMap, PartPayloads)], for a form that also lists block ids.
  private static Optional<Cause> breach(
      Collection<Part> parts,
      List<String> listed,
      SortedMap<String, Role> roles,
      PartPayloads payloads) {
    return foreign(parts, roles).or(() -> unheld(parts, listed, payloads));
  }

  /// The block ids the ground reads of an anchor pass.
  private static List<String> passed(Anchor anchor) {
    return anchor instanceof Anchor.GroundBelow(Anchor from, List<String> passes)
        ? Stream.concat(passes.stream(), passed(from).stream()).toList()
        : List.of();
  }

  /// `foreign_role` when a part has a role the kind's component did not register.
  private static Optional<Cause> foreign(Collection<Part> parts, SortedMap<String, Role> roles) {
    boolean registered =
        parts.stream().allMatch(part -> part.role().equals(roles.get(part.role().name().text())));
    return registered ? Optional.empty() : Optional.of(Cause.FOREIGN_ROLE);
  }

  /// The cause of what the parts and the listed block ids give that the plan cannot hold: a block
  /// id of a part that is no resource location or a listed one that UTF-8 cannot write, then a
  /// property name or value that is no word, then a payload text it cannot use, then a tag UTF-8
  /// cannot write.
  private static Optional<Cause> unheld(
      Collection<Part> parts, List<String> listed, PartPayloads payloads) {
    if (!listed.stream().allMatch(ScalarText::isWhole)
        || !parts.stream().allMatch(part -> ResourceLocation.isValid(part.content().block()))) {
      return Optional.of(Cause.MALFORMED_RESOURCE_ID);
    }

    boolean words =
        parts.stream()
            .flatMap(part -> part.content().properties().entrySet().stream())
            .allMatch(property -> word(property.getKey()) && word(property.getValue()));
    if (!words) {
      return Optional.of(Cause.MALFORMED_PROPERTY);
    }

    if (parts.stream().anyMatch(payloads::invalid)) {
      return Optional.of(Cause.INVALID_PAYLOAD);
    }

    return parts.stream().allMatch(part -> ScalarText.isWhole(part.tag()))
        ? Optional.empty()
        : Optional.of(Cause.MALFORMED_TAG);
  }

  private static boolean word(String text) {
    return PROPERTY_WORD.matcher(text).matches();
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

    if (type(feature.value()) != member.get().type()) {
      return Optional.of(Cause.FEATURE_TYPE);
    }

    return feature.value() instanceof Value.OfResourceId(String id) && !ScalarText.isWhole(id)
        ? Optional.of(Cause.MALFORMED_RESOURCE_ID)
        : Optional.empty();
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
