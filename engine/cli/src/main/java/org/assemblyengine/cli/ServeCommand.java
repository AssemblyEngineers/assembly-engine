package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.serve.ServeServer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;

/// Serves one `ae serve` session on standard input and output: every method of the language server,
/// with the compiles in a compile process and the tools and solvers in a worker, which both run as
/// processes of their own. Both stored files are optional, as for `ae lsp`.
@Command(
    name = "serve",
    description = "Serves editor features, tools and jobs on standard input and output.",
    preprocessor = ArgumentOrder.Arguments.class)
final class ServeCommand implements SiteCommand {
  @Mixin StoredSelectors selectors = new StoredSelectors();

  @Override
  public ExitCode run(Path site, EventSink events) {
    UncaughtFaults.serveASession();
    return SiteCommand.reportingFailure(events, () -> serve(site, events));
  }

  /// Serves the client, passing scene recovery failures to the command boundary.
  ExitCode serve(Path site, EventSink events) throws EngineIoException {
    var streams = new ServeServer.Streams(events.input(), events.protocol(), events.error());
    var launcher = new ChildLauncher(site, selectors.startup());
    try {
      int status = ServeServer.run(streams, new RelayedProtocol(), launcher, site);
      return status == 0 ? ExitCode.FINISHED : ExitCode.REFUSED;
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      events.protocolFailure(failure);
      return ExitCode.IO;
    }
  }
}
