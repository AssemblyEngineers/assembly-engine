package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.serve.Delivery;

/// A runnable site with a private-store solver registered outside its element's component.
record PrivateStoreSite(Path root, Map<String, String> components) {
  static final String COMPONENT = "fixture.infrastructure";
  static final String STORE = "data/stores/" + COMPONENT;
  static final String DESIGN = "transport rail { width = 7 }\n";
  static final String CONTROLS_PROPERTY = "assembly.privateStoreFixture";
  static final String API_LEVEL = "0.2.0";
  static final String SNAPSHOT = "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae";
  static final String REGISTRY = "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final long ZIP_TIMESTAMP = 315532800000L;

  /// Reuses the existing worker fixture jars, replacing one nested authoring part and its entry.
  static PrivateStoreSite install(Path root, String level) throws IOException {
    root = root.toRealPath();
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(root, WorkerListFixtures.Variant.ACCEPTANCE));
    mapping.remove("fixture.roads");
    Path jars = root.resolve(".ae/components");
    String original = mapping.get(COMPONENT).substring("sha256:".length());
    byte[] changed = replacePart(Files.readAllBytes(jars.resolve(original + ".jar")), level);
    Fingerprint print = Fingerprint.of(changed);
    Files.write(jars.resolve(print.digits() + ".jar"), changed);
    mapping.put(COMPONENT, print.text());

    var locked = new TreeMap<String, JsonValue>();
    mapping.forEach((id, fingerprint) -> locked.put(id, new JsonString(fingerprint)));
    var lock =
        new JsonObject(
            Map.of("components", new JsonObject(locked), "libraries", new JsonObject(Map.of())));
    Files.write(root.resolve("ae.lock"), CanonicalJson.write(lock));
    Files.writeString(
        root.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [9, 9, 9] }
          uses = ["fixture.transport", "fixture.infrastructure"]
        }
        """,
        StandardCharsets.UTF_8);
    Files.writeString(root.resolve("track.ae"), DESIGN, StandardCharsets.UTF_8);
    return new PrivateStoreSite(root, Map.copyOf(mapping));
  }

  /// Give the public command a world while preserving the original reader's independent fixture.
  static PrivateStoreSite world(Path root, String level) throws IOException {
    var site = install(root, level);
    Path selected = site.root();
    WorkerListFixtures.world(
        selected,
        "min = [0, 0, 0] max = [9, 9, 9]",
        "\"fixture.transport\", \"fixture.infrastructure\"");
    Files.move(selected.resolve(".ae/components"), selected.resolve(".ae-world/components"));
    Files.move(selected.resolve("ae.lock"), selected.resolve("world.lock"));
    Files.move(selected.resolve("track.ae"), selected.resolve("bay/track.ae"));
    Files.delete(selected.resolve("site.ae"));
    return site;
  }

  boolean world() {
    return Files.isRegularFile(root.resolve("world.ae"));
  }

  Path assembly() {
    return world() ? root.resolve("bay") : root;
  }

  /// Packages the compiled test provider without changing the fixture's engine entry or closure.
  private static byte[] replacePart(byte[] original, String level) throws IOException {
    String entry = "fixture.infrastructure.authoring.PrivateStoreTools";
    String path = entry.replace('.', '/') + ".class";
    var nested = new ByteArrayOutputStream();
    try (var jar = new ZipOutputStream(nested);
        var compiled = PrivateStoreSite.class.getResourceAsStream("/" + path)) {
      if (compiled == null) throw new IOException("missing compiled solver fixture " + path);
      zip(jar, path, compiled.readAllBytes());
    }

    var rebuilt = new ByteArrayOutputStream();
    try (var source = new ZipInputStream(new ByteArrayInputStream(original));
        var jar = new ZipOutputStream(rebuilt)) {
      for (ZipEntry next = source.getNextEntry(); next != null; next = source.getNextEntry()) {
        if (next.isDirectory()) continue;
        String name = next.getName();
        byte[] bytes =
            switch (name) {
              case "component.json" -> descriptor(source.readAllBytes(), entry, level);
              case "META-INF/assembly/authoring.jar" -> nested.toByteArray();
              default -> source.readAllBytes();
            };
        zip(jar, name, bytes);
      }
    }
    return rebuilt.toByteArray();
  }

  private static byte[] descriptor(byte[] original, String entry, String level) {
    var descriptor = new TreeMap<>(json(new String(original, StandardCharsets.UTF_8)).members());
    var part =
        new TreeMap<>(assertInstanceOf(JsonObject.class, descriptor.get("authoring")).members());
    part.put("entry", new JsonString(entry));
    part.put("api", new JsonString(level));
    descriptor.put("authoring", new JsonObject(part));
    return CanonicalJson.write(new JsonObject(descriptor));
  }

  /// Writes deterministic entries so rebuilding the fixture does not affect input identities.
  private static void zip(ZipOutputStream jar, String path, byte[] bytes) throws IOException {
    var entry = new ZipEntry(path);
    entry.setTime(ZIP_TIMESTAMP);
    jar.putNextEntry(entry);
    jar.write(bytes);
    jar.closeEntry();
  }

  Path controls() {
    return root.resolve(".ae/private-store-probe");
  }

  Path store() {
    return assembly().resolve(STORE);
  }

  Path jobs() {
    return root.resolve(world() ? ".ae-world/jobs" : ".ae/jobs");
  }

  /// Gives the callback independent golden bytes and the result to return after it is released.
  void prepare(PrivateStoreScenario.Job scenario) throws IOException {
    var probe =
        scenario.reads() ? PrivateStoreScenario.ReadProbe.ALL : PrivateStoreScenario.ReadProbe.NONE;
    prepare(scenario, probe);
  }

  /// Lets an isolated API probe reuse the same live-change and expected-result fixture.
  void prepare(PrivateStoreScenario.Job scenario, PrivateStoreScenario.ReadProbe probe)
      throws IOException {
    replaceFiles(store(), scenario.before());
    replaceFiles(controls().resolve("expected"), scenario.before());
    replaceFiles(controls().resolve("writes"), scenario.writes());
    Files.createDirectories(controls().resolve("expected"));
    Files.createDirectories(controls().resolve("writes"));
    Files.writeString(
        controls().resolve("outcome"), scenario.outcome().text(), StandardCharsets.UTF_8);
    Files.writeString(controls().resolve("reads"), probe.text(), StandardCharsets.UTF_8);
  }

  /// Replaces a scratch store with a captured or changed golden set, including a missing root.
  static void replaceFiles(Path directory, Map<String, String> contents) throws IOException {
    if (Files.exists(directory)) CaseFiles.delete(directory);
    if (contents.isEmpty()) return;
    Files.createDirectories(directory);
    for (var entry : contents.entrySet()) {
      Files.createDirectories(directory.resolve(entry.getKey()).getParent());
      Files.writeString(
          directory.resolve(entry.getKey()), entry.getValue(), StandardCharsets.UTF_8);
    }
  }

  /// Reads component-relative paths, retaining empty files and rejecting deeper nesting.
  Map<String, String> readFiles(Path directory) throws IOException {
    if (Files.notExists(directory)) return Map.of();
    var contents = new TreeMap<String, String>();
    try (var files = Files.walk(directory)) {
      for (Path file : files.filter(path -> !path.equals(directory)).toList()) {
        var name = directory.relativize(file);
        if (name.getNameCount() == 1 && Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS))
          continue;
        if (name.getNameCount() > 2) throw new IOException("not a regular store file: " + file);
        var bytes = org.assemblyengine.engine.language.TestSites.reservedBytes(root, file);
        contents.put(name.toString(), new String(bytes, StandardCharsets.UTF_8));
      }
    }
    return contents;
  }

  /// Uses the real editor checkpoint producer and the same delivery record as the serve worker.
  Delivery.Retained retained(long session) throws Exception {
    var checkpoint = WorkerListFixtures.checkpoint(root);
    String snapshot = assertInstanceOf(JsonString.class, checkpoint.members().get("id")).value();
    var init =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(root.toUri().toString()),
                "capabilities",
                new JsonObject(Map.of())));
    var current = new Delivery.Current(init, List.of());
    var load =
        new Delivery.Load(
            components,
            List.of("fixture.transport", COMPONENT),
            List.of(),
            Optional.of(checkpoint),
            0,
            current,
            session);
    return new Delivery.Retained(Optional.of(snapshot), false, Optional.of(load));
  }

  /// Installs the stored world and registry required by a full compile and plan.
  void installWorld() throws IOException {
    Path state = root.resolve(world() ? ".ae-world" : ".ae");
    Path snapshots = Files.createDirectories(state.resolve("snapshots"));
    Path registries = Files.createDirectories(state.resolve("registry"));
    Files.copy(
        FIXTURES.resolve("tiled-snapshots/pool/snapshots/" + SNAPSHOT + ".json"),
        snapshots.resolve(SNAPSHOT + ".json"));
    Files.copy(
        FIXTURES.resolve(
            "snapshot-store/registry-vanilla-physics/.ae/registry/" + REGISTRY + ".json"),
        registries.resolve(REGISTRY + ".json"));
  }

  static EditorInputs worldInputs() {
    return new EditorInputs(
        Optional.of(new DigestPrefix(SNAPSHOT)), Optional.of(new DigestPrefix(REGISTRY)));
  }

  static JsonObject json(String text) {
    var parsed = CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(
        JsonObject.class, assertInstanceOf(ReadResult.Accepted.class, parsed).value());
  }
}
