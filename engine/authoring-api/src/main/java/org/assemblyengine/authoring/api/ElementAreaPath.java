package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.regex.Pattern;

/// A peer area with its full location within the declaring element.
///
/// @param area the area, whose member name is always the top-level name
/// @param memberPath the top-level member name or an indexed path such as `areas[0].box`, using the
///   original zero-based record index
public record ElementAreaPath(ElementArea area, String memberPath) {
  private static final Pattern FIELD = Pattern.compile("\\[(0|[1-9][0-9]*)\\]\\.[a-z][a-z0-9_]*");

  /// Checks that the path starts with the area's top-level member and is either that name alone or
  /// names a field in an indexed record.
  ///
  /// @throws NullPointerException when the area or path is null
  /// @throws IllegalArgumentException when the path is invalid, including an index with a leading
  ///   zero or one outside the nonnegative `int` range
  public ElementAreaPath {
    Objects.requireNonNull(area, "area");
    Objects.requireNonNull(memberPath, "memberPath");
    String member = area.member().text();
    if (!memberPath.equals(member)) validateFieldPath(member, memberPath);
  }

  /// An indexed field must belong to the declared top-level member and use an exact list index.
  private static void validateFieldPath(String member, String path) {
    if (!path.startsWith(member)) throw invalid(path);
    var field = FIELD.matcher(path).region(member.length(), path.length());
    if (!field.matches()) throw invalid(path);
    Integer.parseInt(path, field.start(1), field.end(1), 10);
  }

  private static IllegalArgumentException invalid(String path) {
    return new IllegalArgumentException("invalid peer area path: " + path);
  }
}
