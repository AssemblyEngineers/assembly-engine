package org.assemblyengine.engine.language;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;

/// Recognizes reserved directory names by their listed spelling, independently of the volume.
final class ReservedPaths {
  private ReservedPaths() {}

  /// Compares the ASCII letters of a boundary, without Unicode or locale folding.
  static boolean spelling(String name, String expected) {
    if (name.length() != expected.length()) return false;
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      if ((c >= 'A' && c <= 'Z' ? c + ('a' - 'A') : c) != expected.charAt(i)) return false;
    }
    return true;
  }

  /// Returns the required spelling of the first misnamed boundary, or the empty string.
  static String correction(String path, Path owner, Path site) {
    int slash = path.indexOf('/');
    String data = slash < 0 ? path : path.substring(0, slash);
    if (!data.equals("data")) return spelling(data, "data") ? "data" : "";
    if (slash < 0) return "";
    int end = path.indexOf('/', slash + 1);
    String child = path.substring(slash + 1, end < 0 ? path.length() : end);
    if (!child.equals("solved") && spelling(child, "solved")) return "data/solved";
    if (owner.equals(site) && !child.equals("stores") && spelling(child, "stores"))
      return "data/stores";
    return "";
  }

  /// Only an actual exact directory entry authorizes opening a conventional pathname.
  static boolean listed(Path parent, String name) throws IOException {
    if (!Files.exists(parent.resolve(name), LinkOption.NOFOLLOW_LINKS)) return false;
    try (var entries = Files.newDirectoryStream(parent)) {
      for (Path entry : entries) if (entry.getFileName().toString().equals(name)) return true;
    }
    return false;
  }

  /// Records variants themselves, never classifying or traversing what they contain.
  static void variants(Path parent, String prefix, List<String> names, List<SolvedFiles.Entry> out)
      throws IOException {
    try (var entries = Files.newDirectoryStream(parent)) {
      for (Path entry : entries) {
        String actual = entry.getFileName().toString();
        for (String name : names) {
          if (!actual.equals(name) && spelling(actual, name))
            out.add(new SolvedFiles.Entry(prefix + actual, false, prefix + name));
        }
      }
    }
  }
}
