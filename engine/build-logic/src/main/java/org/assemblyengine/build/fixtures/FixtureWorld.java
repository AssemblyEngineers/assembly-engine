package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.regex.Pattern;

/// The historical transcripts describe one site. Stage its independent world and assembly headers
/// once, preserving the design and data bytes and the selected stored inputs.
public final class FixtureWorld {
  private static final Pattern HEADER = Pattern.compile("site (\\w+) \\{");
  private static final Pattern USES = Pattern.compile("(?m)^  uses = .*\\n");
  private static final Pattern LANGUAGE = Pattern.compile("(?m)^  language = 1\\n");
  // Only the catalog's element findings carry a qualified name. Extension reports and member
  // names are opaque even when their spelling happens to begin with the assembly name.
  static final Set<String> ELEMENT_CODES =
      Set.of(
          "AE3003", "AE3004", "AE3005", "AE3006", "AE4090", "AE4091", "AE4160", "AE4161", "AE4162",
          "AE4170", "AE4171", "AE4172", "AE4173", "AE4174", "AE4175", "AE5001", "AE5004", "AE5007",
          "AE5008", "AE5009", "AE5270", "AE5470");

  private FixtureWorld() {}

  /// Only the fixture's component declarations belong to the world. Its dimension and bounds belong
  /// to the assembly, with their original spelling and line endings.
  public static String stage(Path root) throws IOException {
    Path original = root.resolve("site.ae");
    String source = Files.readString(original);
    var header = HEADER.matcher(source);
    if (!header.lookingAt()) throw new IOException("Expected a fixture site header");
    String name = header.group(1);
    var uses = USES.matcher(source);
    String declarations = uses.find() ? uses.group() : "";
    String assembly = LANGUAGE.matcher(uses.replaceFirst("")).replaceFirst("");
    assembly = HEADER.matcher(assembly).replaceFirst("assembly bay {");
    Path directory = Files.createDirectory(root.resolve("bay"));
    Path store = Files.createDirectories(root.resolve(".ae-world"));
    try (var entries = Files.list(root)) {
      for (Path entry : entries.toList()) {
        String file = entry.getFileName().toString();
        if (file.equals(".ae")) {
          try (var inputs = Files.list(entry)) {
            for (Path input : inputs.toList())
              Files.move(input, store.resolve(input.getFileName()));
          }
          Files.delete(entry);
        } else if (file.equals("ae.lock")) {
          Files.move(entry, root.resolve("world.lock"));
        } else if (!entry.equals(original) && !entry.equals(directory) && !entry.equals(store)) {
          Files.move(entry, directory.resolve(file));
        }
      }
    }
    Files.delete(original);
    Files.writeString(
        root.resolve("world.ae"),
        "world " + name + " {\n  format = 2\n  language = 1\n" + declarations + "}\n");
    Files.writeString(directory.resolve("assembly.ae"), assembly);
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"" + name + "\"}");
    return name;
  }

  /// Map only paths carried by the protocol. Text inside a design keeps its local spelling.
  static String visible(String path) {
    if (path.equals("ae.lock")) return "world.lock";
    if (path.equals("site.ae")) return "world.ae";
    if (path.startsWith(".ae/")) return ".ae-world/" + path.substring(4);
    return "bay/" + path;
  }

  static String original(String path) {
    if (path.equals("world.lock")) return "ae.lock";
    if (path.equals("world.ae")) return "site.ae";
    if (path.startsWith(".ae-world/")) return ".ae/" + path.substring(10);
    return path.startsWith("bay/") ? path.substring(4) : path;
  }

  static String localElement(String identity) throws IOException {
    if (!identity.matches("bay\\.[a-z][a-z0-9_]*")) {
      throw new IOException("Expected a qualified element of bay: " + identity);
    }
    return identity.substring("bay.".length());
  }

  static String originalPlace(String path) throws IOException {
    String local = original(path);
    if (local.isEmpty()
        || !visible(local).equals(path)
        || Path.of(path).isAbsolute()
        || !Path.of(path).normalize().toString().equals(path)) {
      throw new IOException("Expected a visible world path: " + path);
    }
    return local;
  }
}
