package org.assemblyengine.sync.protocol;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;

/// Contents, masks and payloads that the equality and payload tests share: stone, dirt, grass that
/// may be snowy, and stairs with two properties.
final class EqualityFixtures {
  static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());

  private EqualityFixtures() {}

  static Content grass(String snowy) {
    return new Content.Plain("minecraft:grass_block", Map.of("snowy", snowy));
  }

  static Content stairs(String facing, String half) {
    return new Content.Plain("minecraft:oak_stairs", Map.of("facing", facing, "half", half));
  }

  /// A mask that names game-owned properties.
  static Mask masking(String... properties) {
    return new Mask(List.of(properties), List.of(), List.of());
  }

  /// Builds a payload: a compound of entries by name, which a test fills with `number`, `text` and
  /// `compound`.
  static final class Payload {
    private final SortedMap<String, Nbt.Tag> entries = new TreeMap<>(CodePointOrder.INSTANCE);

    Payload number(String name, int value) {
      entries.put(name, new Nbt.Raw(3, text(ByteBuffer.allocate(4).putInt(value).array())));
      return this;
    }

    Payload text(String name, String value) {
      byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
      byte[] length = ByteBuffer.allocate(2).putShort((short) bytes.length).array();
      entries.put(name, new Nbt.Raw(8, text(length) + text(bytes)));
      return this;
    }

    Payload compound(String name, Payload inner) {
      entries.put(name, inner.tree());
      return this;
    }

    Nbt.Compound tree() {
      return new Nbt.Compound(entries);
    }

    /// The payload as the wire holds it.
    String build() {
      return Nbt.encode(tree());
    }

    private static String text(byte[] bytes) {
      return new String(bytes, StandardCharsets.ISO_8859_1);
    }
  }
}
