package org.assemblyengine.engine.language;

import java.util.LinkedHashSet;
import java.util.List;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.BuiltIn.Kind;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.extension.api.space.Box;

/// Reads the two header grammars without depending on a lock or a loaded component.
public final class Headers {
  private Headers() {}

  /// Keep the language finding with the header refusal, including the original machine message.
  static final class Refusal extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;
    final transient Finding finding;

    Refusal(Finding finding) {
      super(finding.message());
      this.finding = finding;
    }
  }

  /// The world identity and its ordered component declarations.
  public record World(String name, List<String> uses) {}

  /// The identity and spatial limits of the assembly.
  public record Assembly(String name, String dimension, Box bounds) {}

  /// Shared by the header reader and editor member completions.
  static List<Field> worldFields() {
    return List.of(
        new Field("format", Kind.INTEGER),
        new Field("language", Kind.LANGUAGE_VERSION),
        Field.optional(Language.USES, Kind.ROLES));
  }

  static List<Field> assemblyFields() {
    return List.of(
        new Field(Language.DIMENSION, Kind.RESOURCE_ID), new Field(Language.BOUNDS, Kind.BOX));
  }

  /// Checks the format, language and component declarations without resolving dependencies.
  public static World world(String path, byte[] bytes) {
    Parsed parsed = parse(path, bytes);
    String name = name(parsed, "world");
    var members = Binder.header(parsed, worldFields());
    if (!members.get("format").value().equals(new Site.MemberValue.IntegerValue(2))) {
      throw new IllegalArgumentException("Expected format 2.");
    }
    return new World(name, checkUses(members));
  }

  /// A header can be inspected independently of which components are installed.
  private static List<String> checkUses(BoundFile.Members members) {
    List<String> uses = members.has(Language.USES) ? members.get(Language.USES).texts() : List.of();
    var seen = new LinkedHashSet<String>();
    for (String id : uses) {
      if (!Forms.COMPONENT_ID.matcher(id).matches() || !seen.add(id)) {
        throw new IllegalArgumentException("Invalid or repeated component in uses.");
      }
    }
    return uses;
  }

  /// Recognizes an original header for inspection without opening it as a world.
  public static String originalName(String path, byte[] bytes) {
    return original(path, bytes).name();
  }

  /// The original header combines the world declaration and assembly geometry.
  public record Original(String name, List<String> uses, String dimension, Box bounds) {}

  /// Validate the archived header before comparing its semantics with both current headers.
  public static Original original(String path, byte[] bytes) {
    Parsed parsed = parse(path, bytes);
    String name = name(parsed, BuiltIn.SITE_TYPE);
    var members =
        Binder.header(
            parsed,
            List.of(
                new Field("language", Kind.LANGUAGE_VERSION),
                new Field(Language.DIMENSION, Kind.RESOURCE_ID),
                new Field(Language.BOUNDS, Kind.BOX),
                Field.optional(Language.USES, Kind.ROLES)));
    return new Original(
        name,
        checkUses(members),
        members.get(Language.DIMENSION).resourceId(),
        members.get(Language.BOUNDS).box());
  }

  /// Checks dimension spelling and inclusive bounds with the design language's rules.
  public static Assembly assembly(String path, byte[] bytes) {
    Parsed parsed = parse(path, bytes);
    String name = name(parsed, "assembly");
    var members = Binder.header(parsed, assemblyFields());
    return new Assembly(
        name, members.get(Language.DIMENSION).resourceId(), members.get(Language.BOUNDS).box());
  }

  /// A design with the header's filename in a subdirectory can still hold ordinary blocks.
  public static boolean declaresWorld(String path, byte[] bytes) {
    var decoded = Utf8.decode(path, bytes);
    return Parser.parse(decoded.source()) instanceof Parser.Result.Matched matched
        && new Parsed(decoded.source(), matched.tree())
            .blocks().stream()
                .anyMatch(block ->
                    block.type().text().equals("world")
                        && Shapes.only(block.body(), "format").isPresent()
                        && Shapes.only(block.body(), "language").isPresent());
  }

  /// A library design can use this filename without declaring an original root.
  public static boolean declaresSite(String path, byte[] bytes) {
    if (!(SourceReader.read(path, bytes) instanceof Outcome.Done<Parsed> done)) return false;
    return done.value().blocks().stream()
        .anyMatch(block ->
            block.type().text().equals("site")
                && block.body().entries().stream()
                    .anyMatch(entry ->
                        entry instanceof Member member && member.name().text().equals("language")));
  }

  /// Parse the actual bytes so an invalid character cannot be replaced silently.
  private static Parsed parse(String path, byte[] bytes) {
    return switch (SourceReader.read(path, bytes)) {
      case Outcome.Done<Parsed> accepted -> accepted.value();
      case Outcome.Refused<Parsed> refusal -> throw new Refusal(refusal.findings().getFirst());
    };
  }

  /// Only comments may accompany the header block.
  private static String name(Parsed parsed, String kind) {
    if (parsed.blocks().size() != 1 || !parsed.blocks().getFirst().type().text().equals(kind)) {
      throw new IllegalArgumentException("Expected exactly one " + kind + " block.");
    }
    return parsed.blocks().getFirst().name().text();
  }
}
