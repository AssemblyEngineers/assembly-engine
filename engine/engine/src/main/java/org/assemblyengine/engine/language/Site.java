package org.assemblyengine.engine.language;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.RowSource;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// A site that compiled without a finding: the name of its `site` block, the dimension it is in,
/// its bounds, its `cells` elements, its extension elements, the boxes of its protections, the
/// files it read, the roles its elements own, its downgrades and the settings it holds. The result
/// of reading a site is a `Site` or findings, never a `Site` with a problem, so lowering takes
/// every shape here as given.
///
/// @param name the name of the site's `site` block, which names the site to a server that holds the
///   protections of several
/// @param dimension the dimension every cell of the site is in
/// @param bounds the cells the site may write
/// @param elements the `cells` elements of the design files, in code point order of their names
/// @param extensions the extension elements of the design files, in code point order of their names
/// @param protections the boxes of the design files' `protection` blocks, two of which share a cell
///   only when both have `allows`, in ascending order of their `min` corner's y, then z, then x
/// @param files the files the site reads, in code point order of their paths
/// @param roles the roles each element's `owns` block lists, by the element's name, for each
///   element that has one
/// @param downgrades the design files' `downgrade` blocks, in code point order of their element and
///   then their code
/// @param views the design files' `view` blocks, in code point order of their names
/// @param settings the site's `settings` blocks, by the name of the group each is for, in code
///   point order; a group the site writes no block for has none
/// @param namedProtections the protection boxes by name, in code point order
/// @param allows the elements each protection's `allows` names, by the protection's name, for each
///   protection that has the member; a site that has any names every protection in
///   `namedProtections`
/// @param expansion the written origins of the local declarations and their values
public record Site(
    String name,
    String dimension,
    Box bounds,
    List<Element> elements,
    List<Extension> extensions,
    List<Box> protections,
    List<ModelFile> files,
    Map<String, Set<String>> roles,
    List<Downgrade> downgrades,
    List<View> views,
    Map<String, Settings> settings,
    Map<String, Box> namedProtections,
    Map<String, Set<String>> allows,
    ExpansionIndex expansion) {
  private static final String UNNAMED = "site";

  /// A site with named protections and no expanded declarations.
  public Site(
      String name,
      String dimension,
      Box bounds,
      List<Element> elements,
      List<Extension> extensions,
      List<Box> protections,
      List<ModelFile> files,
      Map<String, Set<String>> roles,
      List<Downgrade> downgrades,
      List<View> views,
      Map<String, Settings> settings,
      Map<String, Box> namedProtections,
      Map<String, Set<String>> allows) {
    this(
        name,
        dimension,
        bounds,
        elements,
        extensions,
        protections,
        files,
        roles,
        downgrades,
        views,
        settings,
        namedProtections,
        allows,
        ExpansionIndex.EMPTY);
  }

  /// A site constructed without named protection information.
  public Site(
      String name,
      String dimension,
      Box bounds,
      List<Element> elements,
      List<Extension> extensions,
      List<Box> protections,
      List<ModelFile> files,
      Map<String, Set<String>> roles,
      List<Downgrade> downgrades,
      List<View> views,
      Map<String, Settings> settings) {
    this(
        name,
        dimension,
        bounds,
        elements,
        extensions,
        protections,
        files,
        roles,
        downgrades,
        views,
        settings,
        Map.of(),
        Map.of());
  }

  /// A site with no `settings` block.
  public Site(
      String name,
      String dimension,
      Box bounds,
      List<Element> elements,
      List<Extension> extensions,
      List<Box> protections,
      List<ModelFile> files,
      Map<String, Set<String>> roles,
      List<Downgrade> downgrades,
      List<View> views) {
    this(
        name,
        dimension,
        bounds,
        elements,
        extensions,
        protections,
        files,
        roles,
        downgrades,
        views,
        Map.of());
  }

  /// A site whose elements all own every role.
  public Site(
      String dimension,
      Box bounds,
      List<Element> elements,
      List<Extension> extensions,
      List<Box> protections,
      List<ModelFile> files) {
    this(dimension, bounds, elements, extensions, protections, files, Map.of());
  }

  /// A site with no `downgrade` block.
  public Site(
      String dimension,
      Box bounds,
      List<Element> elements,
      List<Extension> extensions,
      List<Box> protections,
      List<ModelFile> files,
      Map<String, Set<String>> roles) {
    this(dimension, bounds, elements, extensions, protections, files, roles, List.of());
  }

  /// A site with no `view` block, whose `site` block is named `site`.
  public Site(
      String dimension,
      Box bounds,
      List<Element> elements,
      List<Extension> extensions,
      List<Box> protections,
      List<ModelFile> files,
      Map<String, Set<String>> roles,
      List<Downgrade> downgrades) {
    this(
        UNNAMED,
        dimension,
        bounds,
        elements,
        extensions,
        protections,
        files,
        roles,
        downgrades,
        List.of());
  }

  /// Copies the elements, the protections, the files, the roles, the downgrades, the views, the
  /// settings and what the protections allow.
  public Site {
    var byProtection = new TreeMap<String, Box>(CodePointOrder.INSTANCE);
    byProtection.putAll(namedProtections);
    namedProtections = Collections.unmodifiableMap(byProtection);

    var byGroup = new TreeMap<String, Settings>(CodePointOrder.INSTANCE);
    byGroup.putAll(settings);
    settings = Collections.unmodifiableMap(byGroup);

    views =
        views.stream().sorted(Comparator.comparing(View::name, CodePointOrder.INSTANCE)).toList();

    elements = List.copyOf(elements);
    extensions = List.copyOf(extensions);
    protections = List.copyOf(protections);
    files = List.copyOf(files);
    downgrades =
        downgrades.stream()
            .sorted(
                Comparator.comparing(Downgrade::element, CodePointOrder.INSTANCE)
                    .thenComparing(Downgrade::code, CodePointOrder.INSTANCE))
            .toList();

    roles = sortedSets(roles);
    allows = sortedSets(allows);
  }

  /// Copies a map of sets so that its keys and each set iterate in code point order.
  private static SortedMap<String, Set<String>> sortedSets(Map<String, Set<String>> sets) {
    var sorted = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    for (var entry : sets.entrySet()) {
      var copy = new TreeSet<String>(CodePointOrder.INSTANCE);
      copy.addAll(entry.getValue());
      sorted.put(entry.getKey(), Collections.unmodifiableSortedSet(copy));
    }

    return Collections.unmodifiableSortedMap(sorted);
  }

  /// The boxes that hold an element out of a plan: those of every protection whose `allows` does
  /// not name it.
  ///
  /// @param element the element's name
  public List<Box> protectionsAgainst(String element) {
    return allows.isEmpty()
        ? protections
        : protectionsExcept(name -> allows.getOrDefault(name, Set.of()).contains(element));
  }

  /// The boxes of the protections without `allows`, which are the ones a server is told of. It
  /// cannot tell which element a cell belongs to, so it would refuse an allowed element's cells.
  public List<Box> publishedProtections() {
    return allows.isEmpty() ? protections : protectionsExcept(allows::containsKey);
  }

  /// The boxes of the named protections that a test does not leave out, in the order of
  /// `protections`.
  private List<Box> protectionsExcept(Predicate<String> leftOut) {
    return namedProtections.entrySet().stream()
        .filter(protection -> !leftOut.test(protection.getKey()))
        .map(Map.Entry::getValue)
        .sorted(Comparator.comparing(Box::min, Coordinates.BOTTOM_UP))
        .toList();
  }

  /// Whether an element composes a role: it has no `owns` block, or its block lists the role.
  ///
  /// @param element the element's name
  /// @param role the role's name
  public boolean owns(String element, String role) {
    Set<String> listed = roles.get(element);
    return listed == null || listed.contains(role);
  }

  /// The `cells` elements that set cells: those that own `core:base`, the role of what they set, in
  /// the order of `elements`.
  public List<Element> setting() {
    return elements.stream().filter(element -> owns(element.name(), Language.BASE_ROLE)).toList();
  }

  /// An element of a kind a component registers, which its kind's lowerer turns into forms.
  ///
  /// @param name the element's name, which is unique in the site
  /// @param place where the element's name is, for a finding about the element
  /// @param component the id of the component whose kind it is, one the site uses
  /// @param kind the element kind's name, the block's type
  /// @param members the value of each member its block holds, by name in code point order
  /// @param texts the text of each member that is no data file, by name in code point order: the
  ///   lines canonical form writes for the member with no comment in them, which is what the
  ///   element's digest covers. A default element has the text it would have written out
  /// @param defaults the element or file of each member the block leaves out whose kind declares
  ///   one, by name in code point order
  /// @param rowSources original sources of expanded records in solver order, by member
  public record Extension(
      String name,
      Place.Position place,
      String component,
      String kind,
      Map<String, MemberValue> members,
      Map<String, String> texts,
      Map<String, Default> defaults,
      Map<String, List<RowSource>> rowSources) {
    /// Copies the members, the texts and the defaults in code point order of their names.
    public Extension {
      var sorted = new TreeMap<String, MemberValue>(CodePointOrder.INSTANCE);
      sorted.putAll(members);
      members = Collections.unmodifiableMap(sorted);

      var written = new TreeMap<String, String>(CodePointOrder.INSTANCE);
      written.putAll(texts);
      texts = Collections.unmodifiableMap(written);

      var standing = new TreeMap<String, Default>(CodePointOrder.INSTANCE);
      standing.putAll(defaults);
      defaults = Collections.unmodifiableMap(standing);
      var origins = new TreeMap<String, List<RowSource>>(CodePointOrder.INSTANCE);
      rowSources.forEach((member, rows) -> origins.put(member, List.copyOf(rows)));
      rowSources = Collections.unmodifiableMap(origins);
    }

    /// An element that uses only ordinary members.
    public Extension(
        String name,
        Place.Position place,
        String component,
        String kind,
        Map<String, MemberValue> members,
        Map<String, String> texts,
        Map<String, Default> defaults) {
      this(name, place, component, kind, members, texts, defaults, Map.of());
    }

    /// An element that uses no default.
    public Extension(
        String name,
        Place.Position place,
        String component,
        String kind,
        Map<String, MemberValue> members,
        Map<String, String> texts) {
      this(name, place, component, kind, members, texts, Map.of());
    }

    /// What the element names through a member: what its block holds, or else the default. All that
    /// follows what an element names asks this, so that a default counts as named.
    public Optional<MemberValue> effective(String member) {
      Default standing = defaults.get(member);
      return standing == null
          ? Optional.ofNullable(members.get(member))
          : Optional.of(standing.value());
    }

    /// The members the block holds and those that stand for a default, by name in code point order.
    public Map<String, MemberValue> effective() {
      var all = new TreeMap<String, MemberValue>(CodePointOrder.INSTANCE);
      all.putAll(members);
      defaults.forEach((member, standing) -> all.put(member, standing.value()));
      return Collections.unmodifiableMap(all);
    }
  }

  /// The element or file a member stands for when its block leaves it out.
  ///
  /// @param declared the element's name or the file string, as the kind declares it
  /// @param value the element, or the file by its path relative to the site
  public record Default(String declared, MemberValue value) {}

  /// The `settings` block a site holds for the group of one of its components. The engine keeps the
  /// value of every group by the group's name, so what reads a group's values needs no component.
  ///
  /// @param group the group's name, which the block is named for and which is unique in the site
  /// @param component the id of the component that declared the group, one the site uses
  /// @param members the value of each setting the block holds, by name in code point order
  public record Settings(String group, String component, Map<String, MemberValue> members) {
    /// Copies the members in code point order of their names.
    public Settings {
      var sorted = new TreeMap<String, MemberValue>(CodePointOrder.INSTANCE);
      sorted.putAll(members);
      members = Collections.unmodifiableMap(sorted);
    }
  }

  /// The value of a member, of the type its field or its kind declares.
  public sealed interface MemberValue {
    /// An ordered list of positions.
    record PositionsValue(List<Position> positions) implements MemberValue {}

    /// A box.
    ///
    /// @param box the box
    record BoxValue(Box box) implements MemberValue {}

    /// A word of a choice, which binding checked is one the member declares.
    ///
    /// @param word the word the design gave
    record ChoiceValue(String word) implements MemberValue {}

    /// A list of records, each the value of every field the member declares, which binding checked
    /// against the field's type.
    ///
    /// @param records the records in the order the design wrote them, each holding its fields by
    ///   name
    record RecordsValue(List<Map<String, MemberValue>> records) implements MemberValue {
      /// Copies the records.
      public RecordsValue {
        records = records.stream().map(Map::copyOf).toList();
      }
    }

    /// An integer.
    ///
    /// @param value the integer
    record IntegerValue(long value) implements MemberValue {}

    /// An exact number, in lowest terms, which binding checked fits 64 bits.
    ///
    /// @param value the number
    record NumberValue(Rational value) implements MemberValue {}

    /// A list of integers in the order the design wrote them, which may be empty and may repeat an
    /// integer.
    ///
    /// @param values the integers
    record IntegersValue(List<Long> values) implements MemberValue {
      /// Copies the integers.
      public IntegersValue {
        values = List.copyOf(values);
      }
    }

    /// A resource id.
    ///
    /// @param id the resource id
    record ResourceIdValue(String id) implements MemberValue {}

    /// The name of an element of the site, which binding checked is a `Name`.
    ///
    /// @param name the element's name
    record ElementValue(String name) implements MemberValue {}

    /// The names of elements of the site in the order the design wrote them, which binding checked
    /// are each a `Name`. A name may repeat.
    ///
    /// @param names the elements' names
    record ElementsValue(List<String> names) implements MemberValue {
      /// Copies the names.
      public ElementsValue {
        names = List.copyOf(names);
      }
    }

    /// The name of a slot, the `slot` of a part element, which binding checked is a `Name`.
    ///
    /// @param name the slot's name
    record SlotValue(String name) implements MemberValue {}

    /// A name local to the element that holds it, which binding checked is a `Name`. It names no
    /// element of the site.
    ///
    /// @param name the word the design wrote
    record NameValue(String name) implements MemberValue {}

    /// A data file, which binding checked is a well-formed path to a regular file.
    ///
    /// @param path the file's path relative to the site directory: `data/` and the member's value
    record DataFileValue(String path) implements MemberValue {}

    /// A string member of a built-in block, which an extension element never holds.
    ///
    /// @param text the string
    record TextValue(String text) implements MemberValue {}

    /// A list of strings, a member of a built-in block that an extension element never holds.
    ///
    /// @param texts the strings, in order
    record TextsValue(List<String> texts) implements MemberValue {}

    /// The block properties of a `cells` element, each a bare word or a whole number.
    ///
    /// @param properties the property values by name in code point order
    record PropertiesValue(SortedMap<String, String> properties) implements MemberValue {
      /// Copies the properties in code point order of their names.
      public PropertiesValue {
        var sorted = new TreeMap<String, String>(CodePointOrder.INSTANCE);
        sorted.putAll(properties);
        properties = Collections.unmodifiableSortedMap(sorted);
      }
    }
  }

  /// The data files that the members of the site's extension elements name, written or by default:
  /// the path of each relative to the site directory, once, in code point order.
  public SortedSet<String> dataFiles() {
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Extension extension : extensions) {
      for (MemberValue value : extension.effective().values()) {
        if (value instanceof MemberValue.DataFileValue(String path)) {
          paths.add(path);
        }
      }
    }

    return Collections.unmodifiableSortedSet(paths);
  }

  /// A `cells` element, which sets every cell of its box to its block in the state a plan gives the
  /// cell, and adopts each of those cells that is in place when it says so.
  ///
  /// @param name the element's name, which is unique in the site
  /// @param place where the element's name is, for a finding about the element
  /// @param box the cells the element fills
  /// @param block the resource id of the block that fills them
  /// @param adopts whether the element has `adopt = "in_place"`, the one value that binds
  /// @param properties the block properties its `properties` member sets, by name in code point
  ///   order, none when the member is absent
  public record Element(
      String name,
      Place.Position place,
      Box box,
      String block,
      boolean adopts,
      SortedMap<String, String> properties) {
    /// Copies the properties in code point order of their names.
    public Element {
      var sorted = new TreeMap<String, String>(CodePointOrder.INSTANCE);
      sorted.putAll(properties);
      properties = Collections.unmodifiableSortedMap(sorted);
    }

    /// An element whose block is in the state the registry gives as its default.
    public Element(String name, Place.Position place, Box box, String block, boolean adopts) {
      this(name, place, box, block, adopts, Collections.emptySortedMap());
    }
  }

  /// A `downgrade` block, which makes the plan's finding of its code for its element a warning.
  ///
  /// @param element the name of the element the block is named for, an element of the site
  /// @param code the text of its `code`, a downgradable code
  /// @param reason the text of its `reason`, its escapes undone, which is not blank
  /// @param place where its `code` value's opening quote is, for a finding about the block
  public record Downgrade(String element, String code, String reason, Place.Position place) {}

  /// A `view` block, which declares a view `ae render` can draw.
  ///
  /// @param name the block's name, unique in the site and neither `top` nor `iso`
  /// @param look the text of its `look`, `top` or `iso`
  /// @param box its box, which lies inside the site's bounds
  public record View(String name, String look, Box box) {}

  /// A file the model hash covers: a design file, or a data file a member names.
  ///
  /// @param path the file's path relative to the site directory, with `/` between names
  /// @param canonical the fingerprint of a design file's canonical form in UTF-8, or of a data
  ///   file's bytes, as `sha256:` and 64 hexadecimal digits
  public record ModelFile(String path, String canonical) {}
}
