package org.assemblyengine.engine.command;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.layout.WorldView;

/// The canonical result and display totals from the same inventory. The list of created paths alone
/// cannot distinguish a restored empty directory from a file.
///
/// @param refusal why the world could not be inspected at all, for a reader that must not get the
///   quotes of a design in the result, or empty for a complete preview
public record ConversionPreview(
    JsonObject result, int createdFiles, long stagingBytes, Optional<WorldView.Invalid> refusal) {}
