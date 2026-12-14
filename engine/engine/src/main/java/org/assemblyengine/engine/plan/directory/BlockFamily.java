package org.assemblyengine.engine.plan.directory;

import java.util.Collection;
import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;

/// The identity of a block in a registry dump: the fingerprints of its family's `states` and
/// `traits`. Two dumps register a block the same way exactly when it has the same identity in both;
/// the family's `mod` is no part of it.
///
/// @param states the states fingerprint, `sha256:` and 64 hexadecimal digits
/// @param traits the traits fingerprint, in the same form
public record BlockFamily(String states, String traits) {
  /// The identity that a registry dump gives each of the blocks it lists, by block id in code point
  /// order; a block it does not list has no entry. The bytes must already be a registry dump, as
  /// the `registry.json` of a plan the reader accepts and a `Registry` answer of the sync protocol
  /// are, so every member read here is there.
  public static SortedMap<String, BlockFamily> of(byte[] dump, Collection<String> blocks) {
    try {
      Tree listed =
          switch (CanonicalJson.read(dump)) {
            case ReadResult.Accepted accepted ->
                Tree.of(accepted.value(), Cause.UNKNOWN, "registry.json").member("blocks");
            case ReadResult.Refused refused ->
                throw new EngineFault("registry-dump-canonical", refused.reason());
          };

      var families = new TreeMap<String, BlockFamily>(CodePointOrder.INSTANCE);
      for (String block : blocks) {
        if (listed.has(block)) {
          Tree family = listed.member(block);
          families.put(
              block,
              new BlockFamily(
                  Fingerprint.of(family.member("states").value()).text(),
                  Fingerprint.of(family.member("traits").value()).text()));
        }
      }

      return Collections.unmodifiableSortedMap(families);
    } catch (Abort abort) {
      throw new EngineFault("registry-dump-schema", abort.refusal().reason());
    }
  }
}
