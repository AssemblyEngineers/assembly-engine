package org.assemblyengine.sync.protocol;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/// What a cell holds: a block state and, for a block entity, its payload.
///
/// Whether `properties` holds every property of the block and `payload` is present exactly when the
/// block has a block entity depends on the registry, which a content does not carry, so the mod
/// checks it and a content does not.
public sealed interface Content permits Content.Plain, Content.WithPayload {
  /// The block's resource location.
  String block();

  /// The value of each property the content names, by property name, in key order.
  Map<String, String> properties();

  /// The block entity's data as base64, when the content has a payload.
  Optional<String> optionalPayload();

  /// A content of a block with no block entity.
  ///
  /// @param block the block's resource location
  /// @param properties the value of each property, by name
  record Plain(String block, Map<String, String> properties) implements Content {
    /// Refuses a block or a property that is not well formed.
    public Plain {
      Rules.resourceId(block, "/block");
      properties =
          Collections.unmodifiableMap(new TreeMap<>(Rules.properties(properties, "/properties")));
    }

    @Override
    public Optional<String> optionalPayload() {
      return Optional.empty();
    }
  }

  /// A content of a block with a block entity.
  ///
  /// @param block the block's resource location
  /// @param properties the value of each property, by name
  /// @param payload the block entity's data in base64
  record WithPayload(String block, Map<String, String> properties, String payload)
      implements Content {
    /// Refuses a block, a property or a payload that is not well formed.
    public WithPayload {
      Rules.resourceId(block, "/block");
      properties =
          Collections.unmodifiableMap(new TreeMap<>(Rules.properties(properties, "/properties")));
      Rules.payload(payload, "/payload");
    }

    @Override
    public Optional<String> optionalPayload() {
      return Optional.of(payload);
    }
  }
}
