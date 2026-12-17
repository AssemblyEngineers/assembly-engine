package org.assemblyengine.engine.command;

import java.util.List;

/// A formatting that wrote its files, or found them all canonical in check mode.
public record Formatted(int files, List<String> rewritten) {
  /// Copies the paths relative to the site.
  public Formatted {
    rewritten = List.copyOf(rewritten);
  }
}
