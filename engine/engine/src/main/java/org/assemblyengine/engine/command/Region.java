package org.assemblyengine.engine.command;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A region of chunks that `ae fetch snapshot --region` names: the first chunk, and how many chunks
/// the region spans toward positive x and z. Every chunk of a region has both coordinates within
/// the range a world has.
///
/// @param cx the chunk x of the first chunk
/// @param cz the chunk z of the first chunk
/// @param countX the count of chunks toward positive x, at least 1
/// @param countZ the count of chunks toward positive z, at least 1
public record Region(int cx, int cz, int countX, int countZ) {
  /// The largest chunk coordinate, in either direction.
  public static final int LIMIT = 1_875_000;

  // Four whole numbers in decimal digits: no plus sign, no leading zero, and a minus sign on the
  // first two only, never on zero. The digits are bounded so that the longest value fits an int.
  private static final Pattern FORM =
      Pattern.compile(
          "(0|-?[1-9][0-9]{0,6}),(0|-?[1-9][0-9]{0,6}),([1-9][0-9]{0,6}),([1-9][0-9]{0,6})");

  /// Reads the value of `--region`, or gives nothing when it is outside the form or a chunk of the
  /// region is outside the range.
  public static Optional<Region> read(String text) {
    Matcher matched = FORM.matcher(text);
    if (!matched.matches()) {
      return Optional.empty();
    }

    var region =
        new Region(
            Integer.parseInt(matched.group(1)),
            Integer.parseInt(matched.group(2)),
            Integer.parseInt(matched.group(3)),
            Integer.parseInt(matched.group(4)));

    return region.inRange() ? Optional.of(region) : Optional.empty();
  }

  /// The last chunk x of the region.
  public long lastX() {
    return (long) cx + countX - 1;
  }

  /// The last chunk z of the region.
  public long lastZ() {
    return (long) cz + countZ - 1;
  }

  private boolean inRange() {
    return cx >= -LIMIT && cz >= -LIMIT && lastX() <= LIMIT && lastZ() <= LIMIT;
  }
}
