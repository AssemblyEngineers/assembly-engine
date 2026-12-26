package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import tools.jackson.databind.JsonNode;

/// The site of the `solver-peers` cases: the files under its `site/`, with what a case changes of
/// them, the two fixture components and the stored snapshot and registry of the lowering cases.
///
/// A case changes the site with three members, each of which can be left out. `uses` lists the
/// components the site uses, `files` maps a path to the new text of the file or to null to delete
/// it, and `entry` names the class of `fixture.peers` that stands for another release of it. A path
/// under `library/<name>/` belongs to the locked library `fixture.<name>`.
final class PeerSite {
  static final Path CASES = Path.of(System.getProperty("assembly.fixtureRoot"), "solver-peers");
  private static final Path STORED =
      Path.of(System.getProperty("assembly.fixtureRoot"), "lowering/base/site/.ae");
  private static final String LIBRARY = "library/";
  private static final String USES = "uses = [\"fixture.peers\"]";

  private final Map<String, byte[]> files;
  private final String uses;
  private final String entry;

  private PeerSite(Map<String, byte[]> files, String uses, String entry) {
    this.files = files;
    this.uses = uses;
    this.entry = entry;
  }

  /// The site as the files under `site/` have it.
  static PeerSite base() throws IOException {
    Path root = CASES.resolve("site");
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    try (Stream<Path> walked = Files.walk(root)) {
      for (Path file : walked.filter(Files::isRegularFile).toList()) {
        files.put(root.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
      }
    }
    return new PeerSite(files, USES, "Entry");
  }

  /// This site with what a case changes of it.
  PeerSite changed(JsonNode change) {
    var changed = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    changed.putAll(files);
    for (var file : change.path("files").properties()) {
      if (file.getValue().isNull()) {
        Objects.requireNonNull(changed.remove(file.getKey()), file.getKey());
      } else {
        changed.put(file.getKey(), file.getValue().asString().getBytes(StandardCharsets.UTF_8));
      }
    }
    var listed = uses;
    if (change.has("uses")) {
      var ids = new ArrayList<String>();
      change.path("uses").forEach(id -> ids.add('"' + id.asString() + '"'));
      listed = "uses = [" + String.join(", ", ids) + "]";
    }
    var release = change.has("entry") ? change.path("entry").asString() : entry;
    return new PeerSite(changed, listed, release);
  }

  /// This site with an accepted solved file of an element of the site's own designs.
  PeerSite solved(String element, byte[] bytes) {
    var changed = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    changed.putAll(files);
    changed.put("data/solved/" + element + ".answer", bytes);
    return new PeerSite(changed, uses, entry);
  }

  /// Writes the site in place of whatever the directory holds.
  void lay(Path root) throws IOException {
    clear(root);
    var libraries = new TreeMap<String, Map<String, byte[]>>(CodePointOrder.INSTANCE);
    for (var file : files.entrySet()) {
      String path = file.getKey();
      if (path.startsWith(LIBRARY)) {
        int slash = path.indexOf('/', LIBRARY.length());
        libraries
            .computeIfAbsent(
                "fixture." + path.substring(LIBRARY.length(), slash),
                _ -> new TreeMap<>(CodePointOrder.INSTANCE))
            .put(path.substring(slash + 1), file.getValue());
        continue;
      }
      byte[] content = file.getValue();
      if (path.equals("site.ae")) {
        content =
            new String(content, StandardCharsets.UTF_8)
                .replace(USES, uses)
                .getBytes(StandardCharsets.UTF_8);
      }
      write(root.resolve(path), content);
    }
    store(root);
    var locked = new ArrayList<String>();
    for (var library : libraries.entrySet()) {
      locked.add(pair(library.getKey(), library(root, library.getValue())));
    }
    var components = new ArrayList<String>();
    components.add(pair("fixture.others", install(root, "fixture.others", "Entry")));
    components.add(pair("fixture.peers", install(root, "fixture.peers", entry)));
    var lock =
        "{\"components\":{%s},\"libraries\":{%s}}"
            .formatted(String.join(",", components), String.join(",", locked));
    write(root.resolve("ae.lock"), lock.getBytes(StandardCharsets.UTF_8));
  }

  /// The stored snapshot and registry that a compile selects.
  static EditorInputs inputs() throws IOException {
    return new EditorInputs(
        Optional.of(new DigestPrefix(stored("snapshots"))),
        Optional.of(new DigestPrefix(stored("registry"))));
  }

  /// The arguments of a command on the stored snapshot and registry.
  static List<String> command(String... command) throws IOException {
    var arguments = new ArrayList<>(List.of(command));
    arguments.addAll(List.of("--snapshot", stored("snapshots"), "--registry", stored("registry")));
    return arguments;
  }

  private static String stored(String directory) throws IOException {
    try (Stream<Path> files = Files.list(STORED.resolve(directory))) {
      String name = files.findFirst().orElseThrow().getFileName().toString();
      return name.substring(0, name.length() - ".json".length());
    }
  }

  private static String pair(String id, Fingerprint print) {
    return "\"" + id + "\":\"" + print.text() + "\"";
  }

  private static void clear(Path root) throws IOException {
    try (Stream<Path> walked = Files.walk(root)) {
      for (Path file : walked.sorted(Comparator.reverseOrder()).toList()) {
        if (!file.equals(root)) Files.delete(file);
      }
    }
  }

  private static void write(Path file, byte[] content) throws IOException {
    Files.createDirectories(Objects.requireNonNull(file.getParent()));
    Files.write(file, content);
  }

  private static void store(Path root) throws IOException {
    for (String directory : List.of("snapshots", "registry")) {
      String name = stored(directory) + ".json";
      write(
          root.resolve(".ae").resolve(directory).resolve(name),
          Files.readAllBytes(STORED.resolve(directory).resolve(name)));
    }
  }

  private static Fingerprint library(Path root, Map<String, byte[]> files) throws IOException {
    var pairs = new ArrayList<JsonValue>();
    files.forEach((path, bytes) ->
        pairs.add(
            new JsonArray(
                List.of(new JsonString(path), new JsonString(Fingerprint.of(bytes).text())))));
    Fingerprint print = Fingerprint.of(new JsonArray(pairs));
    Path directory = root.resolve(".ae/libraries").resolve(print.digits());
    for (var file : files.entrySet()) {
      write(directory.resolve(file.getKey()), file.getValue());
    }
    return print;
  }

  /// Packages a fixture component with its authoring part, under the entry class that names a
  /// release of it.
  private static Fingerprint install(Path root, String id, String entry) throws IOException {
    String package_ = id.replace('.', '/');
    var names =
        id.equals("fixture.peers")
            ? List.of("Entry", "Taller", "Steeper", "Fewer", "Kinds", "Kinds$Solved")
            : List.of("Entry");
    var classes = new ArrayList<FixtureZip.Entry>();
    for (String name : names) {
      classes.add(compiled(package_ + "/engine/" + name));
    }
    var authoring = FixtureZip.write(List.of(compiled(package_ + "/authoring/Entry")));
    classes.add(
        new FixtureZip.Entry("META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)));
    String descriptor =
        "{\"id\":\"%s\",\"api\":\"0.5.25\",\"requires\":[],\"exports\":[],\"entry\":\"%s.engine.%s\","
            .formatted(id, id, entry)
            .concat(
                "\"authoring\":{\"api\":\"0.2.9\",\"entry\":\"%s.authoring.Entry\",\"exports\":[]}}"
                    .formatted(id));
    classes.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(classes);
    Fingerprint print = Fingerprint.of(jar);
    write(root.resolve(".ae/components").resolve(print.digits() + ".jar"), jar);
    return print;
  }

  private static FixtureZip.Entry compiled(String name) throws IOException {
    String path = name + ".class";
    try (var input = Objects.requireNonNull(PeerSite.class.getResourceAsStream("/" + path), path)) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}
