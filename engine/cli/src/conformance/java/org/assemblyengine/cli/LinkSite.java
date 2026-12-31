package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.editor.EditorInputs;

/// A locked pair of components for incoming design queries. Keep the hand-written cover in a
/// different file from both the asking line and the new sleeve the solver proposes.
final class LinkSite {
  static final String OAK = "cap oak { on = main from = 2 to = 4 width = 9 }\n";

  private LinkSite() {}

  static void lay(Path site) throws IOException {
    lay(site, "line main {}\n", OAK);
  }

  /// Install the components and the same small snapshot for both standalone and batch solves.
  static void lay(Path site, String lines, String covers) throws IOException {
    Files.createDirectories(site);
    PendingSolveSite.installStored(site);
    installComponents(site.resolve(".ae"), site.resolve("ae.lock"));
    Files.writeString(
        site.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 64, 0] max = [15, 79, 15] }
          uses = ["test.line", "test.cover"]
        }
        """);
    Files.writeString(site.resolve("lines.ae"), lines);
    if (!covers.isEmpty()) Files.writeString(site.resolve("other.ae"), covers);
  }

  /// Install the same components with the two public world headers and assembly-local designs.
  static void layWorld(Path root, String lines, String covers) throws IOException {
    var store = PendingSolveSite.installWorld(root, "\"test.line\", \"test.cover\"");
    var assembly = root.resolve("bay");
    installComponents(store, root.resolve("world.lock"));
    Files.writeString(assembly.resolve("lines.ae"), lines);
    if (!covers.isEmpty()) Files.writeString(assembly.resolve("other.ae"), covers);
  }

  static void layWorld(Path root) throws IOException {
    layWorld(root, "line main {}\n", OAK);
  }

  private static void installComponents(Path store, Path lock) throws IOException {
    var cover = installIn(store, "test.cover", "", "Entry", List.of("Entry"));
    var line = installIn(store, "test.line", "\"test.cover\"", "Entry", List.of("Entry"));
    Files.writeString(
        lock,
        "{\"components\":{\"test.cover\":\""
            + cover.text()
            + "\",\"test.line\":\""
            + line.text()
            + "\"},\"libraries\":{}}");
  }

  static EditorInputs inputs(Path site) throws IOException {
    return StaleRun.inputs(site);
  }

  static void useCover(Path site, boolean listed) throws IOException {
    var file = site.resolve(Files.exists(site.resolve("world.ae")) ? "world.ae" : "site.ae");
    var line = "\"test.line\"";
    var both = line + ", \"test.cover\"";
    Files.writeString(
        file, Files.readString(file).replace(listed ? line : both, listed ? both : line));
  }

  static String coverLibrary(Path site, String design) throws IOException {
    var files = new TreeMap<String, byte[]>();
    files.put("library.json", "{\"uses\":[\"test.cover\"]}".getBytes(StandardCharsets.UTF_8));
    files.put("lib.ae", design.getBytes(StandardCharsets.UTF_8));
    boolean world = Files.exists(site.resolve("world.ae"));
    var library = QuerySite.libraryIn(site.resolve(world ? ".ae-world" : ".ae"), files);
    var lock = site.resolve(world ? "world.lock" : "ae.lock");
    return Files.readString(lock)
        .replace("\"libraries\":{}", "\"libraries\":{\"test.library\":\"" + library.text() + "\"}");
  }

  /// Select the stored world without depending on any live site or registry.
  static List<String> command(Path site, String... arguments) throws IOException {
    var selected = inputs(site);
    var command = new ArrayList<>(List.of(arguments));
    command.addAll(
        List.of(
            "--snapshot",
            selected.snapshot().orElseThrow().digits(),
            "--registry",
            selected.registry().orElseThrow().digits()));
    return command;
  }

  /// Give each component its own authoring part and the exact dependency the solver can use.
  static Fingerprint install(Path site, String id, String requires) throws IOException {
    return install(site, id, requires, "Entry", List.of("Entry"));
  }

  /// A second release can supply a different entry over the same checked classes.
  static Fingerprint install(
      Path site, String id, String requires, String entry, List<String> classes)
      throws IOException {
    var store = site.resolve(Files.exists(site.resolve("world.ae")) ? ".ae-world" : ".ae");
    return installIn(store, id, requires, entry, classes);
  }

  private static Fingerprint installIn(
      Path store, String id, String requires, String entry, List<String> classes)
      throws IOException {
    String root = id.replace('.', '/');
    var authoring = FixtureZip.write(List.of(compiled(root + "/authoring/Entry.class")));
    String descriptor =
        ("{\"id\":\"%s\",\"api\":\"0.5.25\",\"requires\":[%s],\"exports\":[],"
                + "\"entry\":\"%s.engine.%s\",\"authoring\":{\"api\":\"0.2.13\","
                + "\"entry\":\"%s.authoring.Entry\",\"exports\":[]}}")
            .formatted(id, requires, id, entry, id);
    var files = new ArrayList<FixtureZip.Entry>();
    for (var name : classes) files.add(compiled(root + "/engine/" + name + ".class"));
    files.add(
        new FixtureZip.Entry("META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)));
    files.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(files);
    var fingerprint = Fingerprint.of(jar);
    Path components = Files.createDirectories(store.resolve("components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    return fingerprint;
  }

  private static FixtureZip.Entry compiled(String path) throws IOException {
    try (var input = Objects.requireNonNull(LinkSite.class.getResourceAsStream("/" + path), path)) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}
