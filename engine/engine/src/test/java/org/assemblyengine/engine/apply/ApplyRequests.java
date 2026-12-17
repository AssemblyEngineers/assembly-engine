package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Finding;

/// Invokes an apply against the server configuration in a temporary site.
final class ApplyRequests {
  private ApplyRequests() {}

  /// How an apply ended, and each batch of warnings it handed over, in order.
  record Applied(List<List<Finding>> batches, ApplyOutcome outcome) {}

  static ApplyOutcome apply(Path site, String named, String server, ApplyMode mode)
      throws IOException {
    return apply(site, named, server, mode, _ -> {});
  }

  /// Applies, handing each batch of warnings to `warned` as the apply gives it.
  static ApplyOutcome apply(
      Path site, String named, String server, ApplyMode mode, Consumer<List<Finding>> warned)
      throws IOException {
    var prefix = new DigestPrefix(named.substring("p-".length()));
    return new Applier(site).apply(prefix, "servers.json", server, mode, warned);
  }

  /// Applies and keeps the warnings the apply handed over.
  static Applied applyWarned(Path site, String named, String server, ApplyMode mode)
      throws IOException {
    var batches = new ArrayList<List<Finding>>();
    ApplyOutcome outcome = apply(site, named, server, mode, batches::add);

    return new Applied(batches, outcome);
  }
}
