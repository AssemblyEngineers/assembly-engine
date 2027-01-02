package org.assemblyengine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.WorldLayout;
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
    if (root != null && LspProtocol.workspace(params).filter(this::isRoot).isEmpty()) {
      return Optional.empty();
    }
    return LspProtocol.initialize(params);
  }

  /// Compares the folders on disk, because one folder can have several paths: below a link, in
  /// another letter case, or by a short name on Windows. The children open the world by the
  /// client's path, so a path that they would refuse, such as a link to the world itself, is
  /// refused here. An offer names files by the world's real path, so a client compares files and
  /// not the text of their addresses.
  private boolean isRoot(Path folder) {
    try {
      return Files.isSameFile(WorldLayout.open(folder).root(), root);
    } catch (IOException failure) {
      CommandLog.refused("the client's folder cannot be compared with the world's", failure);
      return false;
    }
  }
}
