package org.assemblyengine.authoring;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The authoring API's level, which the `api` of a part's `authoring` member is judged by. It moves
/// as the extension API's level does: an addition raises the patch, and removing or changing a
/// member raises the minor.
final class AuthoringLevel {
  static final long MAJOR = 0;
  static final long MINOR = 2;
  static final long PATCH = 23;
  static final long SOCKETS = 23;

  private static final Pattern LEVEL =
      Pattern.compile("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");

  private AuthoringLevel() {}

  /// The worker has already checked the major, minor and spelling before registration.
  static boolean supportsSockets(String level) {
    return Long.parseLong(level.substring(level.lastIndexOf('.') + 1)) >= SOCKETS;
  }

  /// Whether a part built against the level can run in this worker: the same major and minor, and a
  /// patch at most this one's, since a part built against an earlier patch names nothing a later
  /// patch removed.
  ///
  /// @param text the level as `component.json` writes it, which its schema has checked
  static boolean accepts(String text) {
    Matcher level = LEVEL.matcher(text);
    if (!level.matches()) {
      throw new IllegalArgumentException("not an API level: " + text);
    }
    return Long.parseLong(level.group(1)) == MAJOR
        && Long.parseLong(level.group(2)) == MINOR
        && Long.parseLong(level.group(3)) <= PATCH;
  }

  /// Why a part built against the level cannot run in this worker, or nothing when it can. It names
  /// both sides, since only the level tells a reader whether to update `ae` or the component.
  static Optional<String> refusal(String text) {
    if (accepts(text)) {
      return Optional.empty();
    }
    String minor = MAJOR + "." + MINOR + ".";
    return Optional.of(
        "It needs authoring API "
            + text
            + ", and this ae loads "
            + minor
            + "0 to "
            + minor
            + PATCH
            + ".");
  }
}
