package org.assemblyengine.build.api;

import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/// The last published version of a module and the [ApiSurface] it was published with, as
/// `published-api.txt` holds them: a line with the version, then the surface.
record ApiRecord(Version version, List<String> surface) {
  private static final String VERSION = "version ";

  ApiRecord {
    surface = List.copyOf(surface);
  }

  /// Reads a record, and fails when the file does not start with a version.
  static ApiRecord read(Path file) throws IOException {
    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
    if (lines.isEmpty() || !lines.getFirst().startsWith(VERSION)) {
      throw new IOException(file + " does not start with the published version");
    }
    return new ApiRecord(
        Version.parse(lines.getFirst().substring(VERSION.length())),
        lines.subList(1, lines.size()));
  }

  /// Writes the record with the same bytes on every system.
  void write(Path file) throws IOException {
    Files.writeString(
        file, VERSION + version + "\n" + String.join("\n", surface) + "\n", StandardCharsets.UTF_8);
  }
}
