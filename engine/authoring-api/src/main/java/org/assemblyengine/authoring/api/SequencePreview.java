package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/// The drawing for a draft sequence, independent of the session's current proposal.
///
/// @param overlay marks in drawing order
/// @param text an optional plain explanation, subject to the same rules as a [ToolInputRefused]
///   reason
/// @since 0.2.19
public record SequencePreview(List<OverlayMark> overlay, Optional<String> text) {
  /// Copies the marks and checks the explanation.
  ///
  /// @throws NullPointerException when an argument or mark is null
  /// @throws IllegalArgumentException when the explanation is empty, exceeds 200 code points,
  ///   contains a line break (carriage return or line feed) or contains an unpaired surrogate
  public SequencePreview {
    overlay = List.copyOf(overlay);
    Objects.requireNonNull(text).ifPresent(ToolInputRefused::checked);
  }
}
