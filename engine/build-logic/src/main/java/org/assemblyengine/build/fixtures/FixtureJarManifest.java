package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// The complete, strictly typed inventory of source-built archives and deliberately retained
/// inputs.
record FixtureJarManifest(
    Map<String, Unit> units,
    Map<String, Archive> archives,
    List<Output> outputs,
    List<Retained> retained) {
  /// The compiler profile is independent of the archive and component dependency graphs.
  enum Compiler {
    RELEASE25,
    RELEASE25_DEBUG_LINES,
    PATCH_JAVA_XML
  }

  /// A separate compiler invocation whose dependency order is explicitly declared.
  record Unit(List<String> sources, List<String> classpath, Compiler compiler) {}

  /// An archive either assembles declared entries or transforms another generated archive.
  sealed interface Archive permits Entries, Copy {}

  /// Entries preserve their declared order in both ZIP directories.
  record Entries(List<Entry> entries, String comment) implements Archive {}

  /// Copies refer only to generated archive keys, never committed binary templates.
  record Copy(String archive, List<Transform> transformations) implements Archive {}

  /// A payload's source cannot be confused with an archive envelope or a compiler input.
  sealed interface Data permits Resource, Compiled, Zeros, Nested, Generated {}

  /// An exact noncompiled resource, including malformed descriptors and manifest bytes.
  record Resource(String path) implements Data {}

  /// A class emitted by one named compiler invocation.
  record Compiled(String unit, String path) implements Data {}

  /// Zero padding and deliberately unbuilt classes have an explicit byte count.
  record Zeros(int count) implements Data {}

  /// Nested parts are generated through the same archive dependency graph as outer jars.
  record Nested(String archive) implements Data {}

  /// Class construction profiles preserve independent constant-pool layouts.
  enum ClassProfile {
    CLASSFILE,
    HISTORICAL_VANILLA
  }

  /// Data-only pack classes name their serializer separately from their class version.
  record Generated(String className, int majorVersion, ClassProfile profile) implements Data {}

  /// An entry has an explicit payload, exact envelope fields and ordered named mutations.
  record Entry(String name, Data data, Metadata metadata, List<Transform> transformations) {}

  /// A descriptor's presence and signature are preserved independently of compression.
  enum Descriptor {
    NONE,
    SIGNED,
    UNSIGNED
  }

  /// ZIP envelope fields are unsigned numeric values or exact lowercase hexadecimal bytes.
  record Metadata(
      int madeBy,
      int needed,
      int flags,
      int method,
      int dosTime,
      int dosDate,
      String localExtra,
      String centralExtra,
      String comment,
      int internalAttributes,
      long externalAttributes,
      Descriptor descriptor) {}

  /// Closed mutations contain explicit operands and never infer behavior from fixture paths.
  enum Kind {
    CLASS_MAJOR,
    NOT_A_CLASS,
    CALL_OWNER,
    JOIN_PARAMETER,
    JOIN_BOOTSTRAP,
    RESIZE_PADDING,
    PART_LOCAL_NAME,
    PART_CRC,
    PART_SIZE,
    DUPLICATE_CLASS,
    DUPLICATE_ENTRY,
    DISTRIBUTION_COMMENT,
    DISTRIBUTION_TRUNCATE,
    DISTRIBUTION_APPEND_ZERO,
    DISTRIBUTION_FLIP,
    DISTRIBUTION_DAMAGED,
    DISTRIBUTION_BROKEN
  }

  /// Each operation's operand object is checked against its closed schema during parsing.
  record Transform(Kind kind, Node operands) {}

  /// Output paths retain their literal identity even when they intentionally disagree with a
  /// digest.
  record Output(String path, String archive, String sha256, String caseName) {}

  /// A retained input is an intentional malformed or unbuilt byte sequence, not a fallback.
  record Retained(String path, String sha256, String caseName, String reason) {}

  /// Reads strict UTF-8 JSON with duplicate detection, trailing-token refusal and closed members.
  static FixtureJarManifest read(Path path) throws IOException {
    Node root = readJson(path);
    root.members(Set.of("format", "units", "archives", "outputs", "retained"), Set.of());
    root.get("format").integer(1, 1);

    var units = new LinkedHashMap<String, Unit>();
    for (var member : root.get("units").object().properties()) {
      units.put(key(member.getKey()), unit(new Node(member.getValue(), "unit " + member.getKey())));
    }
    var archives = new LinkedHashMap<String, Archive>();
    for (var member : root.get("archives").object().properties()) {
      archives.put(
          key(member.getKey()), archive(new Node(member.getValue(), "archive " + member.getKey())));
    }
    List<Output> outputs = new ArrayList<>();
    for (Node row : root.get("outputs").array()) {
      row.members(Set.of("path", "archive", "sha256", "case"), Set.of("literal-path-reason"));
      if (row.optional("literal-path-reason").isPresent())
        row.get("literal-path-reason").nonempty();
      outputs.add(
          new Output(
              row.get("path").path(),
              row.get("archive").nonempty(),
              row.get("sha256").digest(),
              row.get("case").nonempty()));
    }
    List<Retained> retained = new ArrayList<>();
    for (Node row : root.get("retained").array()) {
      row.members(Set.of("path", "sha256", "case", "reason"), Set.of());
      retained.add(
          new Retained(
              row.get("path").path(),
              row.get("sha256").digest(),
              row.get("case").nonempty(),
              row.get("reason").nonempty()));
    }
    if (outputs.isEmpty() && retained.isEmpty()) {
      throw new IOException(path + ": empty fixture jar inventory");
    }
    return new FixtureJarManifest(units, archives, outputs, retained);
  }

  /// Uses the same strict syntax for the recipe and its separately reviewed inventory catalog.
  static Node readJson(Path path) throws IOException {
    String text =
        StandardCharsets.UTF_8
            .newDecoder()
            .decode(ByteBuffer.wrap(Files.readAllBytes(path)))
            .toString();
    var factory =
        JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    var mapper = new ObjectMapper(factory);
    try {
      JsonNode parsed =
          mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text);
      return new Node(parsed, path.toString());
    } catch (tools.jackson.core.JacksonException failure) {
      throw new IOException(path + ": invalid fixture JSON", failure);
    }
  }

  /// Reads compiler profiles once and rejects accidental duplicate classpath and source roots.
  private static Unit unit(Node node) throws IOException {
    node.members(Set.of("sources", "classpath", "compiler"), Set.of());
    List<String> sources = new ArrayList<>();
    for (Node source : node.get("sources").array()) {
      String path = source.path();
      if (sources.contains(path)) throw source.error("duplicate source root");
      sources.add(path);
    }
    if (sources.isEmpty()) throw node.error("empty compilation source roots");
    List<String> classpath = new ArrayList<>();
    for (Node dependency : node.get("classpath").array()) {
      String name = dependency.nonempty();
      if (classpath.contains(name)) throw dependency.error("duplicate compilation dependency");
      classpath.add(name);
    }
    Compiler compiler =
        switch (node.get("compiler").text()) {
          case "release25" -> Compiler.RELEASE25;
          case "release25-debug-lines" -> Compiler.RELEASE25_DEBUG_LINES;
          case "patch-java.xml" -> Compiler.PATCH_JAVA_XML;
          default -> throw node.error("unknown compiler profile");
        };
    return new Unit(sources, classpath, compiler);
  }

  /// Separates entry assembly from generated-byte copies without accepting extra record members.
  private static Archive archive(Node node) throws IOException {
    if (node.optional("copy").isPresent()) {
      node.members(Set.of("copy", "transformations"), Set.of());
      return new Copy(node.get("copy").nonempty(), transforms(node.get("transformations")));
    }
    node.members(Set.of("entries", "comment"), Set.of());
    List<Entry> entries = new ArrayList<>();
    for (Node entry : node.get("entries").array()) {
      entry.members(Set.of("name", "data", "metadata", "transformations"), Set.of());
      String name = entry.get("name").nonempty();
      if (name.indexOf('\0') >= 0 || name.getBytes(StandardCharsets.UTF_8).length > 65535) {
        throw entry.error("ZIP entry name is invalid or too long");
      }
      entries.add(
          new Entry(
              name,
              data(entry.get("data")),
              metadata(entry.get("metadata")),
              transforms(entry.get("transformations"))));
    }
    return new Entries(entries, node.get("comment").hex());
  }

  /// Payload alternatives are exclusive, and class resources cannot be encoded as ordinary files.
  private static Data data(Node node) throws IOException {
    node.object();
    if (node.value().size() != 1) throw node.error("data needs exactly one source");
    var member = node.value().properties().iterator().next();
    Node value = node.get(member.getKey());
    return switch (member.getKey()) {
      case "file" -> new Resource(value.path());
      case "class" -> {
        value.members(Set.of("unit", "path"), Set.of());
        String path = value.get("path").path();
        if (!path.endsWith(".class")) throw value.error("compiled payload is not a class path");
        yield new Compiled(value.get("unit").nonempty(), path);
      }
      case "zeros" -> new Zeros((int) value.integer(0, Integer.MAX_VALUE));
      case "archive" -> new Nested(value.nonempty());
      case "generated" -> {
        value.members(Set.of("generator", "className", "majorVersion", "profile"), Set.of());
        if (!value.get("generator").text().equals("empty-component"))
          throw value.error("unknown class generator");
        String name = value.get("className").nonempty();
        if (!name.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
          throw value.error("invalid generated binary class name");
        ClassProfile profile =
            switch (value.get("profile").text()) {
              case "classfile" -> ClassProfile.CLASSFILE;
              case "historical-vanilla" -> ClassProfile.HISTORICAL_VANILLA;
              default -> throw value.error("unknown class construction profile");
            };
        yield new Generated(name, (int) value.get("majorVersion").integer(45, 65535), profile);
      }
      default -> throw node.error("unknown payload source " + member.getKey());
    };
  }

  /// Numeric ZIP fields are range checked rather than silently narrowed by the serializer.
  private static Metadata metadata(Node node) throws IOException {
    node.members(
        Set.of(
            "madeBy",
            "needed",
            "flags",
            "method",
            "dosTime",
            "dosDate",
            "localExtra",
            "centralExtra",
            "comment",
            "internalAttributes",
            "externalAttributes",
            "descriptor"),
        Set.of());
    int method = (int) node.get("method").integer(0, 8);
    if (method != 0 && method != 8) throw node.error("ZIP method must be stored or deflated");
    Descriptor descriptor =
        switch (node.get("descriptor").text()) {
          case "none" -> Descriptor.NONE;
          case "signed" -> Descriptor.SIGNED;
          case "unsigned" -> Descriptor.UNSIGNED;
          default -> throw node.error("unknown data descriptor form");
        };
    int flags = (int) node.get("flags").integer(0, 65535);
    if (((flags & 8) != 0) != (descriptor != Descriptor.NONE))
      throw node.error("ZIP descriptor disagrees with flags");
    return new Metadata(
        (int) node.get("madeBy").integer(0, 65535),
        (int) node.get("needed").integer(0, 65535),
        flags,
        method,
        (int) node.get("dosTime").integer(0, 65535),
        (int) node.get("dosDate").integer(0, 65535),
        node.get("localExtra").hex(),
        node.get("centralExtra").hex(),
        node.get("comment").hex(),
        (int) node.get("internalAttributes").integer(0, 65535),
        node.get("externalAttributes").integer(0, 0xffffffffL),
        descriptor);
  }

  /// Each named mutation accepts exactly its explicit operands; unsupported operations fail early.
  private static List<Transform> transforms(Node node) throws IOException {
    List<Transform> result = new ArrayList<>();
    for (Node operation : node.array()) {
      String name = operation.get("type").text();
      Kind kind =
          switch (name) {
            case "class-major" -> Kind.CLASS_MAJOR;
            case "not-a-class" -> Kind.NOT_A_CLASS;
            case "call-owner" -> Kind.CALL_OWNER;
            case "join-parameter" -> Kind.JOIN_PARAMETER;
            case "join-bootstrap" -> Kind.JOIN_BOOTSTRAP;
            case "resize-padding" -> Kind.RESIZE_PADDING;
            case "part-local-name" -> Kind.PART_LOCAL_NAME;
            case "part-crc" -> Kind.PART_CRC;
            case "part-size" -> Kind.PART_SIZE;
            case "duplicate-class" -> Kind.DUPLICATE_CLASS;
            case "duplicate-entry" -> Kind.DUPLICATE_ENTRY;
            case "distribution-comment" -> Kind.DISTRIBUTION_COMMENT;
            case "distribution-truncate" -> Kind.DISTRIBUTION_TRUNCATE;
            case "distribution-append-zero" -> Kind.DISTRIBUTION_APPEND_ZERO;
            case "distribution-flip" -> Kind.DISTRIBUTION_FLIP;
            case "distribution-damaged" -> Kind.DISTRIBUTION_DAMAGED;
            case "distribution-broken" -> Kind.DISTRIBUTION_BROKEN;
            default -> throw operation.error("unknown transformation " + name);
          };
      Set<String> operands =
          switch (kind) {
            case CLASS_MAJOR -> Set.of("type", "major");
            case NOT_A_CLASS -> Set.of("type", "case");
            case CALL_OWNER -> Set.of("type", "method", "owner");
            case JOIN_PARAMETER -> Set.of("type", "from", "to");
            case JOIN_BOOTSTRAP -> Set.of("type", "method");
            case RESIZE_PADDING -> Set.of("type", "entry", "total");
            case PART_LOCAL_NAME -> Set.of("type", "entry", "localName");
            case PART_CRC -> Set.of("type", "entry", "value");
            case PART_SIZE -> Set.of("type", "entry", "size");
            case DUPLICATE_CLASS -> Set.of("type", "entry", "name");
            case DUPLICATE_ENTRY -> Set.of("type", "entry");
            case DISTRIBUTION_COMMENT -> Set.of("type", "comment");
            case DISTRIBUTION_TRUNCATE -> Set.of("type", "size");
            case DISTRIBUTION_FLIP -> Set.of("type", "offset", "xor");
            case DISTRIBUTION_APPEND_ZERO, DISTRIBUTION_DAMAGED, DISTRIBUTION_BROKEN ->
                Set.of("type");
          };
      operation.members(operands, Set.of());
      result.add(new Transform(kind, operation));
    }
    return result;
  }

  private static String key(String name) throws IOException {
    if (name.isBlank()) throw new IOException("empty manifest key");
    return name;
  }

  /// A JSON location reports actionable input errors without coercing strings, numbers or nulls.
  record Node(JsonNode value, String location) {
    IOException error(String message) {
      return new IOException(location + ": " + message);
    }

    /// Checks the entire object shape, including unknown members and missing required members.
    void members(Set<String> required, Set<String> optional) throws IOException {
      object();
      for (String name : required) {
        if (!value.has(name)) throw error("missing member " + name);
      }
      for (var member : value.properties()) {
        if (!required.contains(member.getKey()) && !optional.contains(member.getKey()))
          throw error("unknown member " + member.getKey());
      }
    }

    JsonNode object() throws IOException {
      if (value == null || !value.isObject()) throw error("expected object");
      return value;
    }

    Node get(String name) throws IOException {
      object();
      if (!value.has(name)) throw error("missing member " + name);
      return new Node(value.get(name), location + "/" + name);
    }

    Optional<Node> optional(String name) throws IOException {
      object();
      return value.has(name)
          ? Optional.of(new Node(value.get(name), location + "/" + name))
          : Optional.empty();
    }

    /// Reads array elements without accepting object iteration or scalar coercion.
    List<Node> array() throws IOException {
      if (value == null || !value.isArray()) throw error("expected array");
      List<Node> result = new ArrayList<>();
      for (int index = 0; index < value.size(); index++) {
        result.add(new Node(value.get(index), location + "/" + index));
      }
      return result;
    }

    String text() throws IOException {
      if (value == null || !value.isString()) throw error("expected string");
      return value.stringValue();
    }

    String nonempty() throws IOException {
      String text = text();
      if (text.isBlank()) throw error("expected nonempty string");
      return text;
    }

    /// Reads normalized slash-separated repository or entry paths without filesystem guessing.
    String path() throws IOException {
      String text = nonempty();
      if (text.startsWith("/")
          || text.indexOf('\\') >= 0
          || text.indexOf(':') >= 0
          || text.indexOf('\0') >= 0) throw error("path is not relative and normalized");
      for (String segment : text.split("/", -1)) {
        if (segment.isEmpty() || segment.equals(".") || segment.equals(".."))
          throw error("path is not relative and normalized");
      }
      return text;
    }

    /// ZIP integers must fit the exact unsigned range of their destination field.
    long integer(long minimum, long maximum) throws IOException {
      if (value == null || !value.isIntegralNumber() || !value.canConvertToLong())
        throw error("expected integer");
      long number = value.longValue();
      if (number < minimum || number > maximum)
        throw error("integer outside " + minimum + ".." + maximum);
      return number;
    }

    /// Reads exact hexadecimal ZIP metadata without accepting alternate spellings.
    String hex() throws IOException {
      String text = text();
      if (!text.matches("(?:[0-9a-f]{2})*")) throw error("expected lowercase hexadecimal bytes");
      if (text.length() > 131070) throw error("ZIP byte field exceeds 65535 bytes");
      return text;
    }

    /// Requires a complete lowercase actual-byte SHA-256 fingerprint.
    String digest() throws IOException {
      String text = text();
      if (!text.matches("[0-9a-f]{64}")) throw error("expected lowercase SHA-256");
      return text;
    }
  }
}
