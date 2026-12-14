package org.assemblyengine.engine.reader;

import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;

/// A reader's reason for refusing input before a caller selects a finding code and place.
///
/// @param cause the kind of problem the input has
/// @param reason the problem in plain words
/// @param file the file the problem is in, relative to the site, when the reader knows it
public record Refusal(Cause cause, String reason, Optional<String> file) {
  /// A refusal that does not know its file.
  public Refusal(Cause cause, String reason) {
    this(cause, reason, Optional.empty());
  }

  /// A refusal that says only its cause, in words.
  public Refusal(Cause cause) {
    this(cause, cause.text().replace('_', ' '));
  }

  /// The finding of a code whose message names the problem, placed at the file.
  public Finding finding(Code code) {
    return new Finding.Named(code, cause, new Place.WholeFile(file.orElseThrow()), reason);
  }
}
