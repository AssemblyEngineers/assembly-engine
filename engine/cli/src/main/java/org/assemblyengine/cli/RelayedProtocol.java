package org.assemblyengine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.lsp.LspProtocol;
import org.assemblyengine.serve.ClientProtocol;
import org.jspecify.annotations.Nullable;

/// The language server's protocol as the front of `ae serve` speaks it, so a client reads the same
/// framing, refusals and `initialize` result from `ae serve` as from `ae lsp`.
final class RelayedProtocol implements ClientProtocol {
  private final @Nullable Path root;

  RelayedProtocol() {
    root = null;
  }

  RelayedProtocol(Path root) {
    this.root = root;
  }

  @Override
  public Optional<byte[]> read(InputStream input) throws IOException {
    return LspProtocol.read(input);
  }

  @Override
  public void write(OutputStream output, byte[] body) throws IOException {
    LspProtocol.write(output, body);
  }

  @Override
  public Envelope envelope(byte[] body) {
    return switch (LspProtocol.envelope(body)) {
      case LspProtocol.Request request ->
          new Request(request.id(), request.method(), request.params());
      case LspProtocol.Notification notification ->
          new Notification(notification.method(), notification.params());
      case LspProtocol.Invalid _ -> new Invalid();
      case LspProtocol.Unreadable _ -> new Unreadable();
    };
  }

  @Override
  public Optional<JsonObject> initialize(JsonValue params) {
    if (root != null && !LspProtocol.workspace(params).equals(Optional.of(root))) {
      return Optional.empty();
    }
    return LspProtocol.initialize(params);
  }
}
