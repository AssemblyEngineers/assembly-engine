package org.assemblyengine.engine.command;

import java.util.Optional;
import java.util.regex.Pattern;

/// How a command line names a stored file: the first digits of its digest, or all 64 of them, with
/// the `sha256:` of its content hash before them or without, so that a stored snapshot is named by
/// content hash or by an unambiguous prefix of it.
///
/// @param digits one to 64 lowercase hexadecimal digits
public record DigestPrefix(String digits) {
  private static final String PREFIX = "sha256:";
  private static final Pattern FORM = Pattern.compile("[0-9a-f]{1,64}");

  /// Refuses text that is not one to 64 lowercase hexadecimal digits.
  public DigestPrefix {
    if (!FORM.matcher(digits).matches()) {
      throw new IllegalArgumentException("a digest prefix is 1 to 64 lowercase hexadecimal digits");
    }
  }

  /// Reads what a command line gives, or nothing when it is not a digest prefix.
  public static Optional<DigestPrefix> parse(String text) {
    String digits = text.startsWith(PREFIX) ? text.substring(PREFIX.length()) : text;
    if (!FORM.matcher(digits).matches()) {
      return Optional.empty();
    }
    return Optional.of(new DigestPrefix(digits));
  }
}
