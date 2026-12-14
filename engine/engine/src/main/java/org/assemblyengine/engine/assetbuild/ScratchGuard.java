package org.assemblyengine.engine.assetbuild;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/// Removes the scratch files that are still in use when the process exits, such as after an
/// interrupt, which ends it without running the cleanup of a run.
///
/// Scratch files beside the archive are named by counting up from zero, so a name is free again as
/// soon as its file is moved. A file is therefore guarded only while it is in use and released the
/// moment the run is done with it, and the one hook removes nothing else: a file of another run
/// that took the name meanwhile is left alone. Each guard has a token of its own, so that a run
/// releases only what it guarded, even when another run has taken the same name by then.
final class ScratchGuard {
  private static final Map<Path, Object> IN_USE = new ConcurrentHashMap<>();

  // A process that is already shutting down takes no hook. A run that starts then still cleans up
  // after itself, as every run does, and only the end of the process in the middle of that run
  // would leave its file.
  private static final @Nullable String REFUSED = register();

  private ScratchGuard() {}

  /// Registers the hook, if it is not registered, and tells whether it is. A run calls it before
  /// any long work, so the hook is there when an interrupt comes, and a later [#guard] only adds to
  /// the set, whatever the state of the process.
  static boolean arm() {
    return REFUSED == null;
  }

  /// Has the file removed at exit, until it is released, and gives the token to release it with.
  static Object guard(Path file) {
    Object token = new Object();
    IN_USE.put(file, token);
    return token;
  }

  /// Stops guarding the file, because it was moved or removed, unless a later guard holds it.
  static void release(Path file, Object token) {
    IN_USE.remove(file, token);
  }

  /// Whether the file is guarded now.
  static boolean guarded(Path file) {
    return IN_USE.containsKey(file);
  }

  /// Registers the hook, and gives why it could not be, which is that the process was shutting
  /// down.
  private static @Nullable String register() {
    try {
      Runtime.getRuntime()
          .addShutdownHook(
              new Thread(() -> IN_USE.keySet().forEach(file -> file.toFile().delete())));
      return null;
    } catch (IllegalStateException e) {
      return String.valueOf(e.getMessage());
    }
  }
}
