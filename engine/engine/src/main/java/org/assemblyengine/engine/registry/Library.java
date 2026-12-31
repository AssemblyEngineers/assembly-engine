package org.assemblyengine.engine.registry;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.StringJoiner;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.DataFingerprints;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.RegistryFiles;

/// A locked library's directory, checked in the step of the component load that precedes any class
/// loading and stopping at the first rule it breaks. The rules, in the order they are checked: the
/// directory exists, holds only regular files, has the fingerprint the lock names, holds a
/// `library.json`, which is valid and lists only locked components. A library that a jar carries
/// and that is not stored yet keeps the same rules over the bytes in the jar, apart from the two
/// that only a directory can break.
final class Library {
  private static final String LIBRARY_FILE = "library.json";
  private static final String USES = "uses";

  private Library() {}

  /// The library keeps every rule of a library.
  ///
  /// @param uses the ids its `library.json` lists in `uses`, in its order
  record Kept(
      List<String> uses, SortedMap<String, Fingerprint> manifest, EditorResult.Source descriptor) {
    Kept {
      uses = List.copyOf(uses);
      manifest = Collections.unmodifiableSortedMap(new TreeMap<>(manifest));
    }
  }

  /// Checks a locked library, stopping at the first rule it breaks.
  ///
  /// @param locked the ids of the components the lock locks, which its `uses` may list
  /// @throws EngineIoException when reading the directory fails
  static Reading<Kept> check(Path site, Fingerprint fingerprint, Set<String> locked)
      throws EngineIoException {
    return check(RegistryFiles.original(site), fingerprint, locked, Files::readAllBytes);
  }

  /// Check the selected library without consulting any other directory.
  static Reading<Kept> check(RegistryFiles files, Fingerprint fingerprint, Set<String> locked)
      throws EngineIoException {
    return check(files, fingerprint, locked, Files::readAllBytes);
  }

  /// Reads the descriptor after the directory manifest was checked.
  @FunctionalInterface
  interface DescriptorReader {
    /// Reads the descriptor bytes.
    byte[] read(Path path) throws IOException;
  }

  /// Checks a library using the supplied descriptor read.
  static Reading<Kept> check(
      Path site, Fingerprint fingerprint, Set<String> locked, DescriptorReader reader)
      throws EngineIoException {
    return check(RegistryFiles.original(site), fingerprint, locked, reader);
  }

  /// Read and verify the descriptor using the same selected root as its inventory.
  private static Reading<Kept> check(
      RegistryFiles files, Fingerprint fingerprint, Set<String> locked, DescriptorReader reader)
      throws EngineIoException {
    try {
      Kept kept = checked(files, fingerprint, reader);
      requireLocked(kept.uses(), locked);
      return new Reading.Accepted<>(kept);
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// The ids a library uses, whether or not the lock names them, or nothing when the library breaks
  /// another rule.
  ///
  /// @throws EngineIoException when reading the directory fails
  static Optional<List<String>> uses(RegistryFiles files, Fingerprint fingerprint)
      throws EngineIoException {
    try {
      return Optional.of(checked(files, fingerprint, Files::readAllBytes).uses());
    } catch (Abort _) {
      return Optional.empty();
    }
  }

  /// Checks a locked library that a jar carries. Whatever is at its place is the author's and is
  /// judged as a load judges it, whatever the jar holds: a directory by its files, and a file or a
  /// link to no directory as a missing library, since nothing can be stored over it. Only a place
  /// with nothing at it is judged from the carried files.
  ///
  /// @throws EngineIoException when reading the directory fails
  static Reading<Kept> check(
      RegistryFiles files, Fingerprint fingerprint, Set<String> locked, CarriedLibrary carried)
      throws EngineIoException {
    // Without following the link, so that a link to nothing is something at the place.
    if (Files.exists(files.root().resolve(files.library(fingerprint)), LinkOption.NOFOLLOW_LINKS)) {
      return check(files, fingerprint, locked);
    }

    var manifest = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    carried.files().forEach((path, bytes) -> manifest.put(path, Fingerprint.of(bytes)));
    try {
      requireLibrary(manifest, fingerprint);
      byte[] descriptor = ComponentRegistry.known(carried.files(), LIBRARY_FILE);
      String path = files.library(fingerprint) + "/" + LIBRARY_FILE;
      Kept kept = declared(manifest, descriptor, path);
      requireLocked(kept.uses(), locked);
      return new Reading.Accepted<>(kept);
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Rechecks a retained library against its locked directory fingerprint without file access.
  static Optional<List<String>> restore(
      Fingerprint fingerprint, EditorResult.LibraryCapture capture, Set<String> locked) {
    try {
      var manifest = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
      capture.manifest().forEach((path, digest) -> manifest.put(path, new Fingerprint(digest)));
      byte[] descriptor = capture.descriptor().bytes();
      if (!fingerprint(manifest).equals(fingerprint)
          || !DataFingerprints.of(descriptor).equals(manifest.get(LIBRARY_FILE)))
        return Optional.empty();
      if (!(CanonicalJson.readValue(descriptor) instanceof ReadResult.Accepted accepted))
        return Optional.empty();
      List<String> uses = uses(Tree.of(accepted.value(), Cause.INVALID_MEMBERS, LIBRARY_FILE));
      requireLocked(uses, locked);
      return Optional.of(uses);
    } catch (Abort | IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  /// Checks the directory and its declaration in their rule order.
  private static Kept checked(RegistryFiles files, Fingerprint fingerprint, DescriptorReader reader)
      throws EngineIoException {
    SortedMap<String, Fingerprint> manifest = files(files, fingerprint);
    requireLibrary(manifest, fingerprint);

    String path = files.library(fingerprint) + "/" + LIBRARY_FILE;
    byte[] bytes;
    try {
      bytes = reader.read(files.root().resolve(path));
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the library", e);
    }

    return declared(manifest, bytes, path);
  }

  /// The rules the manifest of a library keeps before its `library.json` is read: it has the
  /// fingerprint the lock names, and then it lists a `library.json`.
  private static void requireLibrary(
      SortedMap<String, Fingerprint> manifest, Fingerprint fingerprint) {
    if (!fingerprint(manifest).equals(fingerprint)) {
      throw Abort.because(Cause.FINGERPRINT_MISMATCH);
    }
    if (!manifest.containsKey(LIBRARY_FILE)) {
      throw Abort.because(Cause.NO_LIBRARY_FILE);
    }
  }

  /// Checks the bytes of a `library.json` against its manifest and its schema.
  private static Kept declared(SortedMap<String, Fingerprint> manifest, byte[] bytes, String path) {
    if (!DataFingerprints.of(bytes).equals(manifest.get(LIBRARY_FILE))) {
      throw Abort.because(Cause.FINGERPRINT_MISMATCH);
    }
    List<String> uses =
        switch (CanonicalJson.readValue(bytes)) {
          case ReadResult.Refused _ -> throw Abort.because(Cause.NOT_A_VALUE);
          case ReadResult.Accepted accepted ->
              uses(Tree.of(accepted.value(), Cause.INVALID_MEMBERS, path));
        };
    return new Kept(uses, manifest, new EditorResult.Source(bytes));
  }

  /// The last rule of a library: the lock names each id it uses.
  private static void requireLocked(List<String> uses, Set<String> locked) {
    if (!locked.containsAll(uses)) {
      throw Abort.because(Cause.NOT_LOCKED);
    }
  }

  /// Checks a `library.json` value against `schemas/library.schema.json` and gives its `uses`.
  private static List<String> uses(Tree root) {
    var uses = new ArrayList<String>();
    root.object(List.of(USES), List.of());
    for (Tree item : root.member(USES).array()) {
      String id = item.string(Forms.COMPONENT_ID, "must be a component id");
      if (uses.contains(id)) {
        throw item.mismatch("must be listed once");
      }
      uses.add(id);
    }
    return List.copyOf(uses);
  }

  /// The fingerprint of each file of a library's directory by its path, once the directory is there
  /// and holds nothing but files and directories.
  private static SortedMap<String, Fingerprint> files(
      RegistryFiles selected, Fingerprint fingerprint) throws EngineIoException {
    String path = selected.library(fingerprint);
    Path directory = selected.root().resolve(path);
    if (!Files.isDirectory(directory)) {
      throw Abort.because(Cause.MISSING);
    }

    var files = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    boolean[] other = {false};
    try {
      // The library's own path follows a link, as every path outside a library does, and nothing
      // inside it does.
      Path start = directory.toRealPath();
      Files.walkFileTree(
          start,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                throws IOException {
              if (attributes.isRegularFile()) {
                try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                  files.put(relative(start, file), DataFingerprints.of(in, attributes.size()));
                }
              } else if (!attributes.isDirectory()) {
                other[0] = true;
              }
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the library", e);
    }

    if (other[0]) {
      throw Abort.because(Cause.NOT_A_FILE);
    }
    return files;
  }

  /// The fingerprint of a library from the fingerprint of each of its files, by path in code point
  /// order.
  static Fingerprint fingerprint(SortedMap<String, Fingerprint> files) {
    var pairs = new ArrayList<JsonValue>(files.size());
    files.forEach((path, file) ->
        pairs.add(new JsonArray(List.of(new JsonString(path), new JsonString(file.text())))));
    return DataFingerprints.of(CanonicalJson.write(new JsonArray(pairs)));
  }

  /// A file's path relative to the library's directory, with `/` separators.
  private static String relative(Path start, Path file) {
    var joined = new StringJoiner("/");
    for (Path name : start.relativize(file)) {
      joined.add(name.toString());
    }
    return joined.toString();
  }
}
