package org.assemblyengine.engine.registry;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.language.Language;
import org.assemblyengine.engine.reader.Reading;

/// The library a component's jar carries, when it has an entry under `META-INF/assembly/library/`
/// that is not a directory. Its files are those of these entries with a path a library may hold,
/// each at the rest of its name, so it has no file when every path breaks the rule. A path is made
/// of runs of lowercase letters, digits, `_` and `-` joined by `.` and `/`, one of each at a time,
/// is at most 200 characters and is no directory of another, so the paths name different files on a
/// file system that ignores case and none leaves the library's directory.
public final class CarriedLibrary {
  private static final String PREFIX = "META-INF/assembly/library/";
  // Below the 255 bytes common file systems allow one name, so no name in a path is too long.
  private static final int PATH_LIMIT = 200;
  private static final Pattern SEPARATOR = Pattern.compile("[./]");
  private static final Pattern RUN = Pattern.compile("[a-z0-9_-]+");

  private final SortedMap<String, byte[]> files;
  private final Fingerprint fingerprint;

  /// Takes ownership of the bytes, which nothing changes afterwards.
  private CarriedLibrary(SortedMap<String, byte[]> files) {
    this.files = Collections.unmodifiableSortedMap(files);

    var digests = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    files.forEach((path, bytes) -> digests.put(path, Fingerprint.of(bytes)));
    this.fingerprint = Library.fingerprint(digests);
  }

  /// The library of a jar, or nothing when it carries none or does not read as a zip file. The jar
  /// is read only through the steps that make it a zip file, as [JarDeclaration] reads it, so what
  /// else is wrong with it is left to the registry's check.
  public static Optional<CarriedLibrary> of(byte[] jar) {
    if (!(Zip.steps(jar) instanceof Reading.Accepted<Zip.Entries> entries)) {
      return Optional.empty();
    }

    var data = entries.value().data();
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    paths(data.keySet()).forEach(path -> files.put(path, data.get(PREFIX + path)));
    boolean carries =
        data.keySet().stream().anyMatch(name -> name.startsWith(PREFIX) && !name.endsWith("/"));
    return carries ? Optional.of(new CarriedLibrary(files)) : Optional.empty();
  }

  /// The paths of the library files among the names of a jar's entries.
  private static SortedSet<String> paths(Collection<String> names) {
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (String name : names) {
      if (name.startsWith(PREFIX) && isPath(name.substring(PREFIX.length()))) {
        paths.add(name.substring(PREFIX.length()));
      }
    }

    // A path that is a directory of another cannot be a file beside it.
    paths.removeIf(path -> {
      String below = paths.ceiling(path + "/");
      return below != null && below.startsWith(path + "/");
    });
    return paths;
  }

  /// The names of the entries among these that are library files.
  static SortedSet<String> entries(Collection<String> names) {
    var entries = new TreeSet<String>(CodePointOrder.INSTANCE);
    paths(names).forEach(path -> entries.add(PREFIX + path));
    return entries;
  }

  /// Check the same files that would be installed, using the already captured entry bytes.
  static Language.LibrarySyntax syntax(Map<String, byte[]> data) {
    var result = Language.LibrarySyntax.ORDINARY;
    for (String path : paths(data.keySet())) {
      var file = Language.librarySyntax(path, Objects.requireNonNull(data.get(PREFIX + path)));
      if (file == Language.LibrarySyntax.NAMED_ROWS) return file;
      if (file == Language.LibrarySyntax.TEMPLATES) result = file;
    }
    return result;
  }

  /// Matched run by run, since a pattern with a repeated group recurses once for each repetition
  /// and a jar chooses how long its names are. An empty run is a leading, trailing or doubled
  /// separator, and a directory entry ends with one.
  private static boolean isPath(String path) {
    if (path.length() > PATH_LIMIT) {
      return false;
    }
    for (String run : SEPARATOR.split(path, -1)) {
      if (!RUN.matcher(run).matches()) {
        return false;
      }
    }
    return true;
  }

  /// The fingerprint the registry gives a directory that holds these files.
  public Fingerprint fingerprint() {
    return fingerprint;
  }

  /// The bytes of each file by its path, in code point order, which the caller must not change.
  public SortedMap<String, byte[]> files() {
    return files;
  }
}
