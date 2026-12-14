package org.assemblyengine.engine.plan.directory;

import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonValue;

/// A canonical plan file and the fingerprint of its exact bytes. The reader owns the bytes for the
/// duration of the read, including the registry checks that use the original dump.
final class PlanFile {
  private final String fingerprint;
  private final JsonValue value;
  private final byte[] bytes;

  PlanFile(byte[] bytes, JsonValue value) {
    this.bytes = bytes;
    this.value = value;
    this.fingerprint = Fingerprint.of(bytes).text();
  }

  String fingerprint() {
    return fingerprint;
  }

  JsonValue value() {
    return value;
  }

  byte[] bytes() {
    return bytes;
  }
}
