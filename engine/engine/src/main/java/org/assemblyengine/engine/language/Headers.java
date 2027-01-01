package org.assemblyengine.engine.language;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.BuiltIn.Kind;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.layout.ElementScope;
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
      this(finding, finding.message());
    }

    Refusal(Finding finding, String message) {
      super(message);
      this.finding = finding;
    }
  }

  /// The world identity and its ordered component declarations.
  public record World(String name, List<String> uses, List<Yields.Pair> yields) {}

  /// The identity and spatial limits of the assembly.
  public record Assembly(String name, String dimension, Box bounds) {}

  /// Shared by the header reader and editor member completions.
  static List<Field> worldFields() {
    return List.of(
        new Field("format", Kind.WORLD_FORMAT),
        new Field("language", Kind.LANGUAGE_VERSION),
        Field.optional(Language.USES, Kind.COMPONENT_IDS));
  }

  static List<Field> assemblyFields() {
    return List.of(
        new Field(Language.DIMENSION, Kind.RESOURCE_ID), new Field(Language.BOUNDS, Kind.BOX));
  }

  /// Checks the format, language and component declarations without resolving dependencies.
  public static World world(String path, byte[] bytes) {
    var world = capturedWorld(path, bytes);
    if (!world.yields().isEmpty()) {
      throw new IllegalArgumentException(
          "AE4400 yields " + world.yields().getFirst().loser() + " requires shared_claims.");
    }
    return world;
  }

  /// A local capture lacks the other assemblies' headers. The opener checks those identities before
  /// exposing the rules.
  static World capturedWorld(String path, byte[] bytes) {
    Parsed parsed = parse(path, bytes);
    var blocks = parsed.blocks();
    if (blocks.isEmpty() || !blocks.getFirst().type().text().equals("world")) {
      throw new IllegalArgumentException("Expected exactly one world block first.");
    }
    String name = blocks.getFirst().name().text();
    var members = Binder.header(parsed, worldFields());
    if (!members.get("format").value().equals(new Site.MemberValue.IntegerValue(2))) {
      throw new Refusal(
          new Finding.Plain(Code.HEADER, Cause.UNSUPPORTED_FORMAT, members.get("format").at()),
          "Expected format 2.");
    }
    return new World(
        name, checkUses(parsed, members), Yields.parse(blocks.subList(1, blocks.size())));
  }

  /// A header can be inspected independently of which components are installed.
  private static List<String> checkUses(Parsed parsed, BoundFile.Members members) {
    if (!members.has(Language.USES)) return List.of();
    var member = Shapes.only(parsed.blocks().getFirst().body(), Language.USES).orElseThrow();
    var seen = new LinkedHashSet<String>();
    for (var item : MemberChecks.strings(member).orElseThrow()) {
      String id = item.text();
      var place = Positions.at(parsed.source(), item.offset());
      if (!Forms.COMPONENT_ID.matcher(id).matches()) {
        throw new Refusal(
            new Finding.Plain(Code.HEADER, Cause.MALFORMED_COMPONENT_ID, place),
            "Invalid or repeated component in uses.");
      }
      if (!seen.add(id)) {
        throw new Refusal(
            new Finding.Named(Code.USES, Cause.DUPLICATE, place, id),
            "Invalid or repeated component in uses.");
      }
    }
    return members.get(Language.USES).texts();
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
                Field.optional(Language.USES, Kind.COMPONENT_IDS)));
    return new Original(
        name,
        checkUses(parsed, members),
        members.get(Language.DIMENSION).resourceId(),
        members.get(Language.BOUNDS).box());
  }

  /// Checks dimension spelling and inclusive bounds with the design language's rules.
  public static Assembly assembly(String path, byte[] bytes) {
    return assembly(parse(path, bytes));
  }

  /// Match the actual directory spelling before using the name as a path segment.
  static Assembly assemblyInDirectory(String path, byte[] bytes) {
    Parsed parsed = parse(path, bytes);
    Assembly header = assembly(parsed);
    var place = Positions.at(parsed.source(), parsed.blocks().getFirst().name().offset());
    try {
      ElementScope.of(header.name());
    } catch (IllegalArgumentException invalid) {
      throw new Refusal(
          new Finding.Plain(Code.HEADER, Cause.DIRECTORY_MISMATCH, place),
          Objects.requireNonNull(invalid.getMessage()));
    }
    if (!path.equals(header.name() + "/assembly.ae")) {
      throw new Refusal(
          new Finding.Plain(Code.HEADER, Cause.DIRECTORY_MISMATCH, place),
          "The assembly name must match the directory.");
    }
    return header;
  }

  /// Bind the assembly before comparing its identity with the directory.
  private static Assembly assembly(Parsed parsed) {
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
    String message = "Expected exactly one " + kind + " block.";
    var blocks = parsed.blocks();
    boolean site = kind.equals(BuiltIn.SITE_TYPE);
    if (blocks.isEmpty()) {
      var end = Positions.at(parsed.source(), parsed.source().length());
      if (site)
        throw new Refusal(new Finding.Plain(Code.SITE_FILE, Cause.NO_SITE_BLOCK, end), message);
      throw new Refusal(new Finding.Plain(Code.HEADER, Cause.MISSING_BLOCK, end), message);
    }
    for (int index = 0; index < blocks.size(); index++) {
      var block = blocks.get(index);
      var place = Positions.at(parsed.source(), block.type().offset());
      if (!block.type().text().equals(kind)) {
        throw new Refusal(
            new Finding.Named(Code.BLOCK_TYPE, Cause.NOT_ACCEPTED, place, block.type().text()),
            message);
      }
      if (index > 0) {
        if (site) {
          throw new Refusal(
              new Finding.Plain(Code.SITE_FILE, Cause.SEVERAL_SITE_BLOCKS, place), message);
        }
        throw new Refusal(new Finding.Plain(Code.HEADER, Cause.REPEATED_BLOCK, place), message);
      }
    }
    return blocks.getFirst().name().text();
  }
}
