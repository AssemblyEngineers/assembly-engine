package org.assemblyengine.engine.editor;

import java.util.Optional;
import org.assemblyengine.engine.command.DigestPrefix;

/// The stored files an editor compile is asked to use. Either may be unselected, and an editor
/// compile then runs only the checks that do not need it.
///
/// @param snapshot the selector of the stored snapshot, when one is selected
/// @param registry the selector of the stored registry dump, when one is selected
public record EditorInputs(Optional<DigestPrefix> snapshot, Optional<DigestPrefix> registry) {
  /// No stored file is selected.
  public static final EditorInputs NONE = new EditorInputs(Optional.empty(), Optional.empty());
}
