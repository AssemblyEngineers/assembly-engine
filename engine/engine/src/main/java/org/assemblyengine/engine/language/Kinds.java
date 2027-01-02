package org.assemblyengine.engine.language;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.extension.api.NestedBlock;

/// What the binding stage knows of a site's components: the id of each component its lock locks,
/// and the element kinds each one registers with the members and value types each kind declares.
/// The registry gives it from a load, and a site with no lock has none. It knows the roles each
/// component registered too, which the binding of an `owns` block checks, and the group of settings
/// each one declared, which the binding of a `settings` block checks.
///
/// Every map and set is copied and ordered by code point, so the same lock gives the same `Kinds`
/// whatever order the registry listed it in, except a kind's and a settings group's members, which
/// retain their supplied iteration order.
///
/// @param components each locked component's element kinds by name, and each kind's members by
///   name, by component id, every map in code point order but a kind's members, which are in
///   declaration order
/// @param roles the name of each role a locked component registered, by component id, in code point
///   order; a component that registered none has no entry
/// @param libraries the ids each locked library's `uses` lists, by the path of the library's
///   directory relative to the site, `.ae/libraries/<digest>`, in code point order
/// @param groups the group of settings each locked component declared, by component id, in code
///   point order; a component that declared none has no entry
/// @param libraryIds the path of each locked library's directory relative to the site, by the
///   library's id, in code point order, which a data member that names a library's file looks up
/// @param nestedBlocks the alternate record spellings by component id
/// @param aspects checked definitions and claims for the same registration
public record Kinds(
    Map<String, Map<String, Map<String, Declared>>> components,
    Map<String, Set<String>> roles,
    Map<String, List<String>> libraries,
    Map<String, Group> groups,
    Map<String, String> libraryIds,
    Map<String, List<NestedBlock>> nestedBlocks,
    Optional<EditorResult.Aspects> aspects) {
  /// A site that locks no component.
  public static final Kinds NONE = new Kinds(Map.of(), Map.of(), Map.of(), Map.of());

  /// The kinds of components that declared no group of settings.
  public Kinds(
      Map<String, Map<String, Map<String, Declared>>> components,
      Map<String, Set<String>> roles,
      Map<String, List<String>> libraries) {
    this(components, roles, libraries, Map.of());
  }

  /// The kinds of a site whose lock names no library by id.
  public Kinds(
      Map<String, Map<String, Map<String, Declared>>> components,
      Map<String, Set<String>> roles,
      Map<String, List<String>> libraries,
      Map<String, Group> groups) {
    this(components, roles, libraries, groups, Map.of());
  }

  /// A site with no alternate record spellings.
  public Kinds(
      Map<String, Map<String, Map<String, Declared>>> components,
      Map<String, Set<String>> roles,
      Map<String, List<String>> libraries,
      Map<String, Group> groups,
      Map<String, String> libraryIds) {
    this(components, roles, libraries, groups, libraryIds, Map.of());
  }

  /// A site without captured aspect declarations.
  public Kinds(
      Map<String, Map<String, Map<String, Declared>>> components,
      Map<String, Set<String>> roles,
      Map<String, List<String>> libraries,
      Map<String, Group> groups,
      Map<String, String> libraryIds,
      Map<String, List<NestedBlock>> nestedBlocks) {
    this(components, roles, libraries, groups, libraryIds, nestedBlocks, Optional.empty());
  }

  /// The record spellings of one kind, in declaration order.
  public List<NestedBlock> nestedBlocks(String component, String kind) {
    return nestedBlocks.getOrDefault(component, List.of()).stream()
        .filter(block -> block.kind().text().equals(kind))
        .toList();
  }

  /// A group of settings a component declared.
  ///
  /// @param name the group's name, which a `settings` block is named for
  /// @param members the settings by name, in their supplied iteration order
  public record Group(String name, Map<String, Declared> members) {
    /// Copies the members in their supplied iteration order.
    public Group {
      members = Collections.unmodifiableMap(new LinkedHashMap<>(members));
    }
  }

  /// The type of a member's value, as a design file spells it.
  public enum Type {
    /// A box: a record of a `min` and a `max`.
    BOX,
    /// An integer.
    INTEGER,
    /// A string holding a resource id.
    RESOURCE_ID,
    /// A string holding an element's name.
    ELEMENT,
    /// A string holding the path of a data file below `data/`.
    DATA_FILE,
    /// A string holding a slot's name, the `slot` of a part element.
    SLOT,
    /// An ordered list of positions.
    POSITIONS,
    /// A string that is one of the words the member declares.
    CHOICE,
    /// A list of records, each holding the fields the member declares.
    RECORDS,
    /// An integer, a decimal or a fraction.
    NUMBER,
    /// A list of strings, each an element's name.
    ELEMENTS,
    /// A list of integers.
    INTEGERS,
    /// A record of block properties, each a word or a whole number. Only the kernel `cells` kind
    /// declares it.
    PROPERTIES,
    /// A string holding a name local to the element.
    NAME
  }

  /// A member an element kind declares, as binding and the editor see it.
  ///
  /// @param type the type of the member's value
  /// @param optional whether a block may leave the member out
  /// @param choices the words of a member of type `CHOICE`, in the order declared, and none for a
  ///   member of another type
  /// @param fields the fields of each record of a member of type `RECORDS`, in the order declared,
  ///   and none for a member of another type
  /// @param solved whether this member holds a solved-data envelope
  /// @param names the scope and use of a member of type `NAME`, which a declaration made only to
  ///   print a value leaves empty
  /// @param kit whether this member names a kit
  /// @param byDefault the element's name or the library's file string that the member stands for
  ///   when a block leaves it out, which only an element or a data file member declares
  public record Declared(
      Type type,
      boolean optional,
      List<String> choices,
      List<Field> fields,
      boolean solved,
      Optional<org.assemblyengine.extension.api.Member.LocalNames> names,
      boolean kit,
      Optional<String> byDefault,
      org.assemblyengine.engine.editor.EditorResult.NameRule rule,
      Optional<SocketFacts> socket) {
    /// Copies the choices and the fields.
    public Declared {
      choices = List.copyOf(choices);
      fields = List.copyOf(fields);
    }

    /// A member without a socket source.
    public Declared(Type type, boolean optional, List<String> choices, List<Field> fields, boolean solved, Optional<org.assemblyengine.extension.api.Member.LocalNames> names, boolean kit, Optional<String> byDefault, org.assemblyengine.engine.editor.EditorResult.NameRule rule) {
      this(type, optional, choices, fields, solved, names, kit, byDefault, rule, Optional.empty());
    }

    /// A member with no additional name requirement.
    public Declared(
        Type type,
        boolean optional,
        List<String> choices,
        List<Field> fields,
        boolean solved,
        Optional<org.assemblyengine.extension.api.Member.LocalNames> names,
        boolean kit,
        Optional<String> byDefault) {
      this(
          type,
          optional,
          choices,
          fields,
          solved,
          names,
          kit,
          byDefault,
          org.assemblyengine.engine.editor.EditorResult.NameRule.NONE);
    }

    /// A member that stands for no element and no file when a block leaves it out.
    public Declared(
        Type type,
        boolean optional,
        List<String> choices,
        List<Field> fields,
        boolean solved,
        Optional<org.assemblyengine.extension.api.Member.LocalNames> names,
        boolean kit) {
      this(
          type,
          optional,
          choices,
          fields,
          solved,
          names,
          kit,
          Optional.empty(),
          org.assemblyengine.engine.editor.EditorResult.NameRule.NONE);
    }

    /// A member that holds no local name and names no kit.
    public Declared(
        Type type, boolean optional, List<String> choices, List<Field> fields, boolean solved) {
      this(
          type,
          optional,
          choices,
          fields,
          solved,
          Optional.empty(),
          false,
          Optional.empty(),
          org.assemblyengine.engine.editor.EditorResult.NameRule.NONE);
    }

    /// A member a block must give, whose type has no choices and no fields.
    public static Declared required(Type type) {
      return new Declared(type, false, List.of(), List.of(), false);
    }
  }

  /// A field of a member of type `RECORDS`, which every record of the list must hold unless the
  /// field is optional.
  ///
  /// @param name the field's name
  /// @param type the type of the field's value: a box, an integer, a number, a resource id, a
  ///   choice, an element name or a local name
  /// @param optional whether a record may leave the field out
  /// @param choices the words of a field of type `CHOICE`, in the order declared, and none for a
  ///   field of another type
  /// @param names the scope and use of a field of type `NAME`, as for [Declared#names()]
  public record Field(
      String name,
      Type type,
      boolean optional,
      List<String> choices,
      Optional<org.assemblyengine.extension.api.Member.LocalNames> names,
      org.assemblyengine.engine.editor.EditorResult.NameRule rule,
      Optional<SocketFacts> socket) {
    /// Copies the choices.
    public Field {
      choices = List.copyOf(choices);
    }

    /// A field without a socket source.
    public Field(String name, Type type, boolean optional, List<String> choices, Optional<org.assemblyengine.extension.api.Member.LocalNames> names, org.assemblyengine.engine.editor.EditorResult.NameRule rule) {
      this(name, type, optional, choices, names, rule, Optional.empty());
    }

    /// A field with no additional name requirement.
    public Field(
        String name,
        Type type,
        boolean optional,
        List<String> choices,
        Optional<org.assemblyengine.extension.api.Member.LocalNames> names) {
      this(
          name,
          type,
          optional,
          choices,
          names,
          org.assemblyengine.engine.editor.EditorResult.NameRule.NONE);
    }

    /// A field that holds no local name.
    public Field(String name, Type type, boolean optional, List<String> choices) {
      this(
          name,
          type,
          optional,
          choices,
          Optional.empty(),
          org.assemblyengine.engine.editor.EditorResult.NameRule.NONE);
    }

    /// A field every record must hold.
    public Field(String name, Type type, List<String> choices) {
      this(name, type, false, choices);
    }
  }

  /// Copies the components, roles, libraries and groups, ordering maps and sets by code point
  /// except for declared members.
  public Kinds {
    var blocks = new TreeMap<String, List<NestedBlock>>(CodePointOrder.INSTANCE);
    nestedBlocks.forEach((id, words) -> blocks.put(id, List.copyOf(words)));
    nestedBlocks = Collections.unmodifiableMap(blocks);
    var byId = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    byId.putAll(libraryIds);
    libraryIds = Collections.unmodifiableSortedMap(byId);

    var byComponent = new TreeMap<String, Group>(CodePointOrder.INSTANCE);
    byComponent.putAll(groups);
    groups = Collections.unmodifiableMap(byComponent);

    var byDirectory = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    for (var entry : libraries.entrySet()) {
      byDirectory.put(entry.getKey(), List.copyOf(entry.getValue()));
    }
    libraries = Collections.unmodifiableSortedMap(byDirectory);

    var sorted = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    for (var entry : roles.entrySet()) {
      var copy = new TreeSet<String>(CodePointOrder.INSTANCE);
      copy.addAll(entry.getValue());
      sorted.put(entry.getKey(), Collections.unmodifiableSortedSet(copy));
    }
    roles = Collections.unmodifiableSortedMap(sorted);

    var copy = new TreeMap<String, Map<String, Map<String, Declared>>>(CodePointOrder.INSTANCE);
    for (var component : components.entrySet()) {
      var byKind = new TreeMap<String, Map<String, Declared>>(CodePointOrder.INSTANCE);
      for (var kind : component.getValue().entrySet()) {
        // A kind's members stay in the order its registration declared them.
        var byMember = new LinkedHashMap<String, Declared>(kind.getValue());
        byKind.put(kind.getKey(), Collections.unmodifiableMap(byMember));
      }
      copy.put(component.getKey(), Collections.unmodifiableMap(byKind));
    }
    components = Collections.unmodifiableMap(copy);
  }

  /// Whether the lock locks a component of the id.
  boolean locks(String id) {
    return components.containsKey(id);
  }

  /// The ids, of those given, of the components that register an element kind of the name, each
  /// once, in code point order.
  List<String> registering(String kind, List<String> used) {
    return used.stream()
        .filter(id -> components.getOrDefault(id, Map.of()).containsKey(kind))
        .distinct()
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }

  /// The ids, of those given, of the components that declared a group of settings of the name, each
  /// once, in code point order.
  List<String> declaring(String group, List<String> used) {
    return used.stream()
        .filter(id -> groups.containsKey(id) && groups.get(id).name().equals(group))
        .distinct()
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }

  /// Whether any of the components registered a role of the name.
  boolean registers(String role, List<String> used) {
    return used.stream().anyMatch(id -> roles.getOrDefault(id, Set.of()).contains(role));
  }

  /// The directory of the library a file is in, relative to the site, or empty for one of the
  /// site's own files.
  public Optional<String> library(String path) {
    return libraries.keySet().stream()
        .filter(directory -> path.startsWith(directory + "/"))
        .findFirst();
  }

  /// The components a file uses: its library's `uses` for a library's design file, and `site` for
  /// one of the site's own files.
  List<String> used(String path, List<String> site) {
    return library(path).map(libraries::get).orElse(site);
  }

  /// The path relative to the site of the data file a member in a file names: under its library's
  /// `data/` for a library's design file, and under the site's `data/` otherwise.
  String dataFile(String path, String named) {
    String data = Language.DATA_DIRECTORY + "/" + named;
    return library(path).map(directory -> directory + "/" + data).orElse(data);
  }

  /// The members an element kind of a component declares, by name.
  Optional<Map<String, Declared>> members(String component, String kind) {
    return Optional.ofNullable(components.get(component)).map(kinds -> kinds.get(kind));
  }
}
