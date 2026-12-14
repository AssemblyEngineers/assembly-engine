package org.assemblyengine.cli;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.EditorInputs;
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
    ACCEPTANCE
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

  /// Obtains the whole checkpoint from the real compile producer.
  public static JsonObject checkpoint(Path site) throws Exception {
    return checkpoint(site, EditorInputs.NONE);
  }

  /// Obtains a checkpoint with the requested stored world selections.
  static JsonObject checkpoint(Path site, EditorInputs editorInputs) throws Exception {
    var channel = new CaptureChannel();
    channel.inputs.add(
        List.of(
            new CompileChannel.Begin(
                new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString()))),
                true,
                JsonNull.NULL)));
    var runner =
        CompletableFuture.runAsync(() -> {
          try {
            LspServer.compile(channel, editorInputs);
          } catch (IOException failure) {
            channel.retained.completeExceptionally(failure);
          }
        });
    try {
      return channel.retained.get(CHECKPOINT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      channel.inputs.add(List.of());
      runner.get(CHECKPOINT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
  }

  /// Receives the checkpoint and closes the producer after it is captured.
  private static final class CaptureChannel implements CompileChannel {
    private final LinkedBlockingQueue<List<Input>> inputs = new LinkedBlockingQueue<>();
    private final CompletableFuture<JsonObject> retained = new CompletableFuture<>();
    private final List<JsonObject> messages = new CopyOnWriteArrayList<>();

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
        messages.add(message);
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
    public void published(String path, Diagnostics diagnostics) {}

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
    Path jars = Files.createDirectories(site.resolve(".ae/components"));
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
        site.resolve("ae.lock"),
        "{\"components\":{" + components + "},\"libraries\":{}}",
        StandardCharsets.UTF_8);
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
    boolean changed = component.equals("fixture.transport") && variant == Variant.CHANGED;
    boolean replay = component.equals("fixture.earthworks") && variant == Variant.REPLAY;
    boolean observed = component.equals("fixture.earthworks") && variant == Variant.OBSERVED;
    boolean acceptance = component.equals("fixture.transport") && variant == Variant.ACCEPTANCE;
    boolean solve =
        component.equals("fixture.transport") && (variant == Variant.SOLVE || acceptance);
    boolean generation = component.equals("fixture.transport") && variant == Variant.GENERATION;
    String packagePath =
        component.replace('.', '/')
            + "/authoring/"
            + (replay
                ? "ReplayTools"
                : observed
                    ? "ObservedTools"
                    : changed
                        ? "ToolsNext"
                        : solve ? "SolveTools" : generation ? "GenerationTools" : "Tools");
    var part = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(part)) {
      var suffixes =
          generation
              ? new String[] {".class", "$Inspect.class"}
              : solve
                  ? new String[] {".class"}
                  : observed
                      ? new String[] {".class", "$Observed.class"}
                      : replay
                          ? new String[] {".class", "$Drag.class"}
                          : component.equals("fixture.earthworks")
                              ? new String[] {".class", "$Drag.class", "$Lazy.class"}
                              : new String[] {".class", "$Drag.class"};
      for (String suffix : suffixes) {
        String name = packagePath + suffix;
        try (var input = WorkerListFixtures.class.getClassLoader().getResourceAsStream(name)) {
          if (input == null) throw new IOException("missing fixture class " + name);
          write(zip, name, input.readAllBytes());
        }
      }
      if (observed) {
        for (String suffix : new String[] {".class", "$Drag.class", "$Lazy.class"}) {
          String name = "fixture/earthworks/authoring/Tools" + suffix;
          try (var input = WorkerListFixtures.class.getClassLoader().getResourceAsStream(name)) {
            if (input == null) throw new IOException("missing fixture class " + name);
            write(zip, name, input.readAllBytes());
          }
        }
      }
    }
    var rebuilt = new ByteArrayOutputStream();
    try (var input = new ZipInputStream(new ByteArrayInputStream(outer));
        var output = new ZipOutputStream(rebuilt)) {
      for (ZipEntry entry = input.getNextEntry(); entry != null; entry = input.getNextEntry()) {
        if (entry.isDirectory()) continue;
        byte[] bytes = input.readAllBytes();
        if (entry.getName().equals("META-INF/assembly/authoring.jar")) bytes = part.toByteArray();
        if ((component.equals("fixture.infrastructure")
                || component.equals("fixture.earthworks")
                || solve)
            && entry.getName().equals(component.replace('.', '/') + "/Entry.class")) {
          try (var replacement =
              WorkerListFixtures.class.getClassLoader().getResourceAsStream(entry.getName())) {
            if (replacement == null) throw new IOException("missing fixture engine entry");
            bytes = replacement.readAllBytes();
          }
        }
        if (entry.getName().equals("component.json")) {
          String descriptor = new String(bytes, StandardCharsets.UTF_8);
          descriptor =
              descriptor.replace(
                  "\"exports\": [\"fixture.earthworks.authoring.profile\"]", "\"exports\": []");
          descriptor =
              descriptor.replace(
                  "\"exports\": [\"fixture.infrastructure.authoring.network\"]", "\"exports\": []");
          if (changed)
            descriptor =
                descriptor.replace(
                    "fixture.transport.authoring.Tools", "fixture.transport.authoring.ToolsNext");
          if (solve)
            descriptor =
                descriptor.replace(
                    "fixture.transport.authoring.Tools", "fixture.transport.authoring.SolveTools");
          if (generation) {
            descriptor =
                descriptor.replace("fixture.transport.Entry", "fixture.transport.GenerationEntry");
            descriptor =
                descriptor.replace(
                    "fixture.transport.authoring.Tools",
                    "fixture.transport.authoring.GenerationTools");
          }
          if (acceptance)
            descriptor =
                descriptor.replace("fixture.transport.Entry", "fixture.transport.AcceptanceEntry");
          if (replay)
            descriptor =
                descriptor.replace(
                    "fixture.earthworks.authoring.Tools",
                    "fixture.earthworks.authoring.ReplayTools");
          if (observed)
            descriptor =
                descriptor.replace(
                    "fixture.earthworks.authoring.Tools",
                    "fixture.earthworks.authoring.ObservedTools");
          bytes = descriptor.getBytes(StandardCharsets.UTF_8);
        }
        write(output, entry.getName(), bytes);
      }
      if (component.equals("fixture.earthworks") || solve) {
        String name = component.replace('.', '/') + "/Entry$Empty.class";
        try (var lowerer = WorkerListFixtures.class.getClassLoader().getResourceAsStream(name)) {
          if (lowerer == null) throw new IOException("missing fixture lowerer " + name);
          write(output, name, lowerer.readAllBytes());
        }
      }
      if (generation) {
        for (String suffix : new String[] {".class", "$Empty.class"}) {
          String name = "fixture/transport/GenerationEntry" + suffix;
          try (var entry = WorkerListFixtures.class.getClassLoader().getResourceAsStream(name)) {
            if (entry == null) throw new IOException("missing generation fixture engine entry");
            write(output, name, entry.readAllBytes());
          }
        }
      }
      if (acceptance) {
        for (String suffix : new String[] {".class", "$CheckPayload.class"}) {
          String name = "fixture/transport/AcceptanceEntry" + suffix;
          try (var entry = WorkerListFixtures.class.getClassLoader().getResourceAsStream(name)) {
            if (entry == null) throw new IOException("missing acceptance fixture engine entry");
            write(output, name, entry.readAllBytes());
          }
        }
      }
    }
    return rebuilt.toByteArray();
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
