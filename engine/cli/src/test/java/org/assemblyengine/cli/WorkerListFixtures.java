package org.assemblyengine.cli;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.lsp.CompileChannel;
import org.assemblyengine.lsp.LspServer;

/// Builds test jars from checked engine fixtures and compiled test authoring parts.
public final class WorkerListFixtures {
  private static final int CHECKPOINT_TIMEOUT_SECONDS = 30;

  /// The original component mapping or one with a replacement transport part.
  public enum Variant {
    ORIGINAL,
    CHANGED,
    REPLAY,
    SOLVE,
    OBSERVED,
    GENERATION,
    ACCEPTANCE,
    FALLBACK_ORIGINAL,
    FALLBACK_REVISED
  }

  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "authoring", "worker-routes");
  private static final Map<String, String> DIGESTS =
      Map.of(
          "fixture.earthworks", "84a4e6504260bb4052ba5abab74d4f1f97f84330bf929b8232c2be8aba5056e9",
          "fixture.infrastructure",
              "f9b33d41c21ecd8518bbaba9347109168998706c9eb29fa28ab0c813e9fbe4f7",
          "fixture.roads", "d9f1205bf0ac2aa17b01f6562dbfd32be4b0a8e1abd5da8b80525582a41f3301",
          "fixture.transport", "8aa36406f754c0494c2fe3b92edfa1ef92a7144a805f69467fff93662f022357");

  private WorkerListFixtures() {}

  /// Creates a single assembly and its world, leaving storage empty until a command uses it.
  public static void world(Path root, String bounds, String uses) throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve("world.ae"), "world hall { language = 1 format = 2 uses = [" + uses + "] }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { " + bounds + " } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
  }

  /// The public Studio handshake identifies both the opened world and its assembly.
  static String initialize(Path root, String extraParams) {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
        + root.toUri()
        + "\",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\"}}"
        + extraParams
        + "}}";
  }

  /// Obtains the whole checkpoint from the real compile producer.
  public static JsonObject checkpoint(Path site) throws Exception {
    return checkpoint(site, EditorInputs.NONE);
  }

  /// Obtains a checkpoint with the requested stored world selections.
  static JsonObject checkpoint(Path site, EditorInputs editorInputs) throws Exception {
    boolean world = Files.exists(site.resolve("world.ae"));
    var params = new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString())));
    if (world) {
      var initialize =
          (JsonObject)
              ((ReadResult.Accepted)
                      CanonicalJson.readValue(
                          initialize(site, "").getBytes(StandardCharsets.UTF_8)))
                  .value();
      params = (JsonObject) initialize.members().get("params");
    }
    var channel = new CaptureChannel();
    channel.inputs.add(List.of(new CompileChannel.Begin(params, true, JsonNull.NULL)));
    var runner =
        CompletableFuture.runAsync(
                () -> {
                  try {
                    if (world) LspServer.compileWorld(channel, editorInputs);
                    else LspServer.compile(channel, editorInputs);
                  } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                  }
                })
            .whenComplete((_, failure) -> {
              if (failure != null) channel.retained.completeExceptionally(failure);
            });
    try {
      return channel.retained.get(CHECKPOINT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (TimeoutException failure) {
      throw new IllegalStateException(
          "compile did not produce a checkpoint: " + channel.messages, failure);
    } finally {
      channel.inputs.add(List.of());
      runner.get(CHECKPOINT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
  }

  /// Receives the checkpoint and closes the producer after it is captured.
  private static final class CaptureChannel implements CompileChannel {
    private final LinkedBlockingQueue<List<Input>> inputs = new LinkedBlockingQueue<>();
    private final CompletableFuture<JsonObject> retained = new CompletableFuture<>();
    private final List<String> messages = new CopyOnWriteArrayList<>();

    @Override
    public Optional<Input> take() throws IOException {
      try {
        return inputs.take().stream().findFirst();
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IOException(failure);
      }
    }

    @Override
    public void prepareBound(int compile, String snapshot, JsonObject value) {
      retained.complete(value);
    }

    @Override
    public void send(JsonObject message) {
      if (new JsonString("textDocument/publishDiagnostics").equals(message.members().get("method")))
        messages.add(message.toString());
    }

    @Override
    public void compileStarted(Started started) {}

    @Override
    public void compileEnded(int run) {}

    @Override
    public void compiled(int compile) {
      retained.completeExceptionally(
          new IllegalStateException("compile produced no checkpoint: " + messages));
    }

    @Override
    public void published(String path, Diagnostics diagnostics) {
      messages.add(path + ": " + diagnostics);
    }

    @Override
    public void bound(int compile, String snapshot, JsonObject value) {}

    @Override
    public void resourceFailed(int compile, String snapshot, Map<String, Integer> versions) {
      retained.completeExceptionally(new IllegalStateException("checkpoint encoding failed"));
    }

    @Override
    public void accepted(JsonObject buffer) {}

    @Override
    public void closed(String path) {}

    @Override
    public void context(JsonObject context) {}

    @Override
    public void unblocked() {}

    @Override
    public void resynchronization(Resynchronization state) {}

    @Override
    public void resynchronizationTaken(Resynchronization state) {}
  }

  /// Installs the physics pack with a loadable test entry.
  static String installPhysics(Path site) throws IOException {
    String source = "e436fce9f7367b99e80f99dc28b8d05f73cb168e8dd61b589f87bad4779d959d";
    byte[] original =
        Files.readAllBytes(
            Path.of(
                System.getProperty("assembly.fixtureRoot"),
                "block-packs",
                "physics",
                ".ae",
                "components",
                source + ".jar"));
    var rebuilt = new ByteArrayOutputStream();
    try (var input = new ZipInputStream(new ByteArrayInputStream(original));
        var output = new ZipOutputStream(rebuilt)) {
      for (ZipEntry entry = input.getNextEntry(); entry != null; entry = input.getNextEntry()) {
        byte[] bytes = input.readAllBytes();
        if (entry.getName().equals("fixture/physics/Entry.class")) {
          try (var replacement =
              WorkerListFixtures.class.getClassLoader().getResourceAsStream(entry.getName())) {
            if (replacement == null) throw new IOException("missing physics entry");
            bytes = replacement.readAllBytes();
          }
        }
        write(output, entry.getName(), bytes);
      }
    }
    byte[] bytes = rebuilt.toByteArray();
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Files.write(site.resolve(".ae/components/" + fingerprint.digits() + ".jar"), bytes);
    retain(fingerprint, bytes);
    return fingerprint.text();
  }

  /// Writes a lock and its component jars, returning the captured fingerprint mapping.
  public static Map<String, String> install(Path site) throws IOException {
    return install(site, Variant.ORIGINAL);
  }

  /// Writes the selected load of test components.
  public static Map<String, String> install(Path site, Variant variant) throws IOException {
    return install(site.resolve(".ae"), site.resolve("ae.lock"), variant);
  }

  public static Map<String, String> installWorld(Path root, Variant variant) throws IOException {
    return install(root.resolve(".ae-world"), root.resolve("world.lock"), variant);
  }

  private static Map<String, String> install(Path store, Path lock, Variant variant)
      throws IOException {
    Path jars = Files.createDirectories(store.resolve("components"));
    var mapping = new TreeMap<String, String>();
    for (var entry : DIGESTS.entrySet()) {
      Path fixture =
          entry.getKey().equals("fixture.roads")
              ? FIXTURE.resolveSibling("parts-declared")
              : FIXTURE;
      byte[] outer =
          Files.readAllBytes(fixture.resolve(".ae/components/" + entry.getValue() + ".jar"));
      outer = withPart(outer, entry.getKey(), variant);
      Fingerprint fingerprint = Fingerprint.of(outer);
      Files.write(jars.resolve(fingerprint.digits() + ".jar"), outer);
      retain(fingerprint, outer);
      mapping.put(entry.getKey(), fingerprint.text());
    }
    String components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(java.util.stream.Collectors.joining(","));
    Files.writeString(
        lock, "{\"components\":{" + components + "},\"libraries\":{}}", StandardCharsets.UTF_8);
    return Map.copyOf(mapping);
  }

  /// Retains the exact generated jars when a validation run requests evidence.
  private static void retain(Fingerprint fingerprint, byte[] bytes) throws IOException {
    String directory = System.getProperty("assembly.workerFixtureEvidence");
    if (directory != null) {
      Path destination = Files.createDirectories(Path.of(directory));
      Files.write(destination.resolve(fingerprint.digits() + ".jar"), bytes);
    }
  }

  /// Replaces an authoring part while keeping the original engine classes.
  private static byte[] withPart(byte[] outer, String component, Variant variant)
      throws IOException {
    Part replacement = part(component, variant);
    String packagePath = component.replace('.', '/') + "/";
    var part = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(part)) {
      writeClasses(zip, packagePath + "authoring/", replacement.authoringClasses());
    }
    var rebuilt = new ByteArrayOutputStream();
    try (var input = new ZipInputStream(new ByteArrayInputStream(outer));
        var output = new ZipOutputStream(rebuilt)) {
      for (ZipEntry entry = input.getNextEntry(); entry != null; entry = input.getNextEntry()) {
        if (entry.isDirectory()) continue;
        String name = entry.getName();
        byte[] bytes =
            switch (name) {
              case "META-INF/assembly/authoring.jar" -> part.toByteArray();
              case "component.json" -> descriptor(input.readAllBytes(), component, replacement);
              default ->
                  replacement.engine().replaceEntry() && name.equals(packagePath + "Entry.class")
                      ? fixtureClass(name)
                      : input.readAllBytes();
            };
        write(output, name, bytes);
      }
      writeClasses(output, packagePath, replacement.engine().addedClasses());
    }
    return rebuilt.toByteArray();
  }

  /// The descriptor's entry points and the classes that must be present on each side of the jar.
  private record Part(String authoringEntry, List<String> authoringClasses, EnginePart engine) {}

  /// Some variants keep the original entry in the jar even when the descriptor names another.
  private record EnginePart(String entry, boolean replaceEntry, List<String> addedClasses) {}

  private static final EnginePart ORIGINAL_ENGINE = new EnginePart("Entry", false, List.of());
  private static final EnginePart EMPTY_LOWERER_ENGINE =
      new EnginePart("Entry", true, List.of("Entry$Empty"));

  private static Part part(String component, Variant variant) {
    return switch (component) {
      case "fixture.earthworks" -> earthworksPart(variant);
      case "fixture.transport" -> transportPart(variant);
      case "fixture.infrastructure" ->
          new Part(
              "Tools", List.of("Tools", "Tools$Drag"), new EnginePart("Entry", true, List.of()));
      case "fixture.roads" -> new Part("Tools", List.of("Tools", "Tools$Drag"), ORIGINAL_ENGINE);
      default -> throw new IllegalArgumentException("unknown fixture component " + component);
    };
  }

  private static Part earthworksPart(Variant variant) {
    return switch (variant) {
      case REPLAY ->
          new Part("ReplayTools", List.of("ReplayTools", "ReplayTools$Drag"), EMPTY_LOWERER_ENGINE);
      // The observed tools delegate to the original tools, including the lazily loaded class.
      case OBSERVED ->
          new Part(
              "ObservedTools",
              List.of(
                  "ObservedTools", "ObservedTools$Observed", "Tools", "Tools$Drag", "Tools$Lazy"),
              EMPTY_LOWERER_ENGINE);
      case ORIGINAL, CHANGED, SOLVE, GENERATION, ACCEPTANCE, FALLBACK_ORIGINAL, FALLBACK_REVISED ->
          new Part("Tools", List.of("Tools", "Tools$Drag", "Tools$Lazy"), EMPTY_LOWERER_ENGINE);
    };
  }

  private static Part transportPart(Variant variant) {
    return switch (variant) {
      case CHANGED ->
          new Part("ToolsNext", List.of("ToolsNext", "ToolsNext$Drag"), ORIGINAL_ENGINE);
      case SOLVE -> new Part("SolveTools", List.of("SolveTools"), EMPTY_LOWERER_ENGINE);
      case GENERATION ->
          new Part(
              "GenerationTools",
              List.of("GenerationTools", "GenerationTools$Inspect"),
              new EnginePart(
                  "GenerationEntry", false, List.of("GenerationEntry", "GenerationEntry$Empty")));
      case ACCEPTANCE ->
          new Part(
              "SolveTools",
              List.of("SolveTools"),
              new EnginePart(
                  "AcceptanceEntry",
                  true,
                  List.of("Entry$Empty", "AcceptanceEntry", "AcceptanceEntry$CheckPayload")));
      case FALLBACK_ORIGINAL -> fallbackPart("FallbackEntry");
      case FALLBACK_REVISED -> fallbackPart("FallbackEntry$Revised");
      case ORIGINAL, REPLAY, OBSERVED ->
          new Part("Tools", List.of("Tools", "Tools$Drag"), ORIGINAL_ENGINE);
    };
  }

  private static Part fallbackPart(String entry) {
    return new Part(
        "FallbackTools",
        List.of("FallbackTools"),
        new EnginePart(
            entry,
            false,
            List.of("FallbackEntry", "FallbackEntry$Revised", "FallbackEntry$CheckPayload")));
  }

  private static byte[] descriptor(byte[] original, String component, Part part) {
    return new String(original, StandardCharsets.UTF_8)
        .replace("\"exports\": [\"fixture.earthworks.authoring.profile\"]", "\"exports\": []")
        .replace("\"exports\": [\"fixture.infrastructure.authoring.network\"]", "\"exports\": []")
        .replace(component + ".authoring.Tools", component + ".authoring." + part.authoringEntry())
        .replace(component + ".Entry", component + "." + part.engine().entry())
        .getBytes(StandardCharsets.UTF_8);
  }

  private static void writeClasses(ZipOutputStream zip, String prefix, List<String> classes)
      throws IOException {
    for (String type : classes) {
      String name = prefix + type + ".class";
      write(zip, name, fixtureClass(name));
    }
  }

  private static byte[] fixtureClass(String name) throws IOException {
    try (var input = WorkerListFixtures.class.getClassLoader().getResourceAsStream(name)) {
      if (input == null) throw new IOException("missing fixture class " + name);
      return input.readAllBytes();
    }
  }

  /// Adds one entry to a jar.
  private static void write(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
    var entry = new ZipEntry(name);
    entry.setTime(315532800000L);
    zip.putNextEntry(entry);
    zip.write(bytes);
    zip.closeEntry();
  }
}
