package org.assemblyengine.engine.core;

import java.util.List;

/// The original value and the ordered sites that brought it to this instance.
public record SourceChain(SourceRange token, List<Origin> origins) {
  public SourceChain {
    origins = List.copyOf(origins);
  }
}
