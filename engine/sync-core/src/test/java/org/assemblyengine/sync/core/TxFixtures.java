package org.assemblyengine.sync.core;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Blocks, cells, masks and requests that the transaction tests share: a world with stone, dirt,
/// grass that may be snowy, stairs with two properties, and a chest with a block entity.
final class TxFixtures {
  static final String WORLD = FakeGame.OVERWORLD;
  static final long FAR = 1_000_000;
  static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());

  private TxFixtures() {}

  /// The overworld from y 0 to 255.
  static Info.Dimension overworld() {
    return new Info.Dimension(WORLD, 0, 256);
  }

  /// A game whose overworld is 256 tall and whose chunks from -2 to 4 in x and z are full, so the
  /// chunks from -1 to 3 are `ok`.
  static FakeGame game() {
    return new FakeGame()
        .withDimensions(overworld())
        .full(WORLD, -2, -2, 4, 4)
        .registry(registry());
  }

  static Content grass(String snowy) {
    return new Content.Plain("minecraft:grass_block", Map.of("snowy", snowy));
  }

  static Content stairs(String facing, String half) {
    return new Content.Plain("minecraft:oak_stairs", Map.of("facing", facing, "half", half));
  }

  /// A half of a block two cells tall, `lower` or `upper`: tall grass.
  static Content tallGrass(String half) {
    return new Content.Plain("minecraft:tall_grass", Map.of("half", half));
  }

  /// A half of a block two cells tall, `lower` or `upper`: an oak door.
  static Content door(String half) {
    return new Content.Plain("minecraft:oak_door", Map.of("half", half));
  }

  /// A chest facing north with a payload.
  static Content chest(String payload) {
    return new Content.WithPayload("minecraft:chest", Map.of("facing", "north"), payload);
  }

  /// The registry of the blocks above.
  static Registry registry() {
    var blocks = new LinkedHashMap<String, Registry.Family>();
    blocks.put("minecraft:air", family(Map.of(), false));
    blocks.put("minecraft:stone", family(Map.of(), false));
    blocks.put("minecraft:dirt", family(Map.of(), false));
    blocks.put("minecraft:grass_block", family(Map.of("snowy", List.of("false", "true")), false));
    blocks.put(
        "minecraft:oak_stairs",
        family(
            Map.of(
                "facing", List.of("north", "east", "south", "west"),
                "half", List.of("bottom", "top")),
            false));
    blocks.put("minecraft:tall_grass", family(Map.of("half", List.of("lower", "upper")), false));
    blocks.put("minecraft:oak_door", family(Map.of("half", List.of("lower", "upper")), false));
    blocks.put(
        "minecraft:chest",
        family(Map.of("facing", List.of("north", "east", "south", "west")), true));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static Registry.Family family(Map<String, List<String>> properties, boolean entity) {
    var defaults = new LinkedHashMap<String, String>();
    properties.forEach((name, values) -> defaults.put(name, values.get(0)));
    return RegistryFixtures.family(
        new Registry.States(properties, defaults),
        entity ? RegistryFixtures.blockEntity() : RegistryFixtures.plain());
  }

  /// A cell that expects stone and writes the given content.
  static Cell over(long x, long y, long z, Content write) {
    return cell(x, y, z, STONE, write);
  }

  static Cell cell(long x, long y, long z, Content expect, Content write) {
    return new Cell(new Position(x, y, z), expect, write);
  }

  /// A mask that names game-owned properties.
  static Mask masking(String... properties) {
    return new Mask(List.of(properties), List.of(), List.of());
  }

  /// A request with units of cells, the key, and no masks, valid for a long time.
  static TransactionRequest request(String key, List<List<Cell>> units) {
    return request(key, Map.of(), units);
  }

  /// A request with units of cells, the key and masks, valid for a long time.
  static TransactionRequest request(String key, Map<String, Mask> masks, List<List<Cell>> units) {
    return new TransactionRequest(key, WORLD, FAR, masks, units);
  }

  /// The same request with another last tick.
  static TransactionRequest until(TransactionRequest request, long notAfterTick) {
    return new TransactionRequest(
        request.key(), request.dimension(), notAfterTick, request.masks(), request.units());
  }

  /// The fingerprint of a request's body as the client sends it.
  static String fingerprint(TransactionRequest request) {
    return Fingerprint.of(request.toBytes()).text();
  }

  /// What every state of an accepted request holds of its body.
  static TransactionState.Request recorded(TransactionRequest request) {
    return new TransactionState.Request.Recorded(fingerprint(request));
  }

  /// A world of stone for the cells of the given units: the game holds stone where a cell expects
  /// it.
  static FakeGame stoneUnder(FakeGame game, TransactionRequest request) {
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        game.cell(request.dimension(), cell.at().x(), cell.at().y(), cell.at().z(), cell.expect());
      }
    }
    return game;
  }

  /// `count` cells that each write dirt over stone, laid out in layers of 64 by 64 cells from the
  /// corner of chunk 0, and `first` is the index of the first of them. Cell `i` is at x `i % 64`, z
  /// `(i / 64) % 64` and y `1 + i / 4096`, so units made from different ranges never share a cell.
  static List<Cell> grid(int first, int count) {
    var cells = new ArrayList<Cell>();
    for (int i = first; i < first + count; i++) {
      cells.add(over(i % 64, 1 + i / 4096, (i / 64) % 64, DIRT));
    }
    return cells;
  }

  /// Many cells at once: a unit of the given size along x, from the position, each writing dirt.
  static List<Cell> row(long x, long y, long z, int size) {
    var cells = new ArrayList<Cell>();
    for (int i = 0; i < size; i++) {
      cells.add(over(x + i, y, z, DIRT));
    }
    return cells;
  }

  /// Builds a payload: a compound of entries by name, which a test fills with `intTag`, `text` and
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
