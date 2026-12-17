package org.assemblyengine.engine.assetbuild;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.AssetsRequest;
import org.assemblyengine.engine.core.EngineIoException;

/// The mods the `--mods` folder gives: the files directly in it whose names end in `.jar` in
/// lowercase and do not start with a dot, in code point order of their names. A name that starts
/// with a dot is the AppleDouble file macOS writes beside a jar, which no mod loader reads.
///
/// @param folder the path as the command line gave it, empty when the line gave none
/// @param exists whether the line gave no folder or the path is a folder
/// @param jars the file names of the mods
record ModsFolder(Optional<String> folder, boolean exists, List<String> jars) {
  private static final String JAR = ".jar";

  /// Lists the folder of the request. A path that is not a folder lists nothing and is missing, and
  /// a folder the system refuses to list is an I/O failure.
  static ModsFolder list(Path site, AssetsRequest request) throws EngineIoException {
    if (request.mods().isEmpty()) {
      return new ModsFolder(request.mods(), true, List.of());
    }

    String path = request.mods().get();
    Path folder = site.resolve(path);
    if (!Files.isDirectory(folder)) {
      return new ModsFolder(request.mods(), false, List.of());
    }
    return new ModsFolder(request.mods(), true, jars(folder, path));
  }

  /// The name of a mod in a finding: the folder as the line gave it, a `/` unless it ends in one,
  /// and the file name.
  String nameOf(String jar) {
    String path = folder.orElseThrow();
    return path.endsWith("/") ? path + jar : path + "/" + jar;
  }

  /// The file names of the mods in the folder, in code point order.
  private static List<String> jars(Path folder, String path) throws EngineIoException {
    var names = new ArrayList<String>();
    try (DirectoryStream<Path> children = Files.newDirectoryStream(folder)) {
      for (Path child : children) {
        String name = child.getFileName().toString();
        if (name.endsWith(JAR) && !name.startsWith(".") && Files.isRegularFile(child)) {
          names.add(name);
        }
      }
    } catch (DirectoryIteratorException e) {
      throw new EngineIoException(path, "listing the folder", Objects.requireNonNull(e.getCause()));
    } catch (IOException e) {
      throw new EngineIoException(path, "listing the folder", e);
    }

    names.sort(CodePointOrder.INSTANCE);
    return List.copyOf(names);
  }
}
