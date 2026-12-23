package org.assemblyengine.serve;

import java.util.Optional;

/// The keys by which a newer notification for the client takes the place of an unsent one: a
/// document's diagnostics by its uri, the status by one key for all, a tool session's preview by
/// its session and whether it has range lines, and a job's progress by its job. A newer one makes
/// the older worth nothing.
///
/// A preview has `lines` only when they changed, so one that has them holds what no later preview
/// without them repeats. The two kinds therefore do not take each other's place.
final class Coalescing {
  private Coalescing() {}

  /// The key of a notification, or empty for one that no newer message replaces.
  static Optional<String> key(Messages.Notice notice) {
    Params params = notice.params();
    return switch (notice.method()) {
      case "textDocument/publishDiagnostics" -> Optional.of("diagnostics " + params.text("uri"));
      case "ae/status" -> Optional.of("status");
      case "ae/tool/preview" ->
          Optional.of(
              (params.member("lines").isPresent() ? "preview with lines " : "preview ")
                  + params.text("session"));
      case "ae/job/progress" -> Optional.of("progress " + params.text("job"));
      default -> Optional.empty();
    };
  }
}
