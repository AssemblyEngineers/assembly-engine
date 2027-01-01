package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// The 0.2.19 record used only when compiling the legacy tool.
public record Pick(Name name, List<Name> kinds, int min, int max) {
  public Pick {
    Objects.requireNonNull(name, "a pick needs a name");
    kinds = List.copyOf(kinds);
    Checks.kinds(kinds, "a pick");
    if (min < 0 || max > 64 || min > max) {
      throw new IllegalArgumentException("pick counts must be ordered within 0 to 64");
    }
  }
}
