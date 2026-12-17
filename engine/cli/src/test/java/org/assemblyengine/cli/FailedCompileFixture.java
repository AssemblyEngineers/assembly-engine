package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.lsp.CompileChannel;
import org.assemblyengine.lsp.LspServer;

/// Keeps a compile producer alive across one valid binding and a failed later compile.
final class FailedCompileFixture implements CompileChannel {
  private static final int COMPILE_TIMEOUT_SECONDS = 30;
  private static final int NO_PENDING_CHECKPOINTS = 0;
  private final LinkedBlockingQueue<List<Input>> inputs = new LinkedBlockingQueue<>();
  private final LinkedBlockingQueue<Integer> compiled = new LinkedBlockingQueue<>();
  private final LinkedBlockingQueue<JsonObject> checkpoints = new LinkedBlockingQueue<>();
  private final List<Map.Entry<String, Diagnostics>> diagnostics = new CopyOnWriteArrayList<>();
  private final CompletableFuture<Void> runner;

  FailedCompileFixture(Path site) {
    inputs.add(
        List.of(
            new Begin(
                new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString()))),
                true,
                JsonNull.NULL)));
    runner =
        CompletableFuture.runAsync(() -> {
          try {
            LspServer.compile(this, EditorInputs.NONE);
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
        });
  }

  /// Receives the first complete binding and waits for its publication.
  JsonObject initial() throws Exception {
    JsonObject checkpoint = checkpoints.poll(COMPILE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    assertNotNull(checkpoint);
    assertNotNull(compiled.poll(COMPILE_TIMEOUT_SECONDS, TimeUnit.SECONDS));
    return checkpoint;
  }

  /// Compiles an unrelated malformed open buffer and verifies no replacement binding was produced.
  void fail(Path path) throws Exception {
    String body =
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
            + path.toUri()
            + "\",\"languageId\":\"ae\",\"version\":1,\"text\":\"transport broken {\\n\"}}}";
    inputs.add(List.of(new Message(body.getBytes(StandardCharsets.UTF_8))));
    assertNotNull(compiled.poll(COMPILE_TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertTrue(
        diagnostics.contains(Map.entry(path.getFileName().toString(), Diagnostics.SYNTAX)),
        diagnostics.toString());
    assertEquals(NO_PENDING_CHECKPOINTS, checkpoints.size());
  }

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
    checkpoints.add(value);
  }

  @Override
  public void compiled(int compile) {
    compiled.add(compile);
  }

  @Override
  public void published(String path, Diagnostics value) {
    diagnostics.add(Map.entry(path, value));
  }

  @Override
  public void send(JsonObject message) {}

  @Override
  public void compileStarted(Started started) {}

  @Override
  public void compileEnded(int run) {}

  @Override
  public void bound(int compile, String snapshot, JsonObject value) {}

  @Override
  public void resourceFailed(int compile, String snapshot, Map<String, Integer> versions) {}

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

  void finish() throws IOException {
    inputs.add(List.of());
    try {
      runner.get(COMPILE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IOException(failure);
    } catch (ExecutionException | TimeoutException failure) {
      throw new IOException(failure);
    }
  }
}
