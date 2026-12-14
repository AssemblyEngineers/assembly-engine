package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// A named exact numeric interval supplied by the client.
public record ToolRange(Name name) {
  /// Rejects an absent name.
  public ToolRange {
    Objects.requireNonNull(name, "a numeric range needs a name");
  }
}
