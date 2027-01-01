package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.RegistryFiles;

/// The files of the site that `ae component add` reads and writes besides the lock: the jars under
/// `.ae/components/`, the libraries under `.ae/libraries/` and `ae.lock` itself. A file, or the
/// directory of a library, is written under a temporary name beside its place, made durable, and
/// moved into place, so a stop never leaves half of one for a reader to find.
final class SiteStore {
  private static final String WRITING_LIBRARY = "writing the library";

  private SiteStore() {}

  /// The path of the jar of a fingerprint, relative to the site.
  static String jarPath(Fingerprint fingerprint) {
    return RegistryFiles.original(Path.of(".")).jar(fingerprint);
  }

  /// Whether the site holds the regular file at the path of the jar of this fingerprint and its
  /// bytes have the fingerprint.
  static boolean holds(Path site, Fingerprint fingerprint) throws EngineIoException {
    return held(RegistryFiles.original(site), fingerprint).isPresent();
  }

  /// The bytes of the jar of this fingerprint, when the site holds it.
  static Optional<byte[]> held(RegistryFiles files, Fingerprint fingerprint)
      throws EngineIoException {
    Path jar = files.root().resolve(files.jar(fingerprint));
    if (!Files.isRegularFile(jar, LinkOption.NOFOLLOW_LINKS)) {
      return Optional.empty();
    }

    try {
      byte[] bytes = Files.readAllBytes(jar);
      return Fingerprint.of(bytes).equals(fingerprint) ? Optional.of(bytes) : Optional.empty();
    } catch (IOException e) {
      throw new EngineIoException(files.jar(fingerprint), "reading the jar", e);
    }
  }

  /// Whether `ae.lock` now holds the bytes the run read at its start, or the site still has no lock
  /// when it had none.
  static boolean unchanged(Path site, SiteLock.Present read) throws EngineIoException {
    return unchanged(RegistryFiles.original(site), read);
  }

  /// Recheck the exact lock read at the start of this run.
  static boolean unchanged(RegistryFiles files, SiteLock.Present read) throws EngineIoException {
    Path file = files.root().resolve(files.lock());
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return read.bytes().isEmpty();
    }

    try {
      byte[] now = Files.readAllBytes(file);
      return read.bytes().filter(then -> Arrays.equals(then, now)).isPresent();
    } catch (IOException e) {
      throw new EngineIoException(files.lock(), "reading the lock", e);
    }
  }

  /// Whether the site has a directory at the place of the library of this fingerprint, whatever it
  /// holds. The registry's check judges the files in it.
  static boolean holdsLibrary(RegistryFiles files, Fingerprint fingerprint) {
    return Files.isDirectory(
        files.root().resolve(files.library(fingerprint)), LinkOption.NOFOLLOW_LINKS);
  }

  /// What is at the place of the library at this path, a link as itself, or empty when nothing is.
  ///
  /// @throws EngineIoException when the place cannot be looked at, since that does not show that
  ///     nothing is there
  static Optional<BasicFileAttributes> at(RegistryFiles files, String library)
      throws EngineIoException {
    try {
      return Optional.of(
          Files.readAttributes(
              files.root().resolve(library), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
    } catch (NoSuchFileException _) {
      return Optional.empty();
    } catch (IOException e) {
      throw new EngineIoException(library, "reading the library", e);
    }
  }

  /// Stores the bytes of a jar at the path of its fingerprint, leaving a file that already has them
  /// as it is and replacing any other. The caller makes the directory durable once every jar is in.
  static void storeJar(Path site, Fingerprint fingerprint, byte[] bytes, FileDurability durability)
      throws EngineIoException {
    storeJar(RegistryFiles.original(site), fingerprint, bytes, durability);
  }

  /// Add an archive only under the selected store, before the lock can name it.
  static void storeJar(
      RegistryFiles files, Fingerprint fingerprint, byte[] bytes, FileDurability durability)
      throws EngineIoException {
    String path = files.jar(fingerprint);
    if (held(files, fingerprint).isPresent()) {
      return;
    }

    String components = files.store() + "/components";
    try {
      org.assemblyengine.engine.layout.WorldView.checkManagedParent(
          files.root(), files.root().resolve(components));
      Files.createDirectories(files.root().resolve(components));
    } catch (IOException e) {
      throw new EngineIoException(components, "creating the directory of the jars", e);
    }
    place(files.root().resolve(components), files.root().resolve(path), bytes, path, durability);
  }

  /// Stores the files of a library in the directory of its fingerprint, leaving a directory that is
  /// there as it is, since its files are the author's. Every file and directory of the new one is
  /// durable before it is moved into place. The caller makes the directory of the libraries durable
  /// once every library is in.
  static void storeLibrary(Path site, CarriedLibrary library, FileDurability durability)
      throws EngineIoException {
    storeLibrary(RegistryFiles.original(site), library, durability);
  }

  /// Keep the temporary library beside its final directory in the selected store.
  static void storeLibrary(RegistryFiles files, CarriedLibrary library, FileDurability durability)
      throws EngineIoException {
    String path = files.library(library.fingerprint());
    if (holdsLibrary(files, library.fingerprint())) {
      return;
    }

    // The scratch name holds the digest, so it is no shorter than the name the directory is moved
    // to, and a path too long for the system fails this run and not every load after it.
    Path temporary;
    try {
      var directory = files.root().resolve(files.store()).resolve("libraries");
      org.assemblyengine.engine.layout.WorldView.checkManagedParent(files.root(), directory);
      Files.createDirectories(directory);
      temporary =
          SiteDirectory.createScratchDirectory(directory, "add" + library.fingerprint().digits());
    } catch (IOException e) {
      throw new EngineIoException(path, WRITING_LIBRARY, e);
    }

    try {
      fill(temporary, library.files(), durability);
      Files.move(temporary, files.root().resolve(path), StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      discardTree(temporary, e);
      throw new EngineIoException(path, WRITING_LIBRARY, e);
    }
  }

  /// Makes the entries of the directory of the jars durable, and the entry of that directory in
  /// `.ae` and of `.ae` in the site, since the run may have made either, and a lock that names jars
  /// in a directory a power loss took would be worse than no lock.
  static void syncJars(RegistryFiles files, FileDurability durability) throws EngineIoException {
    syncFromScratch(files, files.store() + "/components", durability);
  }

  /// Makes the entries of the directory of the libraries and those that lead to it durable, as
  /// [#syncJars] does for the jars. A directory that was there already is covered too, since the
  /// run that moved it into place may have stopped before this.
  static void syncLibraries(RegistryFiles files, FileDurability durability)
      throws EngineIoException {
    syncFromScratch(files, files.store() + "/libraries", durability);
  }

  /// Writes `ae.lock` and makes it and the site directory durable.
  static void writeLock(Path site, byte[] bytes, FileDurability durability)
      throws EngineIoException {
    writeLock(RegistryFiles.original(site), bytes, durability);
  }

  /// Publish the lock only after both archive directories have been synchronized.
  static void writeLock(RegistryFiles files, byte[] bytes, FileDurability durability)
      throws EngineIoException {
    place(
        files.root().resolve(files.store()),
        files.root().resolve(files.lock()),
        bytes,
        files.lock(),
        durability);
    syncDirectory(files.root(), ".", durability);
  }

  /// Writes each file at its path below a directory and then makes every directory that holds one
  /// durable, the deepest first.
  private static void fill(Path directory, Map<String, byte[]> files, FileDurability durability)
      throws IOException {
    var directories = new TreeSet<Path>();
    directories.add(directory);
    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      Path parent = Path.of(file.getKey()).getParent();
      if (parent != null) {
        Files.createDirectories(directory.resolve(parent));
      }
      for (Path made = parent; made != null; made = made.getParent()) {
        directories.add(directory.resolve(made));
      }
      durability.write(
          directory.resolve(file.getKey()),
          file.getValue(),
          StandardOpenOption.CREATE_NEW,
          StandardOpenOption.WRITE);
    }

    for (Path made : directories.descendingSet()) {
      durability.force(made);
    }
  }

  /// Writes the bytes under a temporary name in the scratch directory, makes them durable, and
  /// moves them to the target.
  private static void place(
      Path scratch, Path target, byte[] bytes, String shown, FileDurability durability)
      throws EngineIoException {
    Path temporary;
    try {
      temporary = SiteDirectory.createScratchFile(scratch, "add");
    } catch (IOException e) {
      throw new EngineIoException(shown, "writing the file", e);
    }

    try {
      durability.write(temporary, bytes, StandardOpenOption.WRITE);
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      discard(temporary, e);
      throw new EngineIoException(shown, "writing the file", e);
    }
  }

  /// Removes a temporary file after a failed write, and keeps the failure that caused it.
  private static void discard(Path temporary, IOException failure) {
    try {
      Files.deleteIfExists(temporary);
    } catch (IOException cleanup) {
      failure.addSuppressed(cleanup);
    }
  }

  /// Removes a temporary directory and what it holds after a failed write, and keeps the failure
  /// that caused it.
  private static void discardTree(Path temporary, IOException failure) {
    try (Stream<Path> walk = Files.walk(temporary)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    } catch (IOException cleanup) {
      failure.addSuppressed(cleanup);
    }
  }

  /// Makes a directory of `.ae` durable, then `.ae`, then the site directory.
  private static void syncFromScratch(
      RegistryFiles files, String directory, FileDurability durability) throws EngineIoException {
    syncDirectory(files.root().resolve(directory), directory, durability);
    syncDirectory(files.root().resolve(files.store()), files.store(), durability);
    syncDirectory(files.root(), ".", durability);
  }

  /// Makes the entries of a directory durable.
  private static void syncDirectory(Path directory, String shown, FileDurability durability)
      throws EngineIoException {
    try {
      durability.force(directory);
    } catch (IOException e) {
      throw new EngineIoException(shown, "making the directory durable", e);
    }
  }
}
