package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Loads runtime case inputs without deriving expectations from the server.
final class LspRuntimeCases {
  private static final ObjectMapper JSON = new ObjectMapper();

  private LspRuntimeCases() {}

  /// A turn's literal client and expected server messages with its disk edits and barrier.
  record LegacyRetained(
      boolean bindingNumber, boolean authoringDeclarations, boolean inputsCaptured) {}

  record Turn(
      List<String> client,
      List<String> server,
      JsonNode disk,
      boolean compile,
      Optional<LegacyRetained> legacyRetained) {
    Turn {
      client = List.copyOf(client);
      server = List.copyOf(server);
    }
  }

  /// Enumerates case directories in stable order and refuses an empty corpus.
  static List<Path> enumerate(Path fixtures) throws IOException {
    try (Stream<Path> entries = Files.list(fixtures.resolve("lsp"))) {
      List<Path> cases =
          entries
              .sorted((left, right) ->
                  ReferenceJson.compareCodePoints(
                      left.getFileName().toString(), right.getFileName().toString()))
              .toList();
      if (cases.isEmpty() || cases.stream().anyMatch(path -> !Files.isDirectory(path))) {
        throw new IOException("the runtime fixture corpus must contain case directories");
      }
      return cases;
    }
  }

  /// Copies stored bases and case files in their specified order to a new site.
  static JsonNode materialize(Path fixtures, Path fixture, Path site) throws IOException {
    JsonNode scenario = JSON.readTree(Files.readAllBytes(fixture.resolve("scenario.json")));
    Files.createDirectory(site);
    for (JsonNode base : scenario.path("base")) {
      Path source = inside(fixtures, base.asString());
      copy(source, site, CopyMode.STORES);
    }
    copy(fixture.resolve("site"), site, CopyMode.ALL);
    return scenario;
  }

  /// Applies the literal disk edits belonging to a single turn.
  static void applyDisk(Path site, JsonNode disk) throws IOException {
    var fields = disk.properties().iterator();
    while (fields.hasNext()) {
      var field = fields.next();
      Path target = inside(site, field.getKey());
      if (field.getValue().isNull()) {
        Files.deleteIfExists(target);
      } else {
        Files.createDirectories(target.getParent());
        Files.write(target, HexFormat.of().parseHex(field.getValue().asString()));
      }
    }
  }

  /// Which stored files the scenario's command line passes: both unless `inputs` says otherwise.
  static LspRuntimeInitialSnapshot.Selected selected(JsonNode scenario) {
    JsonNode inputs = scenario.path("inputs");
    return new LspRuntimeInitialSnapshot.Selected(
        inputs.path("snapshot").asBoolean(true), inputs.path("registry").asBoolean(true));
  }

  /// Resolves the sole stored selector without relying on directory iteration order.
  static String selector(Path directory) throws IOException {
    try (Stream<Path> files = Files.list(directory)) {
      List<Path> candidates =
          files
              .filter(Files::isRegularFile)
              .filter(path -> path.getFileName().toString().endsWith(".json"))
              .toList();
      if (candidates.size() != 1) {
        throw new IOException("expected one stored selector in " + directory);
      }
      String name = candidates.getFirst().getFileName().toString();
      return name.substring(0, name.length() - ".json".length());
    }
  }

  /// Captures every site entry so a server write cannot be hidden by a later disk edit.
  static Map<String, String> contents(Path site) throws IOException {
    Map<String, String> entries = new TreeMap<>(ReferenceJson::compareCodePoints);
    try (Stream<Path> paths = Files.walk(site)) {
      for (Path path : paths.toList()) {
        String relative = site.relativize(path).toString().replace('\\', '/');
        String value;
        if (Files.isSymbolicLink(path)) {
          value = "link:" + Files.readSymbolicLink(path);
        } else if (Files.isDirectory(path)) {
          value = "directory";
        } else if (Files.isRegularFile(path)) {
          value = ReferenceJson.fingerprint(Files.readAllBytes(path));
        } else {
          throw new IOException("unsupported site entry: " + path);
        }
        entries.put(relative, value);
      }
    }
    return entries;
  }

  /// Substitutes the temporary URI while preserving every other client byte.
  static List<String> lines(Path transcript, Path site) throws IOException {
    String uri = site.toUri().toASCIIString();
    String root = uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
    return Files.readAllLines(transcript, StandardCharsets.UTF_8).stream()
        .map(line -> line.replace("file:///site", root))
        .toList();
  }

  /// Partitions both complete transcripts according to the declared turn boundaries.
  static List<Turn> turns(Path fixture, Path site, JsonNode scenario) throws IOException {
    List<String> client = lines(fixture.resolve("client.jsonl"), site);
    List<String> server = lines(fixture.resolve("server.jsonl"), site);
    var result = new ArrayList<Turn>();
    int clientOffset = 0;
    int serverOffset = 0;

    for (JsonNode turn : scenario.path("turns")) {
      int clients = count(turn, "client");
      int servers = count(turn, "server");
      if (clients > client.size() - clientOffset || servers > server.size() - serverOffset) {
        throw new IOException("turn consumes beyond its transcript: " + fixture);
      }
      result.add(
          new Turn(
              client.subList(clientOffset, clientOffset + clients),
              server.subList(serverOffset, serverOffset + servers),
              turn.path("disk"),
              turn.path("compile").asBoolean(),
              legacyRetained(turn)));
      clientOffset += clients;
      serverOffset += servers;
    }
    if (result.isEmpty() || clientOffset != client.size() || serverOffset != server.size()) {
      throw new IOException("turns do not consume both transcripts: " + fixture);
    }
    return List.copyOf(result);
  }

  private static Optional<LegacyRetained> legacyRetained(JsonNode turn) throws IOException {
    if (!turn.has("legacyRetained")) {
      return Optional.empty();
    }
    JsonNode legacy = turn.path("legacyRetained");
    if (!legacy.isObject()
        || !legacy.path("bindingNumber").isBoolean()
        || !legacy.path("authoringDeclarations").isBoolean()
        || legacy.has("inputsCaptured") && !legacy.path("inputsCaptured").isBoolean()
        || legacy.size() != (legacy.has("inputsCaptured") ? 3 : 2)) {
      throw new IOException("invalid legacyRetained control");
    }
    var result =
        new LegacyRetained(
            legacy.path("bindingNumber").asBoolean(),
            legacy.path("authoringDeclarations").asBoolean(),
            legacy.path("inputsCaptured").asBoolean(true));
    if (result.bindingNumber() && result.authoringDeclarations() && result.inputsCaptured()) {
      throw new IOException("legacyRetained must omit a retained field");
    }
    return Optional.of(result);
  }

  private static int count(JsonNode turn, String member) throws IOException {
    JsonNode value = turn.path(member);
    if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 0) {
      throw new IOException("turn has invalid " + member + " count");
    }
    return value.asInt();
  }

  /// Copies only stored base inputs, or all case inputs, including raw-byte fixtures.
  private static void copy(Path source, Path site, CopyMode mode) throws IOException {
    try (Stream<Path> files = Files.walk(source)) {
      for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
        String relative = source.relativize(file).toString().replace('\\', '/');
        if (mode == CopyMode.STORES && !stored(relative)) {
          continue;
        }
        boolean hex = relative.endsWith(".hex");
        Path target = inside(site, hex ? relative.substring(0, relative.length() - 4) : relative);
        Files.createDirectories(target.getParent());
        if (hex) {
          Files.write(
              target, HexFormat.of().parseHex(Files.readString(file).replaceAll("\\s", "")));
        } else {
          Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  private static boolean stored(String path) {
    return path.equals("ae.lock")
        || path.startsWith(".ae/components/")
        || path.startsWith(".ae/snapshots/")
        || path.startsWith(".ae/registry/");
  }

  /// Distinguishes stored base inputs from a case's complete site.
  private enum CopyMode {
    STORES,
    ALL
  }

  /// Refuses absolute paths and traversal outside the owned fixture tree.
  private static Path inside(Path root, String relative) throws IOException {
    Path target = root.resolve(relative).normalize();
    if (Path.of(relative).isAbsolute() || !target.startsWith(root.normalize())) {
      throw new IOException("fixture path escapes its root: " + relative);
    }
    return target;
  }
}
