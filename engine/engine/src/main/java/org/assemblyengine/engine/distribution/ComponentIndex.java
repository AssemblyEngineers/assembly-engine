package org.assemblyengine.engine.distribution;

import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.registry.ComponentVersion;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.schema.Tree;

/// The component index a host serves: each component by id, with each version it offers and the
/// fingerprint and length of that version's jar. The index does not repeat what a jar says, so a
/// component's requirements are read from its `component.json`.
///
/// @param components each component id with its versions
record ComponentIndex(NavigableMap<String, NavigableMap<ComponentVersion, Listed>> components) {
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final int SMALLEST_JAR = 22;
  // Twice the bound on the entries of a jar, which leaves room for the zip structure around them.
  private static final long LARGEST_JAR = 134_217_728L;

  /// A version of a component: where its jar is and what it must be.
  ///
  /// @param fingerprint the fingerprint of the jar's bytes
  /// @param size the length of the jar in bytes
  record Listed(Fingerprint fingerprint, int size) {}

  /// Reads the bytes of an index that a trusted key signed, or gives the cause that refuses them: a
  /// file that is no JSON value, or a value that is not the shape of an index.
  static Reading<ComponentIndex> read(byte[] bytes) {
    return switch (CanonicalJson.readValue(bytes)) {
      case ReadResult.Refused _ ->
          new Reading.Refused<>(new Refusal(Cause.NOT_A_VALUE, "the index is not a value"));
      case ReadResult.Accepted accepted ->
          shaped(Tree.of(accepted.value(), Cause.INVALID_MEMBERS, "index.json"));
    };
  }

  /// The versions of a component, or nothing when the index does not list it.
  Optional<NavigableMap<ComponentVersion, Listed>> versions(String id) {
    return Optional.ofNullable(components.get(id));
  }

  /// Checks the value against the shape of an index.
  private static Reading<ComponentIndex> shaped(Tree root) {
    try {
      root.object(List.of("format", "components"), List.of());
      if (root.member("format").integer() != 1) {
        throw root.member("format").mismatch("must be 1");
      }

      var components =
          new TreeMap<String, NavigableMap<ComponentVersion, Listed>>(CodePointOrder.INSTANCE);
      for (Map.Entry<String, Tree> component : root.member("components").entries().entrySet()) {
        if (!Forms.COMPONENT_ID.matcher(component.getKey()).matches()) {
          throw component.getValue().mismatch("must be listed under a component id");
        }
        components.put(component.getKey(), versions(component.getValue()));
      }
      return new Reading.Accepted<>(new ComponentIndex(components));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// The versions one component lists, each with the jar it names.
  private static NavigableMap<ComponentVersion, Listed> versions(Tree listed) {
    Map<String, Tree> entries = listed.entries();
    if (entries.isEmpty()) {
      throw listed.mismatch("must list at least one version");
    }

    var versions = new TreeMap<ComponentVersion, Listed>();
    for (Map.Entry<String, Tree> entry : entries.entrySet()) {
      ComponentVersion version =
          ComponentVersion.parse(entry.getKey())
              .orElseThrow(() -> entry.getValue().mismatch("must be listed under a version"));
      Tree jar = entry.getValue().object(List.of("fingerprint", "size"), List.of());
      var fingerprint =
          new Fingerprint(jar.member("fingerprint").string(FINGERPRINT, "must be a fingerprint"));
      int size = (int) jar.member("size").integerBetween(SMALLEST_JAR, LARGEST_JAR);
      versions.put(version, new Listed(fingerprint, size));
    }
    return versions;
  }
}
