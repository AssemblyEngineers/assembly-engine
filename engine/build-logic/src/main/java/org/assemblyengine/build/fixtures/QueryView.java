package org.assemblyengine.build.fixtures;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;

/// The cells a stored snapshot or a manifest gives, as the gate's model reads them: the content of
/// a cell is the content its chunk gives it, and a cell in no chunk, in a chunk that is not `ok`,
/// or outside the height has none. It shares no code with the tool's `SnapshotView`.
final class QueryView {
  /// What a cell holds: a block, its properties in name order, and a block entity's payload or
  /// none.
  record Content(String block, TreeMap<String, String> properties, String payload) {
    String text() {
      var out = new StringBuilder(block);
      if (!properties.isEmpty()) {
        out.append('[');
        boolean first = true;
        for (Map.Entry<String, String> property : properties.entrySet()) {
          out.append(first ? "" : ",")
              .append(property.getKey())
              .append('=')
              .append(property.getValue());
          first = false;
        }
        out.append(']');
      }
      return payload == null ? out.toString() : out + " payload=" + payload;
    }

    Map<String, Object> json() {
      var out = new TreeMap<String, Object>();
      out.put("block", block);
      out.put("properties", new TreeMap<String, Object>(properties));
      if (payload != null) {
        out.put("payload", payload);
      }
      return out;
    }
  }

  // An `ok` chunk: its palette, and for each run its first cell and its palette index.
  private record Chunk(List<Content> palette, long[] starts, int[] indexes) {}

  private static final int CHUNK = 16;

  private final String dimension;
  private final long minY;
  private final long height;
  private final long tick;
  // The chunks by "cx,cz"; a chunk that is not `ok` maps to none.
  private final Map<String, Optional<Chunk>> chunks = new HashMap<>();

  /// A view with the dimension, the lowest y, the height and the tick, and the `chunks` members of
  /// the snapshots that hold its chunks.
  QueryView(String dimension, long minY, long height, long tick, List<JsonNode> chunkLists) {
    this.dimension = dimension;
    this.minY = minY;
    this.height = height;
    this.tick = tick;
    for (JsonNode list : chunkLists) {
      for (JsonNode chunk : list) {
        String key =
            chunk.path("chunk").get(0).asLong() + "," + chunk.path("chunk").get(1).asLong();
        chunks.put(
            key,
            chunk.path("status").asString().equals("ok")
                ? Optional.of(chunk(chunk))
                : Optional.empty());
      }
    }
  }

  private static Chunk chunk(JsonNode chunk) {
    var palette = new ArrayList<Content>();
    for (JsonNode entry : chunk.path("palette")) {
      var properties = new TreeMap<String, String>();
      entry
          .path("properties")
          .properties()
          .forEach(member -> properties.put(member.getKey(), member.getValue().asString()));
      palette.add(
          new Content(
              entry.path("block").asString(),
              properties,
              entry.has("payload") ? entry.path("payload").asString() : null));
    }

    JsonNode runs = chunk.path("runs");
    long[] starts = new long[runs.size() / 2];
    int[] indexes = new int[runs.size() / 2];
    long next = 0;
    for (int i = 0; i < starts.length; i++) {
      starts[i] = next;
      indexes[i] = runs.get(2 * i).asInt();
      next += runs.get(2 * i + 1).asLong();
    }
    return new Chunk(List.copyOf(palette), starts, indexes);
  }

  String dimension() {
    return dimension;
  }

  long tick() {
    return tick;
  }

  /// The lowest y of the view.
  long minY() {
    return minY;
  }

  /// The content of a cell, or none when the view gives it none.
  Optional<Content> at(long x, long y, long z) {
    if (y < minY || y > minY + height - 1) {
      return Optional.empty();
    }
    Optional<Chunk> chunk =
        chunks.getOrDefault(
            Math.floorDiv(x, CHUNK) + "," + Math.floorDiv(z, CHUNK), Optional.empty());
    if (chunk.isEmpty()) {
      return Optional.empty();
    }

    long cell = ((y - minY) * CHUNK + Math.floorMod(z, CHUNK)) * CHUNK + Math.floorMod(x, CHUNK);
    int found = Arrays.binarySearch(chunk.get().starts(), cell);
    int run = found >= 0 ? found : -found - 2;
    return Optional.of(chunk.get().palette().get(chunk.get().indexes()[run]));
  }

  /// Whether the view holds an `ok` chunk at this chunk coordinate.
  boolean hasChunk(long cx, long cz) {
    return chunks.getOrDefault(cx + "," + cz, Optional.empty()).isPresent();
  }

  /// Why a cell has no content: `below` or `above` the height, `not-ok` for a chunk that is not
  /// `ok`, or `no-chunk` for a cell in no chunk of the view.
  String why(long x, long y, long z) {
    if (y < minY) {
      return "below";
    }
    if (y > minY + height - 1) {
      return "above";
    }
    return chunks.containsKey(Math.floorDiv(x, CHUNK) + "," + Math.floorDiv(z, CHUNK))
        ? "not-ok"
        : "no-chunk";
  }

  /// The palette of the chunk that holds the column, or none when the view has no `ok` chunk there.
  List<Content> paletteOf(long x, long z) {
    return chunks
        .getOrDefault(Math.floorDiv(x, CHUNK) + "," + Math.floorDiv(z, CHUNK), Optional.empty())
        .map(Chunk::palette)
        .orElse(List.of());
  }

  /// A digest of everything the view gives, whichever tiles and palettes give it: two files have
  /// one view when their signatures are equal.
  String signature() {
    var text = new StringBuilder(dimension + "|" + minY + "|" + height);
    var keys = new ArrayList<>(chunks.keySet());
    keys.sort(
        Comparator.comparingLong(
                (String key) -> Long.parseLong(key.substring(key.indexOf(',') + 1)))
            .thenComparingLong(key -> Long.parseLong(key.substring(0, key.indexOf(',')))));
    for (String key : keys) {
      text.append('|').append(key).append(':');
      Optional<Chunk> chunk = chunks.get(key);
      if (chunk.isEmpty()) {
        text.append("unknown");
        continue;
      }
      String previous = null;
      long count = 0;
      for (int i = 0; i < chunk.get().starts().length; i++) {
        long end =
            i + 1 < chunk.get().starts().length
                ? chunk.get().starts()[i + 1]
                : (long) CHUNK * CHUNK * height;
        String content = chunk.get().palette().get(chunk.get().indexes()[i]).text();
        if (content.equals(previous)) {
          count += end - chunk.get().starts()[i];
        } else {
          if (previous != null) {
            text.append(previous).append('x').append(count).append(';');
          }
          previous = content;
          count = end - chunk.get().starts()[i];
        }
      }
      text.append(previous).append('x').append(count).append(';');
    }

    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(text.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
