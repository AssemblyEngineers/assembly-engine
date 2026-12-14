package org.assemblyengine.engine.language;

import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.syntax.Canonical;

/// Writes one file in canonical form, the entry for formatting a design file. Canonical form reads
/// no schema, so formatting loads no extension and needs no lock, and it reports no finding about
/// what the blocks mean. Only a file with a syntax finding is refused, so a file with a problem of
/// meaning still has a canonical form.
public final class Formatter {
  private Formatter() {}

  /// Formats the bytes of the file at a path relative to the site. A file that has any syntax
  /// finding, an integer out of range included, has no canonical form.
  public static Outcome<CanonicalText> format(String path, byte[] bytes) {
    return SourceReader.read(path, bytes)
        .map(parsed -> new CanonicalText(Canonical.of(parsed.tree())));
  }

  /// The finding for a file that is not in canonical form, which `ae fmt --check` refuses on.
  public static Finding notCanonical(String path) {
    return new Finding.Plain(Code.NOT_CANONICAL, Cause.NOT_CANONICAL, new Place.WholeFile(path));
  }
}
