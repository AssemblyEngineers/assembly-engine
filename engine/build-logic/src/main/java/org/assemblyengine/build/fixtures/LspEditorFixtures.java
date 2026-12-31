package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/// Computes editor examples from grammar trees, fixture registrations and the stored block
/// registry.
final class LspEditorFixtures {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String URI = "file:///site/";
  private static final String LIBRARIES = ".ae/libraries/";
  private static final Comparator<String> ORDER = ReferenceJson::compareCodePoints;
  private static final Pattern HEADER =
      Pattern.compile("([a-z][a-z0-9_]*)\\s+([a-z][a-z0-9_]*)\\s*\\{");
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  // The one open brace of a `properties` member, with the text after it.
  private static final Pattern PROPERTIES_OPEN =
      Pattern.compile("\\bproperties\\s*=\\s*\\{([^{}\\[\\]]*)$");
  private static final Pattern BLOCK_ID = Pattern.compile("\\bblock\\s*=\\s*\"([^\"]*)\"");
  // A property whose value is being written at the end of the braces' text.
  private static final Pattern PROPERTY_VALUE =
      Pattern.compile("([a-z][a-z0-9_]*)\\s*=\\s*[a-z0-9_]*$");
  private static final Pattern MEMBER_PREFIX = Pattern.compile("[a-z][a-z0-9_]*$");
  private static final String ASSIGNMENT = "([a-z][a-z0-9_]*)\\s*=\\s*";
  private static final Pattern VALUE_PREFIX = Pattern.compile(ASSIGNMENT + "(\"?)([^\"\\s]*)$");
  private static final Pattern WORD_VALUE = Pattern.compile(ASSIGNMENT + "([a-z][a-z0-9_]*)");
  private static final Pattern BEFORE_STRING = Pattern.compile(ASSIGNMENT + "$");
  private static final Pattern QUOTED_VALUE = Pattern.compile("\"[^\"\\n]*\"");
  private final Path site;
  private final Language language;
  private final boolean utf32;
  private final Map<String, Kind> kinds = new TreeMap<>(ORDER);

  /// The independently declared members of one fixture kind.
  private record Kind(String component, Map<String, String> members) {
    Kind {
      members = Collections.unmodifiableMap(new LinkedHashMap<>(members));
    }
  }

  /// A declared element and the grammar nodes that locate its block, name and typed references.
  private record Block(
      String path,
      String text,
      String kind,
      String name,
      Ebnf.Symbol node,
      Ebnf.Symbol declaration,
      List<Reference> references) {
    Block {
      references = List.copyOf(references);
    }
  }

  /// A string token of a member registered to name another element.
  private record Reference(String name, Ebnf.Symbol token) {}

  private record CompletionContext(String kind, String text) {}

  /// The source site, grammar, independent declarations and negotiated encoding of a query.
  record Inputs(Path repository, Path site, Language language, boolean utf32) {}

  /// Loads kernel members and independent fixture declarations for the site's used components.
  LspEditorFixtures(Inputs inputs) throws IOException {
    this.site = inputs.site();
    this.language = inputs.language();
    this.utf32 = inputs.utf32();
    register("cells", "kernel", "box:BOX block:RESOURCE_ID adopt:RESOURCE_ID");
    register("protection", "kernel", "box:BOX");
    register("owns", "kernel", "roles:RESOURCE_ID");
    register("downgrade", "kernel", "codes:RESOURCE_ID");
    register("view", "kernel", "box:BOX");

    String siteText =
        Files.isRegularFile(site.resolve("site.ae"))
            ? Files.readString(site.resolve("site.ae"), StandardCharsets.UTF_8)
            : "";
    Path declarations =
        FixtureRoots.resolve(
            inputs.repository(), "engine/conformance/fixtures/lowering/base/kinds.txt");
    if (Files.isRegularFile(declarations)) {
      for (String row : Files.readAllLines(declarations, StandardCharsets.UTF_8)) {
        String[] words = row.split(" ", 3);
        if (words.length >= 2 && siteText.contains("\"" + words[0] + "\"")) {
          register(words[1], words[0], words.length == 3 ? words[2].replace("part ", "") : "");
        }
      }
    }
  }

  /// Computes the standard response without calling language-server code.
  JsonNode answer(JsonNode request) throws IOException {
    JsonNode params = request.path("params");
    String path = params.path("textDocument").path("uri").asString().substring(URI.length());
    String text = Files.readString(site.resolve(path), StandardCharsets.UTF_8);
    String method = request.path("method").asString();
    if (method.equals("textDocument/documentSymbol")) {
      ArrayNode result = JSON.createArrayNode();
      for (Block block : blocks()) {
        if (block.path().equals(path)) {
          var symbol = result.addObject().put("name", block.name()).put("kind", 19);
          symbol.set("location", location(block, block.node()));
        }
      }
      return result;
    }

    int cursor = offset(text, params.path("position"));
    if (LspFixtures.isKit(path)) {
      var kit = new KitEditorFixtures(site, text);
      return switch (method) {
        case "textDocument/completion" -> kit.completion(cursor);
        case "textDocument/hover" ->
            kit.hover(cursor)
                .map(said -> titled(text, said.head(), said.start(), said.end()))
                .orElseGet(JSON::nullNode);
        case "textDocument/definition" -> places(path, text, kit.definition(cursor));
        case "textDocument/references" ->
            places(
                path,
                text,
                kit.references(
                    cursor, params.path("context").path("includeDeclaration").asBoolean()));
        default -> throw new IOException("unsupported kit fixture method " + method);
      };
    }
    return switch (method) {
      case "textDocument/completion" -> completion(text, cursor);
      case "textDocument/hover" -> hover(text, cursor);
      case "textDocument/definition" -> {
        Optional<JsonNode> kit = namedKit(path, cursor);
        yield kit.isPresent() ? kit.get() : navigate(request, path, cursor);
      }
      case "textDocument/references" -> navigate(request, path, cursor);
      default -> throw new IOException("unsupported editor fixture method " + method);
    };
  }

  private JsonNode places(String path, String text, List<KitEditorFixtures.Place> places) {
    var locations = JSON.createArrayNode();
    for (KitEditorFixtures.Place place : places) {
      var location = locations.addObject().put("uri", URI + path);
      location.set("range", span(text, place.start(), place.end()));
    }
    return locations;
  }

  /// The start of the kit that the string of the data member at the cursor names, when the file is
  /// there: a locked library's by its id, and otherwise one under the `data/` of the design's
  /// owner.
  private Optional<JsonNode> namedKit(String path, int cursor) throws IOException {
    for (Block block : blocks()) {
      Kind kind = kinds.get(block.kind());
      if (kind == null || !block.path().equals(path)) continue;
      int[] text = block.text().codePoints().toArray();
      for (Ebnf.Symbol member : Language.all(block.node(), "member")) {
        String name = Language.spelling(text, Language.all(member, "Name").getFirst());
        List<Ebnf.Symbol> strings = Language.all(member, "String");
        if (!"DATA_FILE".equals(kind.members().get(name))
            || strings.size() != 1
            || !contains(block, strings.getFirst(), cursor)) continue;
        String written = JSON.readTree(Language.spelling(text, strings.getFirst())).asString();
        if (!LspFixtures.isKit(written)) continue;
        Optional<String> file = named(path, written);
        if (file.isPresent() && Files.isRegularFile(site.resolve(file.get()))) {
          var locations = JSON.createArrayNode();
          var location = locations.addObject().put("uri", URI + file.get());
          location.set("range", span("", 0, 0));
          return Optional.of(locations);
        }
        return Optional.of(JSON.createArrayNode());
      }
    }
    return Optional.empty();
  }

  private Optional<String> named(String path, String written) throws IOException {
    int colon = written.indexOf(':');
    if (colon < 0) return Optional.of(dataPath(path, written));
    JsonNode digest =
        JSON.readTree(Files.readAllBytes(site.resolve("ae.lock")))
            .path("libraries")
            .path(written.substring(0, colon));
    if (digest.isMissingNode()) return Optional.empty();
    String digits = digest.asString().substring("sha256:".length());
    return Optional.of(LIBRARIES + digits + "/data/" + written.substring(colon + 1));
  }

  /// Names data inputs through registered data-file members, including files absent from disk.
  List<String> dataFiles() throws IOException {
    var paths = new java.util.TreeSet<String>(ORDER);
    for (Block block : blocks()) {
      Kind kind = kinds.get(block.kind());
      if (kind == null) {
        continue;
      }
      int[] text = block.text().codePoints().toArray();
      for (Ebnf.Symbol member : Language.all(block.node(), "member")) {
        String name = Language.spelling(text, Language.all(member, "Name").getFirst());
        List<Ebnf.Symbol> strings = Language.all(member, "String");
        if ("DATA_FILE".equals(kind.members().get(name)) && strings.size() == 1) {
          named(block.path(), JSON.readTree(Language.spelling(text, strings.getFirst())).asString())
              .filter(path -> !excludedInput(path))
              .ifPresent(paths::add);
        }
      }
    }
    return List.copyOf(paths);
  }

  /// A library's data-file members resolve within that library.
  private static String dataPath(String file, String value) {
    if (file.startsWith(LIBRARIES)) {
      int end = file.indexOf('/', LIBRARIES.length());
      return file.substring(0, end + 1) + "data/" + value;
    }
    return "data/" + value;
  }

  /// Reserved data roots require exact spelling. Only the site reserves stores.
  static boolean excludedInput(String path) {
    boolean site = !path.startsWith(LIBRARIES);
    if (!site) {
      int root = path.indexOf('/', LIBRARIES.length());
      if (root < 0) {
        return false;
      }
      path = path.substring(root + 1);
    }
    String[] parts = path.split("/", 3);
    if (!parts[0].equals("data")) {
      return parts[0].matches("(?i:data)");
    }
    if (parts.length < 2) {
      return false;
    }
    String child = parts[1];
    return (site && child.matches("(?i:stores)"))
        || (!child.equals("solved") && child.matches("(?i:solved)"));
  }

  /// Derives element identities and source ranges from all parsed design blocks.
  JsonNode elementMetadata() throws IOException {
    var entries = new ArrayList<JsonNode>();
    for (Block block : blocks()) {
      Kind kind = kinds.get(block.kind());
      if (kind == null) {
        throw new IOException("bound element kind is not registered: " + block.kind());
      }
      var element =
          JSON.createObjectNode()
              .put("path", block.path())
              .put("name", block.name())
              .put("kind", block.kind())
              .put("component", kind.component());
      element.set("range", location(block, block.node()).path("range"));
      entries.add(element);
    }
    entries.sort(
        Comparator.comparing((JsonNode entry) -> entry.path("path").asString(), ORDER)
            .thenComparingInt(entry -> entry.path("range").path("start").path("line").asInt())
            .thenComparingInt(
                entry -> entry.path("range").path("start").path("character").asInt()));
    return JSON.valueToTree(entries);
  }

  /// Recovers the unfinished header or member preceding the cursor without publishing a finding.
  private JsonNode completion(String text, int cursor) throws IOException {
    CompletionContext context = completionContext(text.substring(0, cursor));
    var values = new LinkedHashMap<String, JsonNode>();
    if (context.kind().isEmpty()) {
      completeKinds(context.text(), values);
    } else {
      Kind kind = kinds.get(context.kind());
      if (kind != null) {
        completeBlock(kind, context.text(), values);
      }
    }
    if (values.values().stream().anyMatch(item -> item.has("sortText"))) {
      return completionList(values);
    }
    var sorted = new TreeMap<String, JsonNode>(ORDER);
    sorted.putAll(values);
    return completionList(sorted);
  }

  private void completeKinds(String prefix, Map<String, JsonNode> values) {
    if (!prefix.isEmpty() && !NAME.matcher(prefix).matches()) {
      return;
    }
    for (var entry : kinds.entrySet()) {
      String name = entry.getKey();
      if (name.startsWith(prefix)) {
        values.put(name, item(name, 7, entry.getValue().component()));
      }
    }
  }

  private void completeBlock(Kind kind, String before, Map<String, JsonNode> values)
      throws IOException {
    // `cells` is the one kernel kind with a `block` member.
    boolean cells = "kernel".equals(kind.component()) && kind.members().containsKey("block");
    if (cells && completeProperties(before, values)) {
      return;
    }
    var value = VALUE_PREFIX.matcher(before);
    if (value.find()) {
      String type = kind.members().get(value.group(1));
      // Element names can start with or without a quote. Other values enter value completion only
      // after the opening quote, even if the member has no registered value completions.
      if (!value.group(2).isEmpty() || "ELEMENT".equals(type)) {
        completeValue(type, value.group(3), values);
        return;
      }
    }
    completeMembers(kind, before, values);
  }

  /// Inside the one open brace of a `properties` member, offers the properties the registry gives
  /// the block the element names, or the values of the property being assigned. Gives whether the
  /// cursor is in such a brace, whatever was offered.
  private boolean completeProperties(String before, Map<String, JsonNode> values)
      throws IOException {
    var open = PROPERTIES_OPEN.matcher(before);
    var block = BLOCK_ID.matcher(before);
    if (!open.find()) {
      return false;
    }
    String id = null;
    while (block.find()) {
      id = block.group(1);
    }
    if (id == null) {
      return true;
    }
    Path registry;
    try (Stream<Path> files = Files.list(site.resolve(".ae/registry"))) {
      registry = files.findFirst().orElseThrow();
    }
    JsonNode states =
        JSON.readTree(Files.readAllBytes(registry))
            .path("blocks")
            .path(id)
            .path("states")
            .path("properties");
    String inner = open.group(1);
    var assigning = PROPERTY_VALUE.matcher(inner);
    if (assigning.find()) {
      for (JsonNode value : states.path(assigning.group(1))) {
        values.put(value.asString(), item(value.asString(), 20, assigning.group(1)));
      }
      return true;
    }
    var prefix = MEMBER_PREFIX.matcher(inner);
    String typed = prefix.find() ? prefix.group() : "";
    for (var property : states.properties()) {
      String name = property.getKey();
      if (name.startsWith(typed)
          && !Pattern.compile("\\b" + name + "\\s*=").matcher(inner).find()) {
        var names = new ArrayList<String>();
        property.getValue().forEach(value -> names.add(value.asString()));
        values.put(name, item(name, 10, String.join(", ", names)));
      }
    }
    return true;
  }

  private void completeValue(String type, String prefix, Map<String, JsonNode> values)
      throws IOException {
    if ("ELEMENT".equals(type)) {
      for (Block block : blocks()) {
        if (block.name().startsWith(prefix)) {
          values.put(block.name(), item(block.name(), 18, block.kind()));
        }
      }
    } else if ("RESOURCE_ID".equals(type)) {
      Path registry;
      try (Stream<Path> files = Files.list(site.resolve(".ae/registry"))) {
        registry = files.findFirst().orElseThrow();
      }
      collectIds(JSON.readTree(Files.readAllBytes(registry)), prefix, values);
    }
  }

  private static void completeMembers(Kind kind, String before, Map<String, JsonNode> values) {
    var prefix = MEMBER_PREFIX.matcher(before);
    if (!prefix.find()) {
      return;
    }
    for (var member : kind.members().entrySet()) {
      String name = member.getKey();
      if (name.startsWith(prefix.group())
          && !Pattern.compile("\\b" + name + "\\s*=").matcher(before).find()) {
        var offered =
            JSON.createObjectNode()
                .put("label", name)
                .put("kind", 10)
                .put("detail", member.getValue());
        // The fixture registrations list only required members and have no presentation.
        if (!kind.component().equals("kernel")) {
          offered.put("sortText", String.format(Locale.ROOT, "%010d", values.size()));
          offered.put("documentation", "Required");
          offered.putObject("data").put("required", true);
        }
        values.put(name, offered);
      }
    }
  }

  /// Finds the open top-level block while ignoring braces in strings and comments.
  private static CompletionContext completionContext(String before) {
    String source = maskStringsAndComments(before);
    int depth = 0;
    int boundary = 0;
    String kind = "";
    for (int i = 0; i < source.length(); i++) {
      if (source.charAt(i) == '{') {
        if (depth++ == 0) {
          var header = HEADER.matcher(source.substring(boundary, i + 1));
          if (header.find()) {
            kind = header.group(1);
            boundary = i + 1;
          }
        }
      } else if (source.charAt(i) == '}' && depth > 0 && --depth == 0) {
        kind = "";
        boundary = i + 1;
      }
    }
    return new CompletionContext(kind, before.substring(boundary).stripLeading());
  }

  /// Keeps string offsets aligned with the original text so completion can still read value
  /// prefixes.
  private static String maskStringsAndComments(String before) {
    char[] masked = before.toCharArray();
    boolean quoted = false;
    boolean comment = false;
    boolean escaped = false;
    for (int i = 0; i < masked.length; i++) {
      char c = masked[i];
      if (comment) {
        comment = c != '\n';
        if (comment) {
          masked[i] = ' ';
        }
      } else if (quoted) {
        masked[i] = ' ';
        if (escaped) {
          escaped = false;
        } else if (c == '\\') {
          escaped = true;
        } else if (c == '"') {
          quoted = false;
        }
      } else if (c == '"' || c == '#') {
        quoted = c == '"';
        comment = c == '#';
        masked[i] = ' ';
      }
    }
    return new String(masked);
  }

  /// Reads registered block ids from the registry's string values and object keys.
  private static void collectIds(JsonNode node, String prefix, Map<String, JsonNode> values) {
    if (node.isString()
        && node.asString().startsWith(prefix)
        && node.asString().matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
      values.put(node.asString(), item(node.asString(), 12, "RESOURCE_ID"));
    } else if (node.isObject()) {
      for (var member : node.properties()) {
        if (member.getKey().startsWith(prefix) && member.getKey().contains(":")) {
          values.put(member.getKey(), item(member.getKey(), 12, "RESOURCE_ID"));
        }
        collectIds(member.getValue(), prefix, values);
      }
    } else if (node.isArray()) {
      for (JsonNode value : node) {
        collectIds(value, prefix, values);
      }
    }
  }

  /// Declaration names and quoted values claim their spans even when they have no hover title.
  private JsonNode hover(String text, int cursor) throws IOException {
    Kind block = kinds.get(lastHeaderKind(text.substring(0, cursor)));
    MatchResult name = matchAt(HEADER, 2, text, cursor);
    if (name != null) {
      return declaresElement(name.group(1))
          ? titled(text, name.group(1) + " " + name.group(2), name.start(2), name.end(2))
          : JSON.nullNode();
    }
    MatchResult string = matchAt(QUOTED_VALUE, 0, text, cursor);
    if (string != null) {
      return hoverString(text, block, string);
    }
    MatchResult wordValue = matchAt(WORD_VALUE, 2, text, cursor);
    if (wordValue != null
        && block != null
        && "ELEMENT".equals(block.members().get(wordValue.group(1)))) {
      String value = wordValue.group(2);
      return titled(text, referenceTitle(value, value), wordValue.start(2), wordValue.end(2));
    }
    return hoverWord(text, block, matchAt(NAME, 0, text, cursor));
  }

  private static String lastHeaderKind(String before) {
    String kind = "";
    var headers = HEADER.matcher(before);
    while (headers.find()) {
      kind = headers.group(1);
    }
    return kind;
  }

  private static MatchResult matchAt(Pattern pattern, int group, String text, int cursor) {
    var matches = pattern.matcher(text);
    while (matches.find()) {
      if (matches.start(group) <= cursor && cursor < matches.end(group)) {
        return matches.toMatchResult();
      }
    }
    return null;
  }

  private JsonNode hoverString(String text, Kind block, MatchResult string) throws IOException {
    var member = BEFORE_STRING.matcher(text.substring(0, string.start()));
    String type =
        member.find() && block != null ? block.members().getOrDefault(member.group(1), "") : "";
    String spelling = string.group();
    String title =
        switch (type) {
          case "ELEMENT" -> referenceTitle(spelling.substring(1, spelling.length() - 1), spelling);
          case "RESOURCE_ID", "DATA_FILE" -> spelling;
          default -> null;
        };
    return title == null ? JSON.nullNode() : titled(text, title, string.start(), string.end());
  }

  private JsonNode hoverWord(String text, Kind block, MatchResult word) {
    if (word == null) {
      return JSON.nullNode();
    }
    String spelling = word.group();
    Kind kind = kinds.get(spelling);
    if (kind != null) {
      return titled(text, spelling + " (" + kind.component() + ")", word.start(), word.end());
    }
    String type = block == null ? null : block.members().get(spelling);
    return type == null
        ? JSON.nullNode()
        : titled(text, spelling + ": " + type, word.start(), word.end());
  }

  private boolean declaresElement(String name) {
    Kind kind = kinds.get(name);
    return kind != null && (!kind.component().equals("kernel") || name.equals("cells"));
  }

  private String referenceTitle(String name, String spelling) throws IOException {
    List<Block> declarations =
        blocks().stream()
            .filter(block -> block.name().equals(name) && declaresElement(block.kind()))
            .toList();
    return declarations.size() == 1 ? declarations.getFirst().kind() + " " + name : spelling;
  }

  /// A plaintext hover whose title is given, over a range of the text.
  private JsonNode titled(String text, String title, int start, int end) {
    var result = JSON.createObjectNode();
    result.putObject("contents").put("kind", "plaintext").put("value", title);
    result.set("range", span(text, start, end));
    return result;
  }

  /// Follows only members declared as element references and optionally includes the declaration.
  private JsonNode navigate(JsonNode request, String path, int cursor) throws IOException {
    List<Block> blocks = blocks();
    String name = "";
    boolean onReference = false;
    for (Block block : blocks) {
      if (!block.path().equals(path)) {
        continue;
      }
      if (contains(block, block.declaration(), cursor)) {
        name = block.name();
      }
      for (Reference reference : block.references()) {
        if (contains(block, reference.token(), cursor)) {
          name = reference.name();
          onReference = true;
        }
      }
    }
    var selected = new ArrayList<Block>();
    for (Block block : blocks) {
      if (block.name().equals(name)) {
        selected.add(block);
      }
    }
    ArrayNode result = JSON.createArrayNode();
    if (selected.size() != 1) {
      return result;
    }
    Block declaration = selected.getFirst();
    if (request.path("method").asString().equals("textDocument/definition")) {
      if (onReference) {
        result.add(location(declaration, declaration.node()));
      }
      return result;
    }
    var locations = new ArrayList<JsonNode>();
    if (request.path("params").path("context").path("includeDeclaration").asBoolean()) {
      locations.add(location(declaration, declaration.declaration()));
    }
    for (Block block : blocks) {
      for (Reference reference : block.references()) {
        if (reference.name().equals(name)) {
          locations.add(location(block, reference.token()));
        }
      }
    }
    locations.sort(
        Comparator.comparing((JsonNode n) -> n.path("uri").asString(), ORDER)
            .thenComparingInt(n -> n.path("range").path("start").path("line").asInt())
            .thenComparingInt(n -> n.path("range").path("start").path("character").asInt()));
    locations.forEach(result::add);
    return result;
  }

  /// Enumerates parsed top-level elements and identifies strings only through their member type.
  private List<Block> blocks() throws IOException {
    var blocks = new ArrayList<Block>();
    List<String> paths;
    try (Stream<Path> files = Files.walk(site)) {
      paths =
          files
              .filter(Files::isRegularFile)
              .map(p -> site.relativize(p).toString().replace('\\', '/'))
              .toList();
    }
    var libraries = new ArrayList<String>();
    Path lock = site.resolve("ae.lock");
    if (Files.isRegularFile(lock)) {
      for (var library : JSON.readTree(Files.readAllBytes(lock)).path("libraries").properties()) {
        libraries.add(LIBRARIES + library.getValue().asString().substring("sha256:".length()));
      }
    }
    for (String path : Language.files(paths, libraries)) {
      if (excludedInput(path)) continue;
      Path file = site.resolve(path);
      var parsed = language.read(path, Files.readAllBytes(file));
      if (parsed.source().tree().isEmpty()) {
        continue;
      }
      String text = Files.readString(file, StandardCharsets.UTF_8);
      for (Ebnf.Symbol block : Language.all(parsed.source().tree().orElseThrow(), "block")) {
        List<Ebnf.Symbol> names = Language.all(block, "Name");
        String kindName = Language.spelling(parsed.source().text(), names.get(0));
        if (List.of("site", "protection", "owns", "downgrade", "view").contains(kindName)) {
          continue;
        }
        String name = Language.spelling(parsed.source().text(), names.get(1));
        var references = new ArrayList<Reference>();
        Kind kind = kinds.get(kindName);
        if (kind != null) {
          for (Ebnf.Symbol member : Language.all(block, "member")) {
            String memberName =
                Language.spelling(parsed.source().text(), Language.all(member, "Name").getFirst());
            List<Ebnf.Symbol> strings = Language.all(member, "String");
            List<Ebnf.Symbol> words = Language.all(member, "Word");
            if ("ELEMENT".equals(kind.members().get(memberName))
                && strings.size() + words.size() == 1) {
              if (strings.size() == 1) {
                String quoted = Language.spelling(parsed.source().text(), strings.getFirst());
                references.add(new Reference(JSON.readTree(quoted).asString(), strings.getFirst()));
              } else {
                references.add(
                    new Reference(
                        Language.spelling(parsed.source().text(), words.getFirst()),
                        words.getFirst()));
              }
            }
          }
        }
        blocks.add(
            new Block(path, text, kindName, name, block, names.get(1), List.copyOf(references)));
      }
    }
    return List.copyOf(blocks);
  }

  /// Parses a fixture kind's member declarations once into its lookup table.
  private void register(String name, String component, String members) {
    var types = new LinkedHashMap<String, String>();
    for (String member : members.split(" ")) {
      String[] pair = member.split(":");
      if (pair.length == 2) {
        types.put(pair[0], pair[1].toUpperCase(Locale.ROOT));
      }
    }
    kinds.put(name, new Kind(component, types));
  }

  /// Converts a grammar token or block to a document location.
  private JsonNode location(Block block, Ebnf.Symbol node) {
    var location = JSON.createObjectNode().put("uri", URI + block.path());
    location.set(
        "range",
        span(
            block.text(),
            block.text().offsetByCodePoints(0, node.start()),
            block.text().offsetByCodePoints(0, node.end())));
    return location;
  }

  private static boolean contains(Block block, Ebnf.Symbol node, int cursor) {
    int codePoints = block.text().codePointCount(0, cursor);
    return node.start() <= codePoints && codePoints < node.end();
  }

  private static JsonNode item(String label, int kind, String detail) {
    return JSON.createObjectNode().put("label", label).put("kind", kind).put("detail", detail);
  }

  private static JsonNode completionList(Map<String, JsonNode> items) {
    var result = JSON.createObjectNode().put("isIncomplete", false);
    result.set("items", JSON.valueToTree(items.values()));
    return result;
  }

  /// Produces a half-open negotiated range for a pair of string offsets.
  private JsonNode span(String text, int start, int end) {
    var span = JSON.createObjectNode();
    span.set("start", position(text, start));
    span.set("end", position(text, end));
    return span;
  }

  /// Counts protocol character units after the most recent line ending.
  private JsonNode position(String text, int offset) {
    int line = 0;
    int start = 0;
    for (int i = 0; i < offset; i++) {
      if (text.charAt(i) == '\n') {
        line++;
        start = i + 1;
      }
    }
    return JSON.createObjectNode()
        .put("line", line)
        .put("character", utf32 ? text.codePointCount(start, offset) : offset - start);
  }

  /// Clamps a character past its line's end as the protocol requires.
  private int offset(String text, JsonNode position) {
    int start = 0;
    for (int line = 0; line < position.path("line").asInt(); line++) {
      start = text.indexOf('\n', start) + 1;
    }
    int newline = text.indexOf('\n', start);
    int end = newline < 0 ? text.length() : newline;
    int count = position.path("character").asInt();
    return utf32
        ? text.offsetByCodePoints(start, Math.min(count, text.codePointCount(start, end)))
        : Math.min(end, start + count);
  }
}
