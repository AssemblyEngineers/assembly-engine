package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.build.reference.Language;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Derives a bound identity from fixture inputs without contacting the server.
final class LspRuntimeInitialSnapshot {
  private static final ObjectMapper JSON = new ObjectMapper();

  private LspRuntimeInitialSnapshot() {}

  /// Effective text and the accepted client version of an open design.
  record Buffer(String text, int version) {}

  /// Which stored files the session's command line selects.
  record Selected(boolean snapshot, boolean registry) {
    static final Selected BOTH = new Selected(true, true);
  }

  /// Computes the identity before any document overlay has been opened.
  static String of(Path repository, Path site) throws IOException {
    return of(repository, site, Map.of(), Selected.BOTH);
  }

  /// Computes the identity before any overlay, with only the selected stored files as inputs.
  static String of(Path repository, Path site, Selected selected) throws IOException {
    return of(repository, site, Map.of(), selected);
  }

  /// Computes an identity for effective source bytes and their open document versions.
  static String of(Path repository, Path site, Map<String, Buffer> buffers) throws IOException {
    return of(repository, site, buffers, Selected.BOTH);
  }

  /// Computes an identity for effective source bytes, open document versions and the stored files
  /// the session selects; an unselected stored file is no input of the compile.
  static String of(Path repository, Path site, Map<String, Buffer> buffers, Selected selected)
      throws IOException {
    List<String> files;
    try (Stream<Path> paths = Files.walk(site)) {
      files =
          paths
              .filter(Files::isRegularFile)
              .map(path -> site.relativize(path).toString().replace('\\', '/'))
              .toList();
    }
    Map<String, JsonNode> records = new TreeMap<>(ReferenceJson::compareCodePoints);
    var libraries = new ArrayList<String>();
    boolean world = Files.exists(site.resolve("world.ae"));
    String store = world ? ".ae-world/" : ".ae/";
    String lockName = world ? "world.lock" : "ae.lock";
    Path lock = site.resolve(lockName);
    if (Files.isRegularFile(lock)) {
      JsonNode contents = JSON.readTree(Files.readAllBytes(lock));
      for (var item : contents.path("libraries").properties()) {
        libraries.add(
            store + "libraries/" + item.getValue().asString().substring("sha256:".length()));
      }
      for (var item : contents.path("components").properties()) {
        String path =
            store
                + "components/"
                + item.getValue().asString().substring("sha256:".length())
                + ".jar";
        add(records, site, "jar", path);
      }
    }

    var designs = world ? worldDesigns(files, libraries) : Language.files(files, libraries);
    for (String path : designs) {
      add(records, site, "design", path);
    }

    var versions = new TreeMap<String, Integer>(ReferenceJson::compareCodePoints);
    for (var entry : buffers.entrySet()) {
      String path = entry.getKey();
      add(records, site, "disk", path);
      byte[] source = entry.getValue().text().getBytes(StandardCharsets.UTF_8);
      ObjectNode effective =
          JSON.createObjectNode()
              .put("kind", "design")
              .put("path", path)
              .put("digest", ReferenceJson.fingerprint(source).substring("sha256:".length()));
      records.put("design:" + path, effective);
      versions.put(path, entry.getValue().version());
    }

    if (!world && !records.containsKey("design:site.ae")) {
      add(records, site, "design", "site.ae");
    }
    add(records, site, "lock", lockName);
    addStoredInputs(records, site, files, libraries, selected, store);

    if (!world) {
      var language = LspFixtures.language(repository);
      var editor =
          new LspEditorFixtures(new LspEditorFixtures.Inputs(repository, site, language, false));
      for (String path : editor.dataFiles()) {
        add(records, site, "data", path);
      }
    }
    ObjectNode identity = JSON.createObjectNode();
    identity.set("inputs", JSON.valueToTree(records.values()));
    identity.set("versions", JSON.valueToTree(versions));
    try {
      byte[] canonical = ReferenceJson.write(ReferenceJson.parse(JSON.writeValueAsBytes(identity)));
      return ReferenceJson.fingerprint(canonical).substring("sha256:".length());
    } catch (ReferenceJson.Refused failure) {
      throw new IOException("initial input identity is invalid JSON", failure);
    }
  }

  private static List<String> worldDesigns(List<String> files, List<String> libraries) {
    return files.stream()
        .filter(path ->
            path.equals("world.ae")
                || path.startsWith("bay/") && path.endsWith(".ae") && !path.startsWith("bay/data/")
                || path.endsWith(".ae") && libraries.stream().anyMatch(path::startsWith))
        .toList();
  }

  /// Data stays under its assembly or locked library. Stored selections remain world-wide.
  private static void addStoredInputs(
      Map<String, JsonNode> records,
      Path site,
      List<String> files,
      List<String> libraries,
      Selected selected,
      String store)
      throws IOException {
    boolean world = store.equals(".ae-world/");
    for (String path : files) {
      String local = world ? FixtureWorld.original(path) : path;
      if (!LspEditorFixtures.excludedInput(local)
          && (local.startsWith("data/")
              || libraries.stream().anyMatch(library -> path.startsWith(library + "/data/")))) {
        add(records, site, "data", path);
      } else if (path.startsWith(store + "snapshots/") && selected.snapshot()) {
        add(records, site, "snapshot", path);
      } else if (path.startsWith(store + "registry/") && selected.registry()) {
        add(records, site, "registry", path);
      }
    }
  }

  /// Records a digest or an explicit absence for one site-relative input.
  private static void add(Map<String, JsonNode> records, Path site, String kind, String path)
      throws IOException {
    Path file = site.resolve(path).normalize();
    if (!file.startsWith(site.normalize())) {
      throw new IOException("input escapes the site: " + path);
    }
    ObjectNode input = JSON.createObjectNode().put("kind", kind).put("path", path);
    if (Files.isRegularFile(file)) {
      input.put(
          "digest",
          ReferenceJson.fingerprint(Files.readAllBytes(file)).substring("sha256:".length()));
    } else {
      input.putNull("digest");
    }
    records.put(kind + ":" + path, input);
  }
}
