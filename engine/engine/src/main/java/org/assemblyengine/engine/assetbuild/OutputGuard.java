package org.assemblyengine.engine.assetbuild;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.command.AssetsRequest;
import org.assemblyengine.engine.core.EngineIoException;

/// Decides whether writing the archive would replace or add an input, before any input is read. Two
/// paths name the same file when they lead to the same place once symbolic links are followed and
/// the file system's own rules for the case of names are applied, which asking the file system
/// whether two existing paths are one file does.
final class OutputGuard {
  private static final String JAR = ".jar";

  private OutputGuard() {}

  /// Whether `--out` is the client jar, a pack, or a file directly in the mods folder that is read
  /// as a mod: a name that ends in `.jar` and does not start with a dot.
  static boolean collides(Path site, AssetsRequest request) throws EngineIoException {
    Path out = site.resolve(request.out());

    try {
      if (sameFile(out, site.resolve(request.client()))) {
        return true;
      }
      for (String pack : request.packs()) {
        if (sameFile(out, site.resolve(pack))) {
          return true;
        }
      }
      return request.mods().isPresent() && isModPlace(out, site.resolve(request.mods().get()));
    } catch (IOException e) {
      throw new EngineIoException(request.out(), "comparing the paths", e);
    }
  }

  /// Whether `out` is where a mod would be read. The folder is compared as a folder, not by the
  /// text of the paths, so that `Mods` and `mods` on a file system that ignores case, or a link to
  /// the folder, are one place.
  ///
  /// A file that is there is judged by the name it has, not the name `--out` writes, since on a
  /// file system that ignores case `mods/A.JAR` names the file `mods/a.jar`, which a mod loader
  /// reads.
  private static boolean isModPlace(Path written, Path mods) throws IOException {
    Path out = Files.exists(written) ? written.toRealPath() : written;
    Path file = out.getFileName();
    Path folder = out.getParent();
    if (file == null || folder == null) {
      return false;
    }

    String name = file.toString();
    if (!name.endsWith(JAR) || name.startsWith(".")) {
      return false;
    }
    return Files.isDirectory(mods) && sameFile(folder, mods);
  }

  /// Whether two paths name one file. Two files that exist are asked of the file system. A file
  /// that does not exist yet is placed by its folder, resolved, and its name.
  private static boolean sameFile(Path first, Path second) throws IOException {
    if (Files.exists(first) && Files.exists(second)) {
      return Files.isSameFile(first, second);
    }
    return placeOf(first).equals(placeOf(second));
  }

  /// Where a path leads: the path with its symbolic links followed, or when nothing is there, the
  /// place of its folder and its name. A folder that is not there either is cleared of `.` and `..`
  /// by the text of the path, since no link can lie below a folder that does not exist.
  private static Path placeOf(Path path) throws IOException {
    if (Files.exists(path)) {
      return path.toRealPath();
    }

    Path folder = path.getParent();
    Path name = path.getFileName();
    if (folder == null || name == null) {
      return path;
    }

    Path cleared = Files.exists(folder) ? folder : folder.normalize();
    return (Files.exists(cleared) ? cleared.toRealPath() : cleared).resolve(name);
  }
}
