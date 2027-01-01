package org.assemblyengine.engine.registry;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A version of a component as the index writes one: `MAJOR.MINOR.PATCH` in decimal, with no
/// leading zero and at most nine digits in each number. Versions compare as three numbers, major
/// first, so `1.10.0` is higher than `1.9.0`.
///
/// @param major the first number
/// @param minor the second number
/// @param patch the third number
public record ComponentVersion(long major, long minor, long patch)
    implements Comparable<ComponentVersion> {
  // At most nine digits, so each number is read without overflow.
  private static final Pattern FORM =
      Pattern.compile("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");

  /// Reads the text as a version, or gives nothing when it is not written as the index writes one.
  public static Optional<ComponentVersion> parse(String text) {
    Matcher matched = FORM.matcher(text);
    if (!matched.matches()) {
      return Optional.empty();
    }

    return Optional.of(
        new ComponentVersion(
            Long.parseLong(matched.group(1)),
            Long.parseLong(matched.group(2)),
            Long.parseLong(matched.group(3))));
  }

  @Override
  public String toString() {
    return major + "." + minor + "." + patch;
  }

  @Override
  public int compareTo(ComponentVersion other) {
    int byMajor = Long.compare(major, other.major);
    if (byMajor != 0) {
      return byMajor;
    }

    int byMinor = Long.compare(minor, other.minor);
    return byMinor != 0 ? byMinor : Long.compare(patch, other.patch);
  }
}
