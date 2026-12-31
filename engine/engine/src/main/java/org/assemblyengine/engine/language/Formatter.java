package org.assemblyengine.engine.language;

import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.syntax.Canonical;

/// Writes one file in canonical form, the entry for formatting a design file or a kit. Canonical
/// form reads no schema, so formatting loads no extension and needs no lock, and it reports no
/// finding about what the blocks mean, so a file with a problem of meaning still has a canonical
/// form.
public final class Formatter {
  private static final String KIT_SUFFIX = ".aekit";

  private Formatter() {}

  /// Whether a path names a kit, which has a canonical form of its own.
  public static boolean isKit(String path) {
    return path.endsWith(KIT_SUFFIX);
  }

  /// Formats the bytes of the file at a path relative to the site, in the form of a kit when the
  /// path names one. A design file that has any syntax finding, an integer out of range included,
  /// has no canonical form. A kit needs only the grammar, so one with a number out of range has
  /// one.
  public static Outcome<CanonicalText> format(String path, byte[] bytes) {
    if (isKit(path)) {
      return SourceReader.match(path, bytes)
          .map(parsed -> new CanonicalText(Canonical.ofKit(parsed.tree())));
    }

    return SourceReader.read(path, bytes)
        .map(parsed -> new CanonicalText(Canonical.of(parsed.tree())));
  }

  /// Keep the written qualifier in the model and canonical design text.
  public static Outcome<CanonicalText> formatDesign(String path, byte[] bytes) {
    return SourceReader.readDesign(path, bytes)
        .map(parsed -> new CanonicalText(Canonical.of(parsed.tree())));
  }

  /// The finding for a file that is not in canonical form, which `ae fmt --check` refuses on.
  public static Finding notCanonical(String path) {
    return new Finding.Plain(Code.NOT_CANONICAL, Cause.NOT_CANONICAL, new Place.WholeFile(path));
  }
}
