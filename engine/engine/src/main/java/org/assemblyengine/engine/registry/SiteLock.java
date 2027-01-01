package org.assemblyengine.engine.registry;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.store.RegistryFiles;

/// The lock of a site for a command that changes it: the lock as the registry reads it, and the
/// text of a lock the command writes. The registry stays the one reader of the lock.
public final class SiteLock {
  private static final String INDENT = "  ";

  private SiteLock() {}

  /// Whether a text is a component id: lowercase names joined by `.`.
  public static boolean isComponentId(String text) {
    return Forms.COMPONENT_ID.matcher(text).matches();
  }

  /// Whether a role is one of a component's: its name starts with the last segment of the id and
  /// `:`.
  public static boolean isRoleOf(String role, String id) {
    return role.startsWith(ComponentArchives.segment(id) + ":");
  }

  /// A lock the registry accepts, with the exact bytes it read.
  ///
  /// @param components each locked component id with the fingerprint of its jar
  /// @param libraries each locked library id with the fingerprint of the library
  /// @param bytes the bytes of `ae.lock`, empty when the site has none
  public record Present(
      SortedMap<String, Fingerprint> components,
      SortedMap<String, Fingerprint> libraries,
      Optional<byte[]> bytes) {}

  /// Reads the lock of a site, or refuses it with the finding the registry gives, placed at the
  /// lock. A site with no lock has an empty one.
  ///
  /// @throws EngineIoException when reading the file fails
  public static Outcome<Present> read(Path site) throws EngineIoException {
    return read(RegistryFiles.original(site));
  }

  /// Read just the world's declared component and library lock.
  public static Outcome<Present> read(WorldView layout) throws EngineIoException {
    return read(RegistryFiles.of(layout));
  }

  /// Attribute a refusal to the authoritative lock.
  private static Outcome<Present> read(RegistryFiles files) throws EngineIoException {
    Lock.Inspection inspection = Lock.inspect(files);
    return switch (inspection.result()) {
      case Reading.Accepted<Lock> accepted ->
          new Outcome.Done<>(
              new Present(
                  accepted.value().components(), accepted.value().libraries(), inspection.bytes()));
      case Reading.Refused<Lock> refused ->
          new Outcome.Refused<>(
              List.of(
                  new Finding.Plain(
                      Code.LOCK_FILE,
                      refused.refusal().cause(),
                      new Place.WholeFile(files.lock()))));
    };
  }

  /// The text of a lock: `components` and then `libraries`, each an object whose members are in the
  /// order of the map it is given, one to a line, indented by two spaces for each level, with `{}`
  /// for an object with no member, and a line feed at the end. A map ordered by code point of the
  /// id gives the order a lock is written in.
  public static byte[] text(
      SortedMap<String, Fingerprint> components, SortedMap<String, Fingerprint> libraries) {
    String text =
        "{\n"
            + INDENT
            + "\"components\": "
            + members(components)
            + ",\n"
            + INDENT
            + "\"libraries\": "
            + members(libraries)
            + "\n}\n";
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// An object of ids and fingerprints, one member to a line.
  private static String members(SortedMap<String, Fingerprint> locked) {
    if (locked.isEmpty()) {
      return "{}";
    }

    var lines = new StringBuilder("{\n");
    String separator = "";
    for (Map.Entry<String, Fingerprint> entry : locked.entrySet()) {
      lines
          .append(separator)
          .append(INDENT.repeat(2))
          .append(quoted(entry.getKey()))
          .append(": ")
          .append(quoted(entry.getValue().text()));
      separator = ",\n";
    }
    return lines.append("\n").append(INDENT).append("}").toString();
  }

  private static String quoted(String text) {
    return new String(CanonicalJson.write(new JsonString(text)), StandardCharsets.UTF_8);
  }
}
