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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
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

  /// The two module entry trees and the design exercised by a fixture component.
  record Extension(
      String component, String api, Class<?> engine, Class<?> authoring, String route) {}

  private final Extension extension;
  private final Path site;
  private final WorkerLists lists;
  private final WorkerTools tools;
  private final Delivery.Retained retained;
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
    this.site = site;
    this.extension = extension;
    Map<String, String> mapping = install(site, extension);
    if (!halls.isEmpty()) lockHalls(site, halls);
    var checkpoint = WorkerListFixtures.checkpoint(site);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var kinds =
        ToolBinding.read(checkpoint).metadata().orElseThrow().kinds().stream()
            .map(Delivery.Kind::of)
            .toList();
    var load =
        new Delivery.Load(
            mapping, List.of(extension.component()), kinds, Optional.of(checkpoint), 0, current);
    retained = new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(load));
    lists = new WorkerLists(site);
    tools = new WorkerTools(site, lists);
  }

  List<Delivery.Kind> kinds() {
    return retained.load().orElseThrow().kinds();
  }

  JsonArray listed(List<Delivery.Kind> kinds) throws IOException {
    var load = retained.load().orElseThrow();
    return lists.entries(new Delivery.Load(load.fingerprints(), load.uses(), kinds), "tools");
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

  /// Installs isolated test classes and the matching design in a temporary site.
  static Map<String, String> install(Path site, Extension extension) throws IOException {
    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 uses = [\""
            + extension.component()
            + "\"] dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [15, 15, 15] } }\n");
    Files.writeString(site.resolve("route.ae"), extension.route());

    var part = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(part)) {
      addClasses(zip, extension.authoring());
    }
    var component = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(component)) {
      addClasses(zip, extension.engine());
      entry(zip, "META-INF/assembly/authoring.jar", part.toByteArray());
      entry(
          zip,
          "component.json",
          """
          {"id":"%s","api":"0.5.0","requires":[],"exports":[],"entry":"%s","authoring":{"api":"%s","entry":"%s","exports":[]}}
          """
              .formatted(
                  extension.component(),
                  extension.engine().getName(),
                  extension.api(),
                  extension.authoring().getName())
              .getBytes(StandardCharsets.UTF_8));
    }
    byte[] bytes = component.toByteArray();
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Path jars = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(jars.resolve(fingerprint.digits() + ".jar"), bytes);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\""
            + extension.component()
            + "\":\""
            + fingerprint.text()
            + "\"},\"libraries\":{}}");
    return Map.of(extension.component(), fingerprint.text());
  }

  /// Lays the library where its fingerprint says and names it in the installed lock.
  private static void lockHalls(Path site, Map<String, String> shipped) throws IOException {
    var files = new TreeMap<String, String>(shipped);
    files.put("library.json", "{\"uses\":[]}\n");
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
    Path directory = site.resolve(".ae/libraries/" + version.digits());
    for (var file : files.entrySet()) {
      Path target = directory.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.writeString(target, file.getValue());
    }
    Path lock = site.resolve("ae.lock");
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
