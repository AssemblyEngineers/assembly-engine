package org.assemblyengine.canonical.json;

/// A whole number in the range of a signed 64-bit integer, which a `long` holds exactly, so no
/// check is needed.
///
/// @param value the number
public record JsonInteger(long value) implements JsonValue {}
