package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/// Computes editor examples from grammar trees, fixture registrations and the stored block registry.
final class LspEditorFixtures {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String URI = "file:///site/";
  private static final String LIBRARIES = ".ae/libraries/";
  private static final Comparator<String> ORDER = ReferenceJson::compareCodePoints;
  private static final Pattern HEADER = Pattern.compile("([a-z][a-z0-9_]*)\\s+([a-z][a-z0-9_]*)\\s*\\{");
  private final Path site;
  private final Language language;
  private final boolean utf32;
  private final Map<String, Kind> kinds = new TreeMap<>(ORDER);

  /// The independently declared members of one fixture kind.
  private record Kind(String component, Map<String, String> members) {
    Kind {
      members = Map.copyOf(members);
    }
  }

  /// A declared element and the grammar nodes that locate its block, name and typed references.
  private record Block(String path, String text, String kind, String name, Ebnf.Symbol node, Ebnf.Symbol declaration, List<Reference> references) {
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

    String siteText = Files.isRegularFile(site.resolve("site.ae")) ? Files.readString(site.resolve("site.ae"), StandardCharsets.UTF_8) : "";
    Path declarations = FixtureRoots.resolve(inputs.repository(), "engine/conformance/fixtures/lowering/base/kinds.txt");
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
    return switch (method) {
      case "textDocument/completion" -> completion(text, cursor);
      case "textDocument/hover" -> hover(text, cursor);
      case "textDocument/definition", "textDocument/references" -> navigate(request, path, cursor);
      default -> throw new IOException("unsupported editor fixture method " + method);
    };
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
          String path = dataPath(block.path(), JSON.readTree(Language.spelling(text, strings.getFirst())).asString());
          if (!excludedInput(path)) paths.add(path);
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
      var element = JSON.createObjectNode().put("path", block.path()).put("name", block.name())
          .put("kind", block.kind()).put("component", kind.component());
      element.set("range", location(block, block.node()).path("range"));
      entries.add(element);
    }
    entries.sort(Comparator.comparing((JsonNode entry) -> entry.path("path").asString(), ORDER)
        .thenComparingInt(entry -> entry.path("range").path("start").path("line").asInt())
        .thenComparingInt(entry -> entry.path("range").path("start").path("character").asInt()));
    return JSON.valueToTree(entries);
  }

  /// Recovers the unfinished header or member preceding the cursor without publishing a finding.
  private JsonNode completion(String text, int cursor) throws IOException {
    CompletionContext context = completionContext(text.substring(0, cursor));
    String before = context.text();
    var values = new TreeMap<String, JsonNode>(ORDER);
    String kindName = context.kind();
    if (kindName.isEmpty()) {
      if (before.matches("[a-z][a-z0-9_]*") || before.isEmpty()) {
        for (var entry : kinds.entrySet()) {
          if (entry.getKey().startsWith(before)) {
            values.put(entry.getKey(), item(entry.getKey(), 7, entry.getValue().component()));
          }
        }
      }
      return completionList(values);
    }

    Kind kind = kinds.get(kindName);
    if (kind == null) {
      return completionList(values);
    }
    var value = Pattern.compile("([a-z][a-z0-9_]*)\\s*=\\s*(\"?)([^\"\\s]*)$").matcher(before);
    if (value.find() && (!value.group(2).isEmpty() || "ELEMENT".equals(kind.members().get(value.group(1))))) {
      String type = kind.members().get(value.group(1));
      String prefix = value.group(3);
      // A word names an element after `= `, and a quote there starts a string, which is never a name.
      if ("ELEMENT".equals(type) && value.group(2).isEmpty()) {
        for (Block block : blocks()) {
          if (block.name().startsWith(prefix)) {
            values.put(block.name(), item(block.name(), 18, block.kind()));
          }
        }
      } else if ("ELEMENT".equals(type)) {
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
    } else {
      var prefix = Pattern.compile("([a-z][a-z0-9_]*)$").matcher(before);
      if (prefix.find()) {
        for (var member : kind.members().entrySet()) {
          if (member.getKey().startsWith(prefix.group()) && !Pattern.compile("\\b" + member.getKey() + "\\s*=").matcher(before).find()) {
            values.put(member.getKey(), item(member.getKey(), 10, member.getValue()));
          }
        }
      }
    }
    return completionList(values);
  }

  /// Finds the open top-level block while ignoring braces in strings and comments.
  private static CompletionContext completionContext(String before) {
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
    String source = new String(masked);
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

  /// Reads registered block ids from the registry's string values and object keys.
  private static void collectIds(JsonNode node, String prefix, Map<String, JsonNode> values) {
    if (node.isString() && node.asString().startsWith(prefix) && node.asString().matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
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

  /// Resolves kind, member, element name and string value tokens against independent registration
  /// metadata. The expected value is the hover's title line; its prose is not derived here.
  private JsonNode hover(String text, int cursor) throws IOException {
    var tokens = Pattern.compile("[a-z][a-z0-9_]*").matcher(text);
    String blockKind = "";
    var headers = HEADER.matcher(text.substring(0, cursor));
    while (headers.find()) {
      blockKind = headers.group(1);
    }
    var names = HEADER.matcher(text);
    while (names.find()) {
      Kind kind = kinds.get(names.group(1));
      boolean element = kind != null && (!kind.component().equals("kernel") || names.group(1).equals("cells"));
      if (names.start(2) <= cursor && cursor < names.end(2)) {
        return element ? titled(text, names.group(1) + " " + names.group(2), names.start(2), names.end(2)) : JSON.nullNode();
      }
    }
    var strings = Pattern.compile("\"[^\"\\n]*\"").matcher(text);
    while (strings.find()) {
      if (strings.start() <= cursor && cursor < strings.end()) {
        var member = Pattern.compile("([a-z][a-z0-9_]*)\\s*=\\s*$").matcher(text.substring(0, strings.start()));
        String type = member.find() && kinds.containsKey(blockKind) ? kinds.get(blockKind).members().getOrDefault(member.group(1), "") : "";
        String value = strings.group().substring(1, strings.group().length() - 1);
        if (type.equals("ELEMENT")) {
          List<Block> declared = blocks().stream()
              .filter(b -> b.name().equals(value) && kinds.containsKey(b.kind())
                  && (!kinds.get(b.kind()).component().equals("kernel") || b.kind().equals("cells")))
              .toList();
          String title = declared.size() == 1 ? declared.getFirst().kind() + " " + value : strings.group();
          return titled(text, title, strings.start(), strings.end());
        }
        return type.equals("RESOURCE_ID") || type.equals("DATA_FILE")
            ? titled(text, strings.group(), strings.start(), strings.end())
            : JSON.nullNode();
      }
    }
    var elementWords = Pattern.compile("([a-z][a-z0-9_]*)\\s*=\\s*([a-z][a-z0-9_]*)").matcher(text);
    while (elementWords.find()) {
      if (elementWords.start(2) <= cursor && cursor < elementWords.end(2)
          && kinds.containsKey(blockKind)
          && "ELEMENT".equals(kinds.get(blockKind).members().get(elementWords.group(1)))) {
        String value = elementWords.group(2);
        List<Block> declared = blocks().stream()
            .filter(b -> b.name().equals(value) && kinds.containsKey(b.kind())
                && (!kinds.get(b.kind()).component().equals("kernel") || b.kind().equals("cells")))
            .toList();
        String title = declared.size() == 1 ? declared.getFirst().kind() + " " + value : value;
        return titled(text, title, elementWords.start(2), elementWords.end(2));
      }
    }
    while (tokens.find()) {
      if (tokens.start() <= cursor && cursor < tokens.end()) {
        String word = tokens.group();
        String value = "";
        Kind kind = kinds.get(word);
        if (kind != null) {
          value = word + " (" + kind.component() + ")";
        } else if (kinds.containsKey(blockKind) && kinds.get(blockKind).members().containsKey(word)) {
          value = word + ": " + kinds.get(blockKind).members().get(word);
        }
        if (!value.isEmpty()) {
          return titled(text, value, tokens.start(), tokens.end());
        }
      }
    }
    return JSON.nullNode();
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
    locations.sort(Comparator.comparing((JsonNode n) -> n.path("uri").asString(), ORDER)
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
      paths = files.filter(Files::isRegularFile).map(p -> site.relativize(p).toString().replace('\\', '/')).toList();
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
            String memberName = Language.spelling(parsed.source().text(), Language.all(member, "Name").getFirst());
            List<Ebnf.Symbol> strings = Language.all(member, "String");
            List<Ebnf.Symbol> words = Language.all(member, "Word");
            if ("ELEMENT".equals(kind.members().get(memberName)) && strings.size() + words.size() == 1) {
              if (strings.size() == 1) {
                String quoted = Language.spelling(parsed.source().text(), strings.getFirst());
                references.add(new Reference(JSON.readTree(quoted).asString(), strings.getFirst()));
              } else {
                references.add(new Reference(Language.spelling(parsed.source().text(), words.getFirst()), words.getFirst()));
              }
            }
          }
        }
        blocks.add(new Block(path, text, kindName, name, block, names.get(1), List.copyOf(references)));
      }
    }
    return List.copyOf(blocks);
  }

  /// Parses a fixture kind's member declarations once into its lookup table.
  private void register(String name, String component, String members) {
    var types = new TreeMap<String, String>(ORDER);
    for (String member : members.split(" ")) {
      String[] pair = member.split(":");
      if (pair.length == 2) {
        types.put(pair[0], pair[1].toUpperCase(Locale.ROOT));
      }
    }
    kinds.put(name, new Kind(component, Map.copyOf(types)));
  }

  /// Converts a grammar token or block to a document location.
  private JsonNode location(Block block, Ebnf.Symbol node) {
    var location = JSON.createObjectNode().put("uri", URI + block.path());
    location.set("range", span(block.text(), block.text().offsetByCodePoints(0, node.start()), block.text().offsetByCodePoints(0, node.end())));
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
    return JSON.createObjectNode().put("line", line).put("character", utf32 ? text.codePointCount(start, offset) : offset - start);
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
    return utf32 ? text.offsetByCodePoints(start, Math.min(count, text.codePointCount(start, end))) : Math.min(end, start + count);
  }
}
