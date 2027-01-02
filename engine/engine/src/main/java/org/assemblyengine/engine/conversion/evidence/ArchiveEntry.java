package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// An original directory or a file with its exact byte count and digest.
public record ArchiveEntry(String path, long size, Optional<Fingerprint> fingerprint) {
  private static final Set<String> FIELDS = Set.of("path", "kind", "size", "fingerprint");

  /// Check all components before reading an input without following the last component.
  public static ArchiveEntry inspect(Path root, String path) throws IOException {
    checkPath(path);
    Path file = root;
    for (String name : path.split("/", -1)) {
      file = file.resolve(name);
      if (Files.isSymbolicLink(file)) throw new IOException("Symbolic link: " + path);
    }
    var info = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (info.isDirectory()) return new ArchiveEntry(path, 0, Optional.empty());
    checkFile(file, info);
    try (var input = LockedInput.open(file)) {
      return new ArchiveEntry(path, info.size(), Optional.of(Fingerprint.of(input)));
    }
  }

  /// A second hard link would let a change outside the tree alter a managed file.
  public static void checkFile(Path file, BasicFileAttributes info) throws IOException {
    if (!singleFile(file, info)) {
      throw new IOException("Expected a single regular file: " + file.getFileName());
    }
  }

  /// Distinguish an unsafe input from a failure to inspect the file's link count.
  public static boolean singleFile(Path file, BasicFileAttributes info) throws IOException {
    return info.isRegularFile()
        && (!file.getFileSystem().supportedFileAttributeViews().contains("unix")
            || Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS).equals(1));
  }

  /// The common representation of original inputs and journal inventories.
  public JsonValue json() {
    JsonValue digest =
        fingerprint.isPresent() ? new JsonString(fingerprint.orElseThrow().text()) : JsonNull.NULL;
    return new JsonObject(
        Map.of(
            "path",
            new JsonString(path),
            "kind",
            new JsonString(fingerprint.isPresent() ? "file" : "directory"),
            "size",
            JsonInteger.of(size),
            "fingerprint",
            digest));
  }

  /// Accept exactly the two kinds and their respective size and digest rules.
  public static ArchiveEntry parse(JsonValue value) throws IOException {
    if (!(value instanceof JsonObject object)
        || !object.members().keySet().equals(FIELDS)
        || !(object.members().get("path") instanceof JsonString path)
        || !(object.members().get("size") instanceof JsonInteger size)
        || !(object.members().get("kind") instanceof JsonString kind)) {
      throw new IOException("Invalid archive entry.");
    }
    JsonValue digest = object.members().get("fingerprint");
    if (kind.value().equals("directory") && digest == JsonNull.NULL && size.value() == 0) {
      return new ArchiveEntry(path.value(), 0, Optional.empty());
    }
    if (kind.value().equals("file") && digest instanceof JsonString text && size.value() >= 0) {
      return new ArchiveEntry(
          path.value(),
          size.value(),
          Optional.of(
              Fingerprint.parse(text.value())
                  .orElseThrow(() -> new IOException("Invalid archive fingerprint."))));
    }
    throw new IOException("Invalid archive kind, size or fingerprint.");
  }

  /// Require every parent directory explicitly, even when its children are all files.
  public static void validate(List<ArchiveEntry> entries) throws IOException {
    var directories = new LinkedHashSet<String>();
    var spellings = new LinkedHashSet<String>();
    String previous = "";
    for (ArchiveEntry entry : entries) {
      String path = entry.path();
      checkPath(path);
      if (CodePointOrder.INSTANCE.compare(previous, path) >= 0 || !spellings.add(fold(path))) {
        throw new IOException("Duplicate, aliased or unordered archive path: " + path);
      }
      int slash = path.lastIndexOf('/');
      if (slash >= 0 && !directories.contains(path.substring(0, slash))) {
        throw new IOException("Missing archive directory: " + path);
      }
      if (entry.fingerprint().isEmpty()) {
        if (entry.size() != 0) throw new IOException("Invalid directory size.");
        directories.add(path);
      }
      if (entry.size() < 0) throw new IOException("Negative archive size.");
      previous = path;
    }
  }

  /// Match the language's collision checks across case and composition variants.
  static String fold(String path) {
    return Normalizer.normalize(path, Normalizer.Form.NFD)
        .toLowerCase(Locale.ROOT)
        .toUpperCase(Locale.ROOT)
        .toLowerCase(Locale.ROOT);
  }

  /// Reject ambiguous paths before any resolution against a directory.
  public static void checkPath(String path) throws IOException {
    if (path.indexOf('\\') >= 0
        || path.indexOf(':') >= 0
        || path.chars().anyMatch(Character::isISOControl)) {
      throw new IOException("Unsafe archive path.");
    }
    for (String name : path.split("/", -1)) {
      if (name.isEmpty() || name.equals(".") || name.equals("..")) {
        throw new IOException("Unsafe archive path.");
      }
    }
    if (!Path.of(path).toString().replace(java.io.File.separatorChar, '/').equals(path)) {
      throw new IOException("Archive path cannot round-trip.");
    }
  }
}
