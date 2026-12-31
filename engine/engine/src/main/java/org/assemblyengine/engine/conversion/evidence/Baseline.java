package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Record the complete authoritative target, including generated files but excluding the record
/// itself.
public final class Baseline {
  public static final String PATH = ".ae-world/conversion.json";

  private Baseline() {}

  /// Derive the expected bytes from the source inventory and declared projection.
  public static void publish(
      Projection projection, List<ArchiveEntry> original, ArchiveEntry archive, String world)
      throws IOException {
    projection.generate(PATH, json(world, entries(projection, original, archive)));
  }

  /// Include the generated baseline itself when verifying a staged or published tree.
  public static List<ArchiveEntry> entries(
      Projection projection, List<ArchiveEntry> original, ArchiveEntry archive) throws IOException {
    var target = new TreeMap<String, ArchiveEntry>(CodePointOrder.INSTANCE);
    for (String path : projection.directories()) {
      target.put(path, new ArchiveEntry(path, 0, Optional.empty()));
    }
    for (var entry : original) {
      String path = projection.moves().get(entry.path());
      if (path != null && entry.fingerprint().isPresent()) {
        add(target, new ArchiveEntry(path, entry.size(), entry.fingerprint()));
      }
    }
    for (var file : projection.generated().entrySet()) {
      byte[] bytes = file.getValue();
      add(
          target,
          new ArchiveEntry(file.getKey(), bytes.length, Optional.of(Fingerprint.of(bytes))));
    }
    add(target, archive);
    ArchiveEntry.validate(List.copyOf(target.values()));
    return List.copyOf(target.values());
  }

  private static void add(Map<String, ArchiveEntry> target, ArchiveEntry file) throws IOException {
    if (target.putIfAbsent(file.path(), file) != null) {
      throw new IOException("Competing destination: " + file.path());
    }
  }

  /// Directory spelling is part of undo evidence, even for empty directories.
  public static JsonObject json(String world, List<ArchiveEntry> entries) {
    var files = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    var directories = new ArrayList<JsonValue>();
    for (var entry : entries) {
      if (entry.path().equals(PATH)) continue;
      if (entry.fingerprint().isPresent()) {
        files.put(entry.path(), new JsonString(entry.fingerprint().orElseThrow().text()));
      } else {
        directories.add(new JsonString(entry.path()));
      }
    }
    return new JsonObject(
        Map.of(
            "format",
            new JsonInteger(2),
            "world",
            new JsonString(world),
            "files",
            new JsonObject(files),
            "directories",
            new JsonArray(directories)));
  }
}
