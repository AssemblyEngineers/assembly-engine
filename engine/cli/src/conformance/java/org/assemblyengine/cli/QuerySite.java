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

/// The site of the cases of a query that a solver asks about the design: the files under the cases'
/// `site/`, with what a case changes of them, the fixture components and the stored snapshot and
/// registry of the lowering cases.
///
/// A case changes the site with three members, each of which can be left out. `uses` lists the
/// components the site uses, `files` maps a path to the new text of the file or to null to delete
/// it, and `entry` names the class of the subject's component that stands for another release of
/// it. A path under `library/<name>/` belongs to the locked library `fixture.<name>`.
final class QuerySite {
  /// What a set of cases is about.
  ///
  /// @param cases the directory of the cases
  /// @param component the component that the site uses
  /// @param authoring the authoring API level the component declares
  /// @param classes the classes of the component's engine part
  record Subject(Path cases, String component, String authoring, List<String> classes) {}

  static final Subject PEERS =
      new Subject(
          cases("solver-peers"),
          "fixture.peers",
          "0.2.9",
          List.of("Entry", "Taller", "Steeper", "Fewer", "Kinds", "Kinds$Solved", "Located"));
  static final Subject NEAR =
      new Subject(cases("solver-peers-near"), "fixture.near", "0.2.12", List.of("Entry"));
  static final Subject NAMED =
      new Subject(
          cases("solver-named-by"),
          "fixture.named",
          "0.2.16",
          List.of("Entry", "Entry$Stone", "Entry$Solved"));
  private static final String OTHERS = "fixture.others";
  private static final Path STORED =
      Path.of(System.getProperty("assembly.fixtureRoot"), "lowering/base/site/.ae");
  private static final String LIBRARY = "library/";

  private final Subject subject;
  private final Map<String, byte[]> files;
  private final String uses;
  private final String entry;

  private QuerySite(Subject subject, Map<String, byte[]> files, String uses, String entry) {
    this.subject = subject;
    this.files = files;
    this.uses = uses;
    this.entry = entry;
  }

  private static Path cases(String directory) {
    return Path.of(System.getProperty("assembly.fixtureRoot"), directory);
  }

  /// The site as the files under `site/` have it.
  static QuerySite base(Subject subject) throws IOException {
    Path root = subject.cases().resolve("site");
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    try (Stream<Path> walked = Files.walk(root)) {
      for (Path file : walked.filter(Files::isRegularFile).toList()) {
        files.put(root.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
      }
    }
    return new QuerySite(subject, files, listed(subject), "Entry");
  }

  /// The member of `site.ae` that lists the subject's component alone, which the file has.
  private static String listed(Subject subject) {
    return "uses = [\"" + subject.component() + "\"]";
  }

  /// This site with what a case changes of it.
  QuerySite changed(JsonNode change) {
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
    return new QuerySite(subject, changed, listed, release);
  }

  /// This site with an accepted solved file of an element of the site's own designs.
  QuerySite solved(String element, byte[] bytes) {
    var changed = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    changed.putAll(files);
    changed.put("data/solved/" + element + ".answer", bytes);
    return new QuerySite(subject, changed, uses, entry);
  }

  /// Writes the site in place of whatever the directory holds.
  void lay(Path root) throws IOException {
    lay(root, false);
  }

  /// Keep the case's bounds and selected inputs while separating the world and assembly headers.
  void layWorld(Path root) throws IOException {
    lay(root, true);
  }

  private void lay(Path root, boolean world) throws IOException {
    clear(root);
    Path store = root.resolve(world ? ".ae-world" : ".ae");
    Path designs = world ? root.resolve("bay") : root;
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
        if (world) {
          String header = new String(content, StandardCharsets.UTF_8);
          write(
              root.resolve("world.ae"),
              ("world yard { language = 1 format = 2 " + uses + " }")
                  .getBytes(StandardCharsets.UTF_8));
          write(
              store.resolve("format.json"),
              "{\"features\":[],\"format\":2,\"world\":\"yard\"}".getBytes(StandardCharsets.UTF_8));
          write(
              designs.resolve("assembly.ae"),
              ("assembly bay {\n"
                      + header.substring(header.indexOf("  dimension"), header.indexOf("  uses"))
                      + "}\n")
                  .getBytes(StandardCharsets.UTF_8));
          continue;
        }
        content =
            new String(content, StandardCharsets.UTF_8)
                .replace(listed(subject), uses)
                .getBytes(StandardCharsets.UTF_8);
      }
      write(designs.resolve(path), content);
    }
    store(store);
    var locked = new ArrayList<String>();
    for (var library : libraries.entrySet()) {
      locked.add(pair(library.getKey(), libraryIn(store, library.getValue())));
    }
    var installed = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    installed.put(OTHERS, install(store, OTHERS, "0.2.9", List.of("Entry"), "Entry"));
    installed.put(
        subject.component(),
        install(store, subject.component(), subject.authoring(), subject.classes(), entry));
    var components = new ArrayList<String>();
    installed.forEach((id, print) -> components.add(pair(id, print)));
    var lock =
        "{\"components\":{%s},\"libraries\":{%s}}"
            .formatted(String.join(",", components), String.join(",", locked));
    write(root.resolve(world ? "world.lock" : "ae.lock"), lock.getBytes(StandardCharsets.UTF_8));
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

  static List<String> worldCommand(String... command) throws IOException {
    var arguments = command(command);
    arguments.addAll(List.of("--assembly", "bay"));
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

  private static void store(Path store) throws IOException {
    for (String directory : List.of("snapshots", "registry")) {
      String name = stored(directory) + ".json";
      write(
          store.resolve(directory).resolve(name),
          Files.readAllBytes(STORED.resolve(directory).resolve(name)));
    }
  }

  static Fingerprint library(Path root, Map<String, byte[]> files) throws IOException {
    return libraryIn(root.resolve(".ae"), files);
  }

  static Fingerprint libraryIn(Path store, Map<String, byte[]> files) throws IOException {
    var pairs = new ArrayList<JsonValue>();
    files.forEach((path, bytes) ->
        pairs.add(
            new JsonArray(
                List.of(new JsonString(path), new JsonString(Fingerprint.of(bytes).text())))));
    Fingerprint print = Fingerprint.of(new JsonArray(pairs));
    Path directory = store.resolve("libraries").resolve(print.digits());
    for (var file : files.entrySet()) {
      write(directory.resolve(file.getKey()), file.getValue());
    }
    return print;
  }

  /// Packages a fixture component with its authoring part, under the entry class that names a
  /// release of it.
  private static Fingerprint install(
      Path store, String id, String authoringLevel, List<String> names, String entry)
      throws IOException {
    String package_ = id.replace('.', '/');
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
                "\"authoring\":{\"api\":\"%s\",\"entry\":\"%s.authoring.Entry\",\"exports\":[]}}"
                    .formatted(authoringLevel, id));
    classes.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(classes);
    Fingerprint print = Fingerprint.of(jar);
    write(store.resolve("components").resolve(print.digits() + ".jar"), jar);
    return print;
  }

  private static FixtureZip.Entry compiled(String name) throws IOException {
    String path = name + ".class";
    try (var input =
        Objects.requireNonNull(QuerySite.class.getResourceAsStream("/" + path), path)) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}
