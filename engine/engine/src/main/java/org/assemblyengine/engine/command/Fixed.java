package org.assemblyengine.engine.command;

import java.util.List;

/// A fix that applied the mechanical fixes of a site and wrote its files in canonical form.
///
/// @param files how many of the site's own files were read
/// @param rewritten the paths relative to the site that were written, in code point order
/// @param fixed how many fixes were applied
public record Fixed(int files, List<String> rewritten, int fixed) {
  /// Copies the paths.
  public Fixed {
    rewritten = List.copyOf(rewritten);
  }
}
