package org.assemblyengine.engine.plan.element;

import java.nio.ByteBuffer;
import java.util.Map;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.kit.Kit;

/// A plan's captured files, the payloads accepted by its preflight and the kits read from them. A
/// raw member may name the same path as a solved member: file hashes and raw reads always cover the
/// entire file.
public record ElementData(
    Map<String, byte[]> files, Map<String, byte[]> solvedPayloads, Map<String, Kit> kits) {
  /// Freezes the lookups for every lowerer, rule and report in this plan.
  public ElementData {
    files = Map.copyOf(files);
    solvedPayloads = Map.copyOf(solvedPayloads);
    kits = Map.copyOf(kits);
  }

  /// The data of a site that names no kit.
  public ElementData(Map<String, byte[]> files, Map<String, byte[]> solvedPayloads) {
    this(files, solvedPayloads, Map.of());
  }

  /// Files for elements without solved members or kits.
  public static ElementData raw(Map<String, byte[]> files) {
    return new ElementData(files, Map.of());
  }

  /// The same data with the kits the site names, by path relative to the site.
  public ElementData withKits(Map<String, Kit> read) {
    return new ElementData(files, solvedPayloads, read);
  }

  /// The kit read from a file that a kit member names.
  Kit kit(String path) {
    Kit kit = kits.get(path);
    if (kit == null) {
      throw new EngineFault("kit-is-read", path + " was not read before lowering");
    }
    return kit;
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
