package org.assemblyengine.engine.render.scene;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.DesignCells;

/// The canonical JSON of design cells: the runs as the array a design tile's key is made from, and
/// the file a design cells request writes, which holds the box that was asked for and the runs
/// inside it.
public final class DesignCellsFile {
  private DesignCellsFile() {}

  /// The bytes of the canonical JSON array of the runs.
  public static byte[] runs(DesignCells cells) {
    return CanonicalJson.write(array(cells));
  }

  /// The bytes of the file for the cells inside the region, which the cells are already cut to.
  public static byte[] file(DesignCells.Region region, DesignCells cells) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("region", box(region));
    members.put("runs", array(cells));

    return CanonicalJson.write(new JsonObject(members));
  }

  /// The runs as a JSON array, in their order.
  private static JsonValue array(DesignCells cells) {
    var runs = new ArrayList<JsonValue>();
    for (DesignCells.Run run : cells.runs()) {
      runs.add(object(run));
    }

    return new JsonArray(runs);
  }

  /// The region as a box of two corners.
  private static JsonValue box(DesignCells.Region region) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("max", position(region.maxX(), region.maxY(), region.maxZ()));
    members.put("min", position(region.minX(), region.minY(), region.minZ()));

    return new JsonObject(members);
  }

  private static JsonValue position(long x, long y, long z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }

  /// A run as the members its shape has.
  private static JsonValue object(DesignCells.Run run) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("length", new JsonInteger(run.length()));
    members.put("x", new JsonInteger(run.x()));
    members.put("y", new JsonInteger(run.y()));
    members.put("z", new JsonInteger(run.z()));

    switch (run) {
      case DesignCells.Owned owned -> {
        members.put("block", new JsonString(owned.block()));
        members.put("held", owned.held() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
        members.put("in_place", owned.inPlace() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
        members.put("owner", new JsonString(owned.owner()));
        members.put("properties", properties(owned.properties()));
        members.put("role", new JsonString(owned.role().name().toLowerCase(Locale.ROOT)));
      }
      case DesignCells.Conflict conflict -> {
        var names = new ArrayList<JsonValue>();
        conflict.elements().forEach(name -> names.add(new JsonString(name)));
        members.put("elements", new JsonArray(names));
        members.put("role", new JsonString("conflict"));
      }
    }

    return new JsonObject(members);
  }

  /// The value of each property of a block, by name.
  private static JsonValue properties(Map<String, String> properties) {
    var members = new LinkedHashMap<String, JsonValue>();
    properties.forEach((name, value) -> members.put(name, new JsonString(value)));

    return new JsonObject(members);
  }
}
