package org.assemblyengine.canonical.json;

/// What a reader of canonical JSON made of some bytes: the value they are the canonical bytes of,
/// or a refusal.
///
/// A refusal is a result, not an exception, because bytes that are not canonical are a problem in
/// the input and the caller decides which finding it raises.
public sealed interface ReadResult permits ReadResult.Accepted, ReadResult.Refused {
  /// The bytes are the canonical bytes of this value.
  ///
  /// @param value the value whose canonical bytes were read
  record Accepted(JsonValue value) implements ReadResult {}

  /// The bytes are not the canonical bytes of any value. A refusal names no stage of the reading
  /// that found it.
  ///
  /// @param reason what was wrong, for a person reading a finding; its wording can change
  record Refused(String reason) implements ReadResult {}
}
