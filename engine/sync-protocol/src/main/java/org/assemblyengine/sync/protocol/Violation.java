package org.assemblyengine.sync.protocol;

/// A rule of the sync protocol that a value breaks, with the JSON Pointer (RFC 6901) of the member
/// that breaks it.
///
/// A constructor throws it with a pointer relative to the value it builds, and the reader that
/// called the constructor places it under the value's own pointer. A violation thrown by the reader
/// itself is already placed. It is an [IllegalArgumentException] so that code building a wire model
/// by hand sees an ordinary refusal of a bad argument; the readers turn it into a [Parsed.Invalid].
final class Violation extends IllegalArgumentException {
  private static final long serialVersionUID = 1L;

  private final String pointer;
  private final String rule;
  private final Location location;

  /// Whether the pointer is relative or already placed in the document.
  private enum Location {
    RELATIVE,
    PLACED
  }

  /// A violation of a rule at a pointer, placed or relative.
  private Violation(String pointer, String rule, Location location) {
    super(rule);
    this.pointer = pointer;
    this.rule = rule;
    this.location = location;
  }

  /// A violation of a rule by the member at a pointer relative to the value being built.
  static Violation at(String pointer, String rule) {
    return new Violation(pointer, rule, Location.RELATIVE);
  }

  /// A violation at a pointer into the whole body, which no enclosing value moves.
  static Violation placed(String pointer, String rule) {
    return new Violation(pointer, rule, Location.PLACED);
  }

  /// This violation under the pointer of the value that was being built, unless it is placed.
  Violation under(String prefix) {
    return location == Location.PLACED
        ? this
        : new Violation(prefix + pointer, rule, Location.PLACED);
  }

  /// The rule the member breaks, as a predicate that follows "it": "must be a string".
  String rule() {
    return rule;
  }

  /// Where the rule is broken.
  String pointer() {
    return pointer;
  }

  /// A key or name as one pointer token, with `~` and `/` escaped (RFC 6901 section 3).
  static String token(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }
}
