package org.assemblyengine.engine.language;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.RowSource;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.extension.api.space.Box;

/// A parsed file and the classifications binding assigned to its design blocks.
record BoundFile(Parsed parsed, List<Classified> blocks) {

  /// A member binding accepted, and where it is. The accessors read the value as the type its field
  /// gave, which binding checked.
  ///
  /// @param value the member's value
  /// @param name where the member's name is
  /// @param at where the member's value starts
  record Accepted(Site.MemberValue value, Place.Position name, Place.Position at) {
    Box box() {
      return ((Site.MemberValue.BoxValue) value).box();
    }

    String resourceId() {
      return ((Site.MemberValue.ResourceIdValue) value).id();
    }

    String text() {
      return ((Site.MemberValue.TextValue) value).text();
    }

    List<String> texts() {
      return ((Site.MemberValue.TextsValue) value).texts();
    }

    SortedMap<String, String> properties() {
      return ((Site.MemberValue.PropertiesValue) value).properties();
    }

    List<String> elements() {
      return ((Site.MemberValue.ElementsValue) value).names();
    }
  }

  /// The members of a block that binding accepted.
  ///
  /// @param byName the members by name, all of the block's when it has no finding
  record Members(Map<String, Accepted> byName) {
    static final Members NONE = new Members(Map.of());

    /// The member with a name, which every block without a finding holds when its field is not
    /// optional.
    Accepted get(String name) {
      return Objects.requireNonNull(byName.get(name), name);
    }

    /// The properties the `properties` member sets, none when the block lacks the member.
    SortedMap<String, String> properties() {
      return has(Language.PROPERTIES)
          ? get(Language.PROPERTIES).properties()
          : Collections.emptySortedMap();
    }

    boolean has(String name) {
      return byName.containsKey(name);
    }
  }

  /// A design block and the kind binding assigned to it.
  sealed interface Classified {
    /// The original syntax block.
    Block block();

    /// The block's members that binding accepted.
    Members members();

    /// A built-in block, which is never the `site` block or a `settings` block.
    record Kernel(Block block, BuiltIn kind, Members members) implements Classified {}

    /// A `settings` block named for the group of exactly one component the file uses, with the
    /// members binding accepted against that group.
    record Settings(Block block, String group, String component, Members members)
        implements Classified {}

    /// A block registered by a component, with its exact kind name.
    record Extension(
        Block block,
        String kind,
        String component,
        Members members,
        Map<String, List<RowSource>> rowSources)
        implements Classified {}
  }
}
