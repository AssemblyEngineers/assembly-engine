package org.assemblyengine.cli;

import java.util.Comparator;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The number of a release of `ae`, ordered from the oldest to the newest. Only text in the one
/// form is read as a number, so a number can be printed and written into an address as it is.
record ReleaseNumber(int major, int minor, int patch) implements Comparable<ReleaseNumber> {
  private static final String PART = "(0|[1-9][0-9]{0,5})";
  private static final Pattern FORM = Pattern.compile(PART + "\\." + PART + "\\." + PART);

  private static final Comparator<ReleaseNumber> ORDER =
      Comparator.comparingInt(ReleaseNumber::major)
          .thenComparingInt(ReleaseNumber::minor)
          .thenComparingInt(ReleaseNumber::patch);

  /// The number the text writes, or empty when the text is anything else.
  static Optional<ReleaseNumber> parse(String text) {
    Matcher matched = FORM.matcher(text);
    if (!matched.matches()) return Optional.empty();
    return Optional.of(
        new ReleaseNumber(
            Integer.parseInt(matched.group(1)),
            Integer.parseInt(matched.group(2)),
            Integer.parseInt(matched.group(3))));
  }

  boolean newerThan(ReleaseNumber other) {
    return compareTo(other) > 0;
  }

  @Override
  public int compareTo(ReleaseNumber other) {
    return ORDER.compare(this, other);
  }

  @Override
  public String toString() {
    return major + "." + minor + "." + patch;
  }
}
