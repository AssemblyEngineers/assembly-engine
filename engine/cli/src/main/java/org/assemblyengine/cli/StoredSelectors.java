package org.assemblyengine.cli;

import java.util.Optional;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import picocli.CommandLine.Option;

/// The stored files an editor session starts with, as `ae lsp` and `ae serve` take them: each
/// optional and given at most once. Without one, the checks that need it wait until a client
/// selects one.
final class StoredSelectors {
  private EditorInputs startup = EditorInputs.NONE;

  /// The stored files the command line selects.
  EditorInputs startup() {
    return startup;
  }

  // Both options are setter methods, and the JVM does not list a class's methods in the order they
  // are declared, so `order` fixes where each stands in the usage line and the option list.
  /// Receives the starting snapshot selector when the option is present.
  @Option(
      names = "--snapshot",
      order = 0,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description =
          "The stored snapshot to start with: its digest or a prefix of it. Without one, the"
              + " checks that need a world wait until a client selects a snapshot.")
  void snapshot(DigestPrefix selector) {
    startup = new EditorInputs(Optional.of(selector), startup.registry());
  }

  /// Receives the starting registry selector when the option is present.
  @Option(
      names = "--registry",
      order = 1,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description =
          "The stored registry dump to start with: its digest or a prefix of it. Without one, the"
              + " checks that need a registry wait until a client selects a registry dump.")
  void registry(DigestPrefix selector) {
    startup = new EditorInputs(startup.snapshot(), Optional.of(selector));
  }
}
