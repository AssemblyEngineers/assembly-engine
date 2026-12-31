package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Member.DataFileKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Read.OfComposedFacet;

/// An extension element of the site and the registration of its kind, with the names of the other
/// elements its members and reads hold.
record Bound(Site.Extension extension, Registration registration) {
  /// A declaration must match the kind's member, including its type and default. A typed reference
  /// is local to the element's assembly even when the bound names already carry a qualifier.
  Optional<String> takeTarget(Member member) {
    if (!registration.members().contains(member)
        || !(extension.effective(member.name().text()).orElse(null)
            instanceof Site.MemberValue.ElementValue(String name))) {
      return Optional.empty();
    }
    try {
      String target =
          extension.name().contains(".")
              ? ElementScope.reference(extension.name(), name)
              : new Name(name).text();
      return target.equals(extension.name()) ? Optional.empty() : Optional.of(target);
    } catch (IllegalArgumentException foreign) {
      return Optional.empty();
    }
  }

  /// Whether the element's kind declares a read of a composed facet.
  boolean composes() {
    return registration.reads().stream().anyMatch(read -> read instanceof OfComposedFacet);
  }

  /// Whether the element names a file through a solved-data member.
  boolean hasSolvedData() {
    for (var member : registration.members()) {
      if (member.dataFileKind() == DataFileKind.SOLVED
          && extension.members().containsKey(member.name().text())) return true;
    }
    return false;
  }

  /// Whether the element's kind declares a solved-data member the element has no file for.
  boolean lacksSolvedData() {
    for (var member : registration.members()) {
      if (member.dataFileKind() == DataFileKind.SOLVED
          && !extension.members().containsKey(member.name().text())) return true;
    }
    return false;
  }

  /// The reads of the kind that the block can make: those through an element member it holds or
  /// that has a default. An optional element member the block leaves out with no default has no
  /// publisher, so a read through it adds no dependency and waits for nothing.
  List<Read> reads() {
    return registration.reads().stream()
        .filter(read -> extension.effective(read.member().text()).isPresent())
        .toList();
  }

  /// The names the member of a read holds, in the order written: the one name of a member of type
  /// `ELEMENT` and the names of a member of type `ELEMENTS`, which may repeat or be none. Each is a
  /// publisher of the read, binding having given them as elements' names.
  List<String> publishers(Read read) {
    Site.MemberValue value = extension.effective(read.member().text()).orElse(null);
    if (value instanceof Site.MemberValue.ElementValue(String name)) {
      return List.of(name);
    }
    if (value instanceof Site.MemberValue.ElementsValue(List<String> names)) {
      return names;
    }
    throw new EngineFault(
        "read-member-is-element", read.member().text() + " holds no element's name");
  }

  /// The name a part element's `on` holds, and none for an element of any other kind.
  Optional<String> host() {
    if (!registration.isPartKind()) {
      return Optional.empty();
    }

    if (extension.members().get(Lowers.Parts.HOST)
        instanceof Site.MemberValue.ElementValue(String name)) {
      return Optional.of(name);
    }
    throw new EngineFault("part-element-has-host", extension.name() + " holds no host");
  }

  /// The name a part element's `slot` holds.
  String slot() {
    if (extension.members().get(Lowers.Parts.SLOT)
        instanceof Site.MemberValue.SlotValue(String name)) {
      return name;
    }
    throw new EngineFault("part-element-has-slot", extension.name() + " holds no slot");
  }
}
