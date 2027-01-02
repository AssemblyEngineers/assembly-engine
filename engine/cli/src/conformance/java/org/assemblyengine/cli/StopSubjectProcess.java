package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.lsp.LspProtocol;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercises both commands as packaged modular processes, without building from inside a test.
final class StopSubjectProcess implements AutoCloseable {
  static final ObjectMapper JSON = new ObjectMapper();
  private static final int TIMEOUT_SECONDS = 120;
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final List<String> MODULES =
      List.of(
          "cli",
          "engine",
          "lsp",
          "serve",
          "workspace",
          "canonical-json",
          "extension-api",
          "authoring",
          "authoring-api",
          "logging",
          "sync-protocol",
          "world");

  private final Process process;
  private final Path error;
  private final ArrayList<JsonNode> pending = new ArrayList<>();
  private int nextId = 1;

  private StopSubjectProcess(Process process, Path error) {
    this.process = process;
    this.error = error;
  }

  /// A fresh packaged serve session with the fixture's captured registry and snapshot.
  static StopSubjectProcess serve(Path root) throws IOException {
    Path error = root.resolve("serve-stderr");
    return new StopSubjectProcess(
        command(root, List.of("serve")).redirectError(error.toFile()).start(), error);
  }

  /// Runs standalone solve and returns its terminal event, after the job is saved.
  static JsonNode solve(Path root, String target, String expected) throws Exception {
    Path output = root.resolve("solve-stdout");
    Path error = root.resolve("solve-stderr");
    var arguments =
        List.of(
            "--json",
            "solve",
            "--assembly",
            "bay",
            target,
            "--component",
            StopSubjectSite.COMPONENT,
            "--solver",
            "route");
    Process child =
        command(root, arguments)
            .redirectOutput(output.toFile())
            .redirectError(error.toFile())
            .start();
    try (var session = new StopSubjectProcess(child, error)) {
      session.exited(
          expected.equals("done") ? ExitCode.FINISHED.status() : ExitCode.REFUSED.status());
      List<String> lines = Files.readAllLines(output, StandardCharsets.UTF_8);
      return JSON.readTree(lines.getLast());
    }
  }

  /// Uses the packaged modules, excluding the test fixtures beside the production jars.
  private static ProcessBuilder command(Path root, List<String> arguments) {
    SourceLauncher.assumeRunnable();
    String modules =
        Stream.concat(
                MODULES.stream().map(name -> ENGINE.resolve(name + "/build/libs/" + name + ".jar")),
                Stream.of(ENGINE.resolve("cli/build/library-jars")))
            .map(Path::toString)
            .collect(Collectors.joining(File.pathSeparator));
    var command =
        new ArrayList<>(
            List.of(
                ENGINE.resolve("../bin/ae-java").toString(),
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                modules));
    command.addAll(arguments);
    command.addAll(
        List.of("--snapshot", StopSubjectSite.SNAPSHOT, "--registry", StopSubjectSite.REGISTRY));
    return new ProcessBuilder(command).directory(root.toFile());
  }

  /// Initializes the client, waits for a bound design and remembers its identity.
  String initialize(Path root) throws Exception {
    var params = JSON.createObjectNode().put("rootUri", root.toUri().toString());
    params.set("capabilities", JSON.readTree("{\"experimental\":{\"ae\":{\"status\":true}}}"));
    params
        .putObject("initializationOptions")
        .putObject("ae")
        .put("worldFormat", 2)
        .put("world", "hall")
        .put("assembly", "bay");
    request("initialize", params);
    notify("initialized", JSON.createObjectNode());
    return currentSnapshot();
  }

  /// Sends the newly edited source and waits for the compile that contains that exact version.
  void reopen(Path path) throws Exception {
    var document =
        JSON.createObjectNode()
            .put("uri", path.toUri().toString())
            .put("languageId", "ae")
            .put("version", 1)
            .put("text", Files.readString(path, StandardCharsets.UTF_8));
    notify("textDocument/didOpen", JSON.createObjectNode().set("textDocument", document));
    await(message ->
        message.path("method").asString().equals("ae/status")
            && message.path("params").path("versions").path("bay/" + path.getFileName()).asInt()
                == 1);
  }

  String currentSnapshot() throws Exception {
    JsonNode elements = request("ae/elements", JSON.getNodeFactory().missingNode());
    JsonNode snapshot = elements.path("snapshot");
    assertTrue(snapshot.isString(), elements.toString());
    return snapshot.asString();
  }

  /// Selects the element from its file's start in the latest published binding.
  String start(String target) throws Exception {
    var start = JSON.createObjectNode().put("line", 0).put("character", 0);
    var element = JSON.createObjectNode().put("path", "bay/" + target + ".ae").set("start", start);
    var params =
        JSON.createObjectNode()
            .put("component", StopSubjectSite.COMPONENT)
            .put("solver", "route")
            .set("target", element);
    JsonNode started = request("ae/job/start", params);
    String job = started.path("job").asString();
    assertFalse(job.isEmpty(), started.toString());
    return job;
  }

  void awaitProgress(String job) throws Exception {
    await(message ->
        message.path("method").asString().equals("ae/job/progress")
            && message.path("params").path("job").asString().equals(job));
  }

  JsonNode result(String job) throws Exception {
    return request("ae/job/result", JSON.createObjectNode().put("job", job));
  }

  /// Ends the session through the protocol before checking process exit.
  void shutdown() throws Exception {
    var noParams = JSON.getNodeFactory().missingNode();
    request("shutdown", noParams);
    notify("exit", noParams);
    exited(0);
  }

  /// Sends one request and returns its matching successful result.
  private JsonNode request(String method, JsonNode params) throws Exception {
    int id = nextId++;
    var request = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
    if (!params.isMissingNode()) request.set("params", params);
    LspProtocol.write(process.getOutputStream(), JSON.writeValueAsBytes(request));
    JsonNode reply = await(message -> message.path("id").asInt() == id);
    assertTrue(reply.has("result"), reply.toString());
    return reply.path("result");
  }

  private void notify(String method, JsonNode params) throws IOException {
    var message = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
    if (!params.isMissingNode()) message.set("params", params);
    LspProtocol.write(process.getOutputStream(), JSON.writeValueAsBytes(message));
  }

  /// Allows notifications to race requests without dropping either or waiting indefinitely.
  private JsonNode await(Predicate<JsonNode> matches) throws Exception {
    for (var seen = pending.iterator(); seen.hasNext(); ) {
      var message = seen.next();
      if (matches.test(message)) {
        seen.remove();
        return message;
      }
    }
    return CompletableFuture.supplyAsync(() -> readUntil(matches))
        .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
  }

  /// Reads frames until the waiting request or notification is available.
  private JsonNode readUntil(Predicate<JsonNode> matches) {
    try {
      while (true) {
        byte[] body =
            LspProtocol.read(process.getInputStream())
                .orElseThrow(() -> new AssertionError("serve closed its output: " + pending));
        JsonNode message = JSON.readTree(body);
        if (matches.test(message)) return message;
        pending.add(message);
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private void exited(int status) throws Exception {
    assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), "packaged CLI did not exit");
    assertEquals(status, process.exitValue(), Files.readString(error, StandardCharsets.UTF_8));
    assertEquals("", Files.readString(error, StandardCharsets.UTF_8));
  }

  @Override
  public void close() {
    if (!process.isAlive()) return;
    process.descendants().forEach(ProcessHandle::destroyForcibly);
    process.destroyForcibly().onExit().join();
  }
}
