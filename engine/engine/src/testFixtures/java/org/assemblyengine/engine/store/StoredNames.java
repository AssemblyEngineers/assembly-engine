package org.assemblyengine.engine.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.DigestPrefix;

/// Finds the stored files a test names in a directory of a site's store: only the files named by a
/// digest and `.json`, the names a selector can name. A snapshot store also holds its lock files,
/// and the order a directory lists its entries in differs between systems, so a test that took the
/// first entry would name a lock file on some.
public final class StoredNames {
  private static final Pattern NAME = Pattern.compile("[0-9a-f]{64}\\.json");
  private static final String EXTENSION = ".json";

  private StoredNames() {}

  /// The stored files of the directory, in code point order of their names.
  public static List<Path> files(Path directory) throws IOException {
    try (Stream<Path> entries = Files.list(directory)) {
      return entries
          .filter(entry -> NAME.matcher(entry.getFileName().toString()).matches())
          .sorted((a, b) -> CodePointOrder.INSTANCE.compare(name(a), name(b)))
          .toList();
    }
  }

  /// The first stored file of the directory in code point order.
  public static Path first(Path directory) throws IOException {
    return files(directory).getFirst();
  }

  /// The digest of the first stored file of the directory, as a selector of all its digits.
  public static DigestPrefix selector(Path directory) throws IOException {
    String name = name(first(directory));
    return new DigestPrefix(name.substring(0, name.length() - EXTENSION.length()));
  }

  private static String name(Path file) {
    return file.getFileName().toString();
  }
}
