package org.assemblyengine.engine.schema;

import java.util.regex.Pattern;

/// The written forms that more than one reader checks, neither of which bounds its length.
///
/// Every repeat of a group here is possessive. Java's matcher recurses once for each repeat of a
/// group that it may have to take back, so a long enough id or path would overflow the stack. What
/// follows a part is never a character the part takes, so taking a repeat back could not find a
/// match, and the same texts are accepted without it.
public final class Forms {
  /// A component id or a library id: lowercase `Name`s joined by `.`.
  public static final Pattern COMPONENT_ID =
      Pattern.compile("[a-z][a-z0-9_]*+(?:\\.[a-z][a-z0-9_]*+)*+");

  /// The path of a data file below `data/`: segments joined by `/`, each a `Name` and optionally a
  /// `.` and an extension, so no segment is `.` or `..` and none is hidden.
  public static final Pattern DATA_PATH =
      Pattern.compile(
          "[a-z][a-z0-9_]*+(?:\\.[a-z0-9_]++)?+(?:/[a-z][a-z0-9_]*+(?:\\.[a-z0-9_]++)?+)*+");

  private Forms() {}
}
