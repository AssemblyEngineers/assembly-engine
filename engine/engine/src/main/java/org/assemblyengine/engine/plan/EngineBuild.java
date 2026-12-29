package org.assemblyengine.engine.plan;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.jspecify.annotations.Nullable;

/// The engine build: the fingerprint of the array of the fingerprints of the bytes of each entry of
/// the engine's class path, in class-path order, so the same plan bytes are guaranteed for the same
/// build.
///
/// The bytes of an entry that is a directory are the fingerprint of the array of its regular files,
/// each the pair of its path relative to the directory, with `/` between names, and the fingerprint
/// of its bytes, ordered by path in code point order. An entry that does not exist holds no class,
/// so it is not part of the build.
///
/// An engine started on the module path keeps its code there, not on the class path, so the entries
/// of the module path come first, in module-path order, and the entries of the class path after
/// them. A directory on the module path is read like any other directory, which covers a directory
/// that holds modular jars as well as an exploded module.
public final class EngineBuild {
  /// What [#current()] found, or null before the first call that could read every entry. Two
  /// threads that both find null read the same entries, so either answer may stay.
  private static volatile @Nullable String current;

  private EngineBuild() {}

  /// The build of the module path and the class path this JVM runs on, as `sha256:` and 64
  /// hexadecimal digits. The entries are read once, at the first call, so an update of the files on
  /// disk does not change the build of a JVM that is already running. A read that fails is tried
  /// again on the next call.
  public static String current() throws EngineIoException {
    String known = current;

    if (known == null) {
      known = read();
      current = known;
    }

    return known;
  }

  /// Reads the build of the module path and the class path this JVM was started with.
  private static String read() throws EngineIoException {
    String modulePath = System.getProperty("jdk.module.path", "");
    String classPath = System.getProperty("java.class.path", "");

    return of(entries(modulePath, classPath));
  }

  /// The entries of a module path and a class path, each as the JVM's property gives it, in the
  /// order that makes up the build: the module path first. An empty element is no entry.
  static List<Path> entries(String modulePath, String classPath) {
    return Stream.of(modulePath, classPath)
        .flatMap(Pattern.compile(Pattern.quote(File.pathSeparator))::splitAsStream)
        .filter(entry -> !entry.isEmpty())
        .map(Path::of)
        .toList();
  }

  /// The build of a class path given as its entries, in order.
  public static String of(List<Path> entries) throws EngineIoException {
    var prints = new ArrayList<JsonValue>();

    for (Path entry : entries) {
      try {
        if (Files.isDirectory(entry)) {
          prints.add(new JsonString(directory(entry).text()));
        } else if (Files.isRegularFile(entry)) {
          prints.add(new JsonString(Fingerprint.of(Files.readAllBytes(entry)).text()));
        }
      } catch (IOException e) {
        throw new EngineIoException(entry.toString(), "reading the class path entry", e);
      }
    }

    return Fingerprint.of(new JsonArray(prints)).text();
  }

  /// The fingerprint of a directory entry, by the rule in the class comment.
  private static Fingerprint directory(Path root) throws IOException {
    var files = new ArrayList<String>();

    for (Path file : DirectoryTree.paths(root)) {
      if (Files.isRegularFile(file)) {
        files.add(SiteDirectory.relative(root, file));
      }
    }

    files.sort(CodePointOrder.INSTANCE);

    var pairs = new ArrayList<JsonValue>();

    for (String file : files) {
      Fingerprint bytes = Fingerprint.of(Files.readAllBytes(root.resolve(file)));
      pairs.add(new JsonArray(List.of(new JsonString(file), new JsonString(bytes.text()))));
    }

    return Fingerprint.of(new JsonArray(pairs));
  }
}
