package org.assemblyengine.engine.language;

import static org.assemblyengine.engine.language.Language.ADOPT;
import static org.assemblyengine.engine.language.Language.ALLOWS;
import static org.assemblyengine.engine.language.Language.BLOCK;
import static org.assemblyengine.engine.language.Language.BOUNDS;
import static org.assemblyengine.engine.language.Language.BOX;
import static org.assemblyengine.engine.language.Language.CODE;
import static org.assemblyengine.engine.language.Language.DIMENSION;
import static org.assemblyengine.engine.language.Language.LOOK;
import static org.assemblyengine.engine.language.Language.PROPERTIES;
import static org.assemblyengine.engine.language.Language.REASON;
import static org.assemblyengine.engine.language.Language.ROLES;
import static org.assemblyengine.engine.language.Language.USES;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.Member.LocalNames;
import org.assemblyengine.engine.editor.SocketFacts;

/// A block type the language itself defines for design files, and the members its blocks hold. The
/// `site` block of `site.ae` is the other built-in type. No element kind may be named after either.
public enum BuiltIn {
  /// A block that fills a box with a block.
  CELLS("cells"),

  /// A block whose box no plan may write, except for the elements it allows.
  PROTECTION("protection"),

  /// A block that names the roles an element composes.
  OWNS("owns"),

  /// A block that makes a finding of an element a warning.
  DOWNGRADE("downgrade"),

  /// A block that declares a view for `ae render` to draw.
  VIEW("view"),

  /// A block that holds the settings of a group a component declared, named for the group. Its
  /// members are the group's, so the type has none of its own.
  SETTINGS("settings");

  /// What a member's value must be.
  enum Kind {
    LANGUAGE_VERSION,
    WORLD_FORMAT,
    COMPONENT_IDS,
    STRING,
    RESOURCE_ID,
    ELEMENT,
    SLOT,
    DATA_FILE,
    SOLVED_DATA_FILE,
    KIT_DATA_FILE,
    POSITIONS,
    CHOICE,
    RECORDS,
    ELEMENTS,
    INTEGERS,
    ADOPTION,
    PROPERTIES,
    LOOK,
    USES,
    ROLES,
    INTEGER,
    NUMBER,
    BOX,
    POINT,
    NAME
  }

  /// A member a block or box holds at most once, and holds exactly once unless it is optional.
  ///
  /// @param choices the words of a member of kind `CHOICE`, and none for any other
  /// @param fields the fields of each record of a member of kind `RECORDS`, and none for any other
  /// @param names the scope and use of a member of kind `NAME`, and none for any other
  record Field(
      String name,
      Kind kind,
      boolean optional,
      List<String> choices,
      List<Field> fields,
      Optional<LocalNames> names,
      org.assemblyengine.engine.editor.EditorResult.NameRule rule,
      Optional<SocketFacts> socket) {
    Field {
      choices = List.copyOf(choices);
      fields = List.copyOf(fields);
    }

    /// A field without a socket source.
    Field(String name, Kind kind, boolean optional, List<String> choices, List<Field> fields, Optional<LocalNames> names, org.assemblyengine.engine.editor.EditorResult.NameRule rule) {
      this(name, kind, optional, choices, fields, names, rule, Optional.empty());
    }

    /// A field with no additional name requirement.
    Field(
        String name,
        Kind kind,
        boolean optional,
        List<String> choices,
        List<Field> fields,
        Optional<LocalNames> names) {
      this(
          name,
          kind,
          optional,
          choices,
          fields,
          names,
          org.assemblyengine.engine.editor.EditorResult.NameRule.NONE);
    }

    Field(String name, Kind kind) {
      this(name, kind, false, List.of(), List.of(), Optional.empty());
    }

    static Field optional(String name, Kind kind) {
      return new Field(name, kind, true, List.of(), List.of(), Optional.empty());
    }
  }

  /// The type of the one block of `site.ae`.
  static final String SITE_TYPE = "site";

  private final String type;

  BuiltIn(String type) {
    this.type = type;
  }

  /// The type of a block of this kind, as a design writes it.
  public String type() {
    return type;
  }

  /// The members of the site block.
  static List<Field> siteFields() {
    return List.of(
        new Field("language", Kind.LANGUAGE_VERSION),
        new Field(DIMENSION, Kind.RESOURCE_ID),
        new Field(BOUNDS, Kind.BOX),
        Field.optional(USES, Kind.USES));
  }

  /// The members a block of this kind holds.
  List<Field> fields() {
    return switch (this) {
      case CELLS ->
          List.of(
              new Field(BOX, Kind.BOX),
              new Field(BLOCK, Kind.RESOURCE_ID),
              Field.optional(ADOPT, Kind.ADOPTION),
              Field.optional(PROPERTIES, Kind.PROPERTIES));
      case PROTECTION -> List.of(new Field(BOX, Kind.BOX), Field.optional(ALLOWS, Kind.ELEMENTS));
      case OWNS -> List.of(new Field(ROLES, Kind.ROLES));
      case DOWNGRADE -> List.of(new Field(CODE, Kind.STRING), new Field(REASON, Kind.STRING));
      case SETTINGS -> List.of();
      case VIEW -> List.of(new Field(LOOK, Kind.LOOK), new Field(BOX, Kind.BOX));
    };
  }

  /// The design block kind with a block type, if there is one.
  static Optional<BuiltIn> of(String type) {
    return Arrays.stream(values()).filter(kind -> kind.type.equals(type)).findFirst();
  }

  /// Every block type the language defines, the `site` block's first.
  public static List<String> types() {
    return Stream.concat(Stream.of(SITE_TYPE), designTypes().stream()).toList();
  }

  /// The block types a file may hold: only `site` in `site.ae`, and the others in a design file.
  static List<String> typesIn(String path) {
    return path.equals(Language.SITE_FILE) ? List.of(SITE_TYPE) : designTypes();
  }

  private static List<String> designTypes() {
    return Arrays.stream(values()).map(BuiltIn::type).toList();
  }
}
