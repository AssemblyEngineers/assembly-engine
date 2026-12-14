package org.assemblyengine.extension.api.lowering;

/// How firmly an `earth` part holds its cell against another element's.
public enum Firmness {
  /// Firm earth, which outranks air.
  FIRM,
  /// Yielding earth, which air outranks.
  YIELDING
}
