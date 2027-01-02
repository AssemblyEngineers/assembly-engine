package org.assemblyengine.engine.apply;

import java.nio.charset.StandardCharsets;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonString;

/// Paths as the tests write them into JSON text.
public final class JsonPaths {
  private JsonPaths() {}

  /// A path as it stands between the quotes of a JSON string. A Windows path holds backslashes,
  /// which JSON reads as the start of an escape, so a path written as it is makes the file no
  /// longer JSON.
  public static String inString(String path) {
    byte[] quoted = CanonicalJson.write(new JsonString(path));

    return new String(quoted, 1, quoted.length - 2, StandardCharsets.UTF_8);
  }
}
