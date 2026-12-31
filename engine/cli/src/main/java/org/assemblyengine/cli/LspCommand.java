package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.lsp.LspServer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;

/// Serves one language server session on standard input and output. Both stored files are optional:
/// without them the server still reads, binds and checks the designs, and a client can select them
/// during the session.
@Command(
    name = "lsp",
    description = "Serves editor features on standard input and output.",
    preprocessor = ArgumentOrder.Arguments.class)
final class LspCommand implements SiteCommand {
  @Mixin StoredSelectors selectors = new StoredSelectors();

  @Override
  public ExitCode run(Path site, EventSink events) {
    UncaughtFaults.serveASession();
    try {
      int status = LspServer.runWorld(events.input(), events.output(), selectors.startup());
      return status == 0 ? ExitCode.FINISHED : ExitCode.REFUSED;
    } catch (IOException failure) {
      events.protocolFailure(failure);
      return ExitCode.IO;
    }
  }
}
