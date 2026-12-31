package org.assemblyengine.engine.language;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Creation and conversion spell the same checked header values identically.
public final class HeaderWriter {
  private HeaderWriter() {}

  /// New headers use the language formatter. Conversion can also verify the exact source bytes.
  public static byte[] canonical(String path, byte[] source) throws IOException {
    if (Formatter.format(path, source) instanceof Outcome.Done(var canonical)) {
      return canonical.bytes();
    }
    throw new IOException("Cannot format generated header: " + path);
  }

  /// Preserve the declared component order and omit an empty list.
  public static byte[] world(String name, List<String> components) {
    String uses =
        components.isEmpty()
            ? ""
            : "  uses = "
                + new String(
                    CanonicalJson.write(
                        new JsonArray(
                            components.stream().<JsonValue>map(JsonString::new).toList())),
                    StandardCharsets.UTF_8)
                + "\n";
    return ("world " + name + " {\n  format = 2\n  language = 1\n" + uses + "}\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  /// Keep the inclusive coordinates in the sole assembly.
  public static byte[] assembly(String name, String dimension, Box bounds) {
    return ("assembly "
            + name
            + " {\n  dimension = \""
            + dimension
            + "\"\n  bounds = {\n    min = "
            + position(bounds.min())
            + "\n    max = "
            + position(bounds.max())
            + "\n  }\n}\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static String position(Position at) {
    return "[" + at.x() + ", " + at.y() + ", " + at.z() + "]";
  }
}
