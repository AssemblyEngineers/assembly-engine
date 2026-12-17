package org.assemblyengine.engine.plan.element;

import java.nio.ByteBuffer;
import java.util.Map;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.Member;

/// A plan's captured files and the payloads accepted by its preflight. A raw member may name the
/// same path as a solved member: file hashes and raw reads always cover the entire file.
public record ElementData(Map<String, byte[]> files, Map<String, byte[]> solvedPayloads) {
  /// Freezes both lookups for every lowerer, rule and report in this plan.
  public ElementData {
    files = Map.copyOf(files);
    solvedPayloads = Map.copyOf(solvedPayloads);
  }

  /// Files for elements without solved members.
  public static ElementData raw(Map<String, byte[]> files) {
    return new ElementData(files, Map.of());
  }

  /// Each caller gets its own cursor and cannot modify the captured bytes.
  ByteBuffer read(String path, Member.DataFileKind kind) {
    byte[] bytes = (kind == Member.DataFileKind.SOLVED ? solvedPayloads : files).get(path);
    if (bytes == null) {
      throw new EngineFault("data-file-is-read", path + " was not read before lowering");
    }
    return ByteBuffer.wrap(bytes).asReadOnlyBuffer();
  }
}
