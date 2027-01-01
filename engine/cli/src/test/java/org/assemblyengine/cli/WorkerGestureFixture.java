package org.assemblyengine.cli;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.assemblyengine.serve.ToolFrontFixture;

/// Opens the real worker against a compile-produced binding and an isolated authoring jar.
final class WorkerGestureFixture implements AutoCloseable {
  static final Extension PLACEMENT =
      new Extension(
          "fixture.placement",
          "0.2.0",
          fixture.placement.engine.Entry.class,
          fixture.placement.Tools.class,
          "route item {}\n");
  static final Extension GESTURES =
      new Extension(
          "fixture.gestures",
          "0.2.0",
          fixture.gestures.engine.Entry.class,
          fixture.gestures.Tools.class,
          "route a { height = 7 }\nroute b { height = 8 }\nother c {}\n");
  static final Extension LINES =
      new Extension(
          "fixture.lines",
          "0.2.5",
          fixture.lines.engine.Entry.class,
          fixture.lines.Tools.class,
          "route a { height = 7 }\nroute b { height = 8 }\nroute c { height = 9 }\n");

  // Roads that leave out and write every member, a sign of the second component and a cells
  // element, with the data files they name.
  static final Extension PICKED =
      new Extension(
          "fixture.picked",
          "0.2.7",
          fixture.picked.engine.Entry.class,
          fixture.picked.Tools.class,
          "road drawn { path = [[0, 1, 0], [2, 1, 0]] width = 3 surface = \"gravel.txt\" next = b }\n",
          "0.5.25",
          Map.of(
              "roads.ae",
              """
              road a { path = [[0, 1, 2], [3, 1, 2], [3, 1, 4]] width = 5 lanes = 4 surface = "gravel.txt" next = b }
              road b { path = [[0, 1, 6], [2, 1, 6]] }
              road own { path = [[0, 1, 8], [1, 1, 8]] }
              road closed { path = [[0, 1, 9], [1, 1, 9]] width = 999 }
              sign post {}
              cells paving { box = { min = [0, 0, 12] max = [2, 0, 12] } block = "minecraft:stone" }
              settings picked_settings { lanes = 3 }
              settings sign_settings { scale = 6 }
              """,
              "data/gravel.txt",
              "loose gravel"),
          Optional.of(new Neighbor("fixture.signs", fixture.picked.signs.Entry.class)));
  // The library that the road's default data file is in.
  static final Map<String, String> PICKED_LIBRARY = Map.of("data/edge.txt", "plain kerb");

  /// The two module entry trees and the design exercised by a fixture component, the extension API
  /// level it declares, the files its site has besides `route.ae`, and a second component of the
  /// site that has no authoring part.
  record Extension(
      String component,
      String api,
      Class<?> engine,
      Class<?> authoring,
      String route,
      String level,
      Map<String, String> files,
      Optional<Neighbor> neighbor) {
    Extension(String component, String api, Class<?> engine, Class<?> authoring, String route) {
      this(component, api, engine, authoring, route, "0.5.0", Map.of(), Optional.empty());
    }

    /// The ids of the components the site uses, in code point order.
    List<String> uses() {
      return neighbor
          .map(other -> List.of(component, other.component()))
          .orElseGet(() -> List.of(component));
    }
  }

  /// A component that only registers kinds. Its id follows the fixture component's.
  record Neighbor(String component, Class<?> engine, boolean requiresTool) {
    Neighbor(String component, Class<?> engine) {
      this(component, engine, false);
    }
  }

  private final Extension extension;
  private final Path site;
  private final WorkerLists lists;
  private final WorkerTools tools;
  private Delivery.Retained retained;
  private int requestId;
  private boolean failed;

  WorkerGestureFixture(Path site) throws Exception {
    this(site, GESTURES);
  }

  /// Opens a worker against the selected isolated fixture component.
  WorkerGestureFixture(Path site, Extension extension) throws Exception {
    this(site, extension, Map.of());
  }

  /// Opens a worker on a site that also locks `fixture.halls`, a library with no design file that
  /// ships `halls`, by path. An empty map locks no library.
  WorkerGestureFixture(Path site, Extension extension, Map<String, String> halls) throws Exception {
    this(site, extension, halls, "[15, 15, 15]");
  }

  /// A site with a custom upper corner for tools that draw across several files.
  WorkerGestureFixture(Path site, Extension extension, Map<String, String> halls, String max)
      throws Exception {
    this(site, extension, halls, max, ignored -> {});
  }

  WorkerGestureFixture(
      Path site,
      Extension extension,
      Map<String, String> halls,
      String max,
      Consumer<WorkerTools.Access> access)
      throws Exception {
    this.site = site;
    this.extension = extension;
    Map<String, String> mapping = install(site, extension, max);
    if (!halls.isEmpty()) lockHalls(site, halls);
    retained = compiled("snapshot", mapping);
    lists = new WorkerLists(site);
    tools = new WorkerTools(site, lists, access);
  }

  /// Uses a site with more than two installed components and a separate choice of uses.
  WorkerGestureFixture(Path site, Map<String, String> mapping, Extension extension)
      throws Exception {
    this.site = site;
    this.extension = extension;
    retained = compiled("snapshot", mapping);
    lists = new WorkerLists(site);
    tools = new WorkerTools(site, lists);
  }

  /// Compiles the site as it is now and keeps that compile for later requests, as a server does
  /// after a change.
  void compile() throws Exception {
    retained = compiled("recompiled", retained.load().orElseThrow().fingerprints());
  }

  /// Replay the historical authoring capture that retained members and files but no constraints.
  void withoutConstraints() {
    var load = retained.load().orElseThrow();
    var checkpoint = new LinkedHashMap<>(load.checkpoint().orElseThrow().members());
    var authoring = new LinkedHashMap<>(((JsonObject) checkpoint.get("authoring")).members());
    authoring.remove("constraints");
    checkpoint.put("authoring", new JsonObject(authoring));
    var previous =
        new Delivery.Load(
            load.fingerprints(),
            load.uses(),
            load.kinds(),
            Optional.of(new JsonObject(checkpoint)),
            0,
            load.current());
    retained = new Delivery.Retained(retained.snapshot(), false, Optional.of(previous));
  }

  /// Supplies the session count the server would send with the next request after a successful
  /// opening. The direct worker fixture normally replays the same retained delivery.
  void recordOpening() {
    var load = retained.load().orElseThrow();
    var next =
        new Delivery.Load(
            load.fingerprints(),
            load.uses(),
            load.kinds(),
            load.checkpoint(),
            load.sessions() + 1,
            load.current(),
            load.serve());
    retained = new Delivery.Retained(retained.snapshot(), retained.blocked(), Optional.of(next));
  }

  /// A missing checkpoint refuses an opening request before the callback.
  void loseCheckpoint() {
    retained = new Delivery.Retained(Optional.empty(), false, Optional.empty());
  }

  /// The delivery of one compile of the site, under the given snapshot identity.
  private Delivery.Retained compiled(String snapshot, Map<String, String> mapping)
      throws Exception {
    var checkpoint = WorkerListFixtures.checkpoint(site);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var binding = ToolBinding.read(checkpoint);
    var kinds = binding.metadata().orElseThrow().kinds().stream().map(Delivery.Kind::of).toList();
    var load =
        new Delivery.Load(
            mapping,
            binding.facts().load().orElseThrow().uses(),
            kinds,
            Optional.of(checkpoint),
            0,
            current);
    return new Delivery.Retained(Optional.of(snapshot), false, Optional.of(load));
  }

  List<Delivery.Kind> kinds() {
    return retained.load().orElseThrow().kinds();
  }

  ToolBinding binding() {
    return ToolBinding.read(retained.load().orElseThrow().checkpoint().orElseThrow());
  }

  JsonArray listed(List<Delivery.Kind> kinds) throws IOException {
    var load = retained.load().orElseThrow();
    return lists.entries(new Delivery.Load(load.fingerprints(), load.uses(), kinds), "tools");
  }

  JsonArray listed() throws IOException {
    return lists.entries(load(), "tools");
  }

  Delivery.Load load() {
    return retained.load().orElseThrow();
  }

  JsonObject begin(String tool) throws IOException {
    return request(
        "begin",
        "{\"component\":\""
            + extension.component()
            + "\",\"tool\":\""
            + tool
            + "\",\"target\":{\"path\":\"route.ae\",\"start\":{\"line\":0,\"character\":0}}}");
  }

  JsonObject request(String operation, String params) throws IOException {
    return exchange(operation, params).getLast();
  }

  /// Returns every client message emitted by one worker request.
  List<JsonObject> exchange(String operation, String params) throws IOException {
    var output = new ByteArrayOutputStream();
    send(operation, params, output);
    return ToolFrontFixture.messages(output.toByteArray());
  }

  /// Returns what one request that fails the worker had written for the client.
  List<JsonObject> failing(String operation, String params) throws IOException {
    var output = new ByteArrayOutputStream();
    try {
      send(operation, params, output);
    } catch (IOException failure) {
      return ToolFrontFixture.messages(output.toByteArray());
    }
    throw new AssertionError("the worker took " + operation + " " + params);
  }

  private void send(String operation, String params, ByteArrayOutputStream output)
      throws IOException {
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    try {
      tools.handle(
          channel,
          json(
              "{\"id\":"
                  + ++requestId
                  + ",\"method\":\"ae/tool/"
                  + operation
                  + "\",\"params\":"
                  + params
                  + "}"),
          retained);
    } catch (IOException failure) {
      failed = true;
      throw failure;
    }
  }

  void changeText() throws IOException {
    Files.writeString(site.resolve("route.ae"), "route a { height = 9 }\n");
  }

  /// Restores the text captured at session opening.
  void restoreText() throws IOException {
    Files.writeString(site.resolve("route.ae"), extension.route());
  }

  @Override
  public void close() throws IOException {
    if (!failed) request("cancel", "{\"session\":\"1\"}");
  }

  /// Replaces or adds a file of the site.
  void write(String path, String text) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  /// Installs isolated test classes and the matching design in a temporary site.
  static Map<String, String> install(Path site, Extension extension) throws IOException {
    return install(site, extension, "[15, 15, 15]");
  }

  private static Map<String, String> install(Path site, Extension extension, String max)
      throws IOException {
    String uses = uses(extension);
    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 uses = [\""
            + uses
            + "\"] dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = "
            + max
            + " } }\n");
    return install(site, site.resolve(".ae"), site.resolve("ae.lock"), extension);
  }

  static void installWorld(Path root, Extension extension) throws IOException {
    WorkerListFixtures.world(root, "min = [0,0,0] max = [15,15,15]", "\"" + uses(extension) + "\"");
    install(root.resolve("bay"), root.resolve(".ae-world"), root.resolve("world.lock"), extension);
  }

  private static String uses(Extension extension) {
    return String.join(
        "\", \"",
        extension
            .neighbor()
            .filter(Neighbor::requiresTool)
            .map(other -> List.of(other.component()))
            .orElseGet(extension::uses));
  }

  private static Map<String, String> install(Path site, Path store, Path lock, Extension extension)
      throws IOException {
    Files.writeString(site.resolve("route.ae"), extension.route());
    for (var file : extension.files().entrySet()) {
      Path target = site.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.writeString(target, file.getValue());
    }

    var part = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(part)) {
      addClasses(zip, extension.authoring());
    }
    var installed = new TreeMap<String, String>();
    installed.put(
        extension.component(),
        lay(
            store,
            extension.engine(),
            """
            {"id":"%s","api":"%s","requires":[],"exports":[],"entry":"%s","authoring":{"api":"%s","entry":"%s","exports":[]}}
            """
                .formatted(
                    extension.component(),
                    extension.level(),
                    extension.engine().getName(),
                    extension.api(),
                    extension.authoring().getName()),
            Map.of("META-INF/assembly/authoring.jar", part.toByteArray())));
    if (extension.neighbor().isPresent()) {
      Neighbor other = extension.neighbor().orElseThrow();
      installed.put(
          other.component(),
          lay(
              store,
              other.engine(),
              """
              {"id":"%s","api":"0.5.0","requires":%s,"exports":[],"entry":"%s"}
              """
                  .formatted(
                      other.component(),
                      other.requiresTool() ? "[\"" + extension.component() + "\"]" : "[]",
                      other.engine().getName()),
              Map.of()));
    }
    var locked = new ArrayList<String>();
    installed.forEach((id, fingerprint) -> locked.add("\"" + id + "\":\"" + fingerprint + "\""));
    Files.writeString(lock, "{\"components\":{" + String.join(",", locked) + "},\"libraries\":{}}");
    return installed;
  }

  /// Writes one component jar where its fingerprint says, and gives the fingerprint.
  static String lay(Path store, Class<?> engine, String metadata, Map<String, byte[]> parts)
      throws IOException {
    var component = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(component)) {
      addClasses(zip, engine);
      for (var part : parts.entrySet()) {
        entry(zip, part.getKey(), part.getValue());
      }
      entry(zip, "component.json", metadata.getBytes(StandardCharsets.UTF_8));
    }
    byte[] bytes = component.toByteArray();
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Path jars = Files.createDirectories(store.resolve("components"));
    Files.write(jars.resolve(fingerprint.digits() + ".jar"), bytes);
    return fingerprint.text();
  }

  /// Lays the library where its fingerprint says and names it in the installed lock.
  static void lockHalls(Path site, Map<String, String> shipped) throws IOException {
    lockHalls(site.resolve(".ae"), site.resolve("ae.lock"), shipped);
  }

  static void lockWorldLibrary(Path root, Map<String, String> shipped) throws IOException {
    lockHalls(root.resolve(".ae-world"), root.resolve("world.lock"), shipped);
  }

  private static void lockHalls(Path store, Path lock, Map<String, String> shipped)
      throws IOException {
    var files = new TreeMap<String, String>(shipped);
    files.putIfAbsent("library.json", "{\"uses\":[]}\n");
    var manifest = new ArrayList<JsonValue>();
    for (var file : files.entrySet()) {
      manifest.add(
          new JsonArray(
              List.of(
                  new JsonString(file.getKey()),
                  new JsonString(
                      Fingerprint.of(file.getValue().getBytes(StandardCharsets.UTF_8)).text()))));
    }
    Fingerprint version = Fingerprint.of(new JsonArray(manifest));
    Path directory = store.resolve("libraries/" + version.digits());
    for (var file : files.entrySet()) {
      Path target = directory.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.writeString(target, file.getValue());
    }
    Files.writeString(
        lock,
        Files.readString(lock)
            .replace(
                "\"libraries\":{}",
                "\"libraries\":{\"fixture.halls\":\"" + version.text() + "\"}"));
  }

  /// Archives the entry and its declared classes in stable name order.
  private static void addClasses(ZipOutputStream zip, Class<?> entry) throws IOException {
    addClass(zip, entry.getName().replace('.', '/') + ".class");
    var children =
        Arrays.stream(entry.getDeclaredClasses())
            .sorted(Comparator.comparing(Class::getName))
            .toList();
    for (Class<?> child : children) {
      addClasses(zip, child);
    }
  }

  private static void addClass(ZipOutputStream zip, String name) throws IOException {
    try (var input = WorkerGestureFixture.class.getClassLoader().getResourceAsStream(name)) {
      if (input == null) throw new IOException("missing gesture class " + name);
      entry(zip, name, input.readAllBytes());
    }
  }

  private static void entry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
    var entry = new ZipEntry(name);
    entry.setTime(0);
    zip.putNextEntry(entry);
    zip.write(bytes);
    zip.closeEntry();
  }

  private static JsonObject json(String text) {
    if (CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8))
        instanceof ReadResult.Accepted(JsonObject value)) return value;
    throw new AssertionError("invalid test request: " + text);
  }
}
