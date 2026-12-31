package org.assemblyengine.cli;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.util.Map;

/// Creates companion directories inside a pinned job on a Unix file system.
final class CompanionDirectory {
  static final String NAME = "store";

  private CompanionDirectory() {}

  /// Opens the job through the site root without following even an intermediate symbolic link.
  static StoreDirectory openJob(Path realSite, Path jobName) throws IOException {
    return openJob(JobPaths.original(realSite), jobName);
  }

  /// Pin the selected store as well as the job before touching any artifacts.
  static StoreDirectory openJob(JobPaths paths, Path jobName) throws IOException {
    try (var root = StoreDirectory.open(paths.root().toRealPath());
        var state = root.child(Path.of(paths.store()));
        var jobs = state.child(Path.of("jobs"))) {
      return jobs.child(jobName);
    }
  }

  /// SecureDirectoryStream has no mkdir. Use a child with a pinned working directory, and require
  /// the same device and inode before permitting it to create anything. Keep the original handle
  /// open throughout so its inode cannot be recycled. Only a result with companions needs this.
  static void createPinned(Path job, SecureDirectoryStream<Path> pinned, Path child)
      throws IOException {
    var view = pinned.getFileAttributeView(BasicFileAttributeView.class);
    var key = view.readAttributes().fileKey();
    var attributes = Files.readAttributes(job, "unix:fileKey,dev,ino", LinkOption.NOFOLLOW_LINKS);
    if (key == null || !key.equals(attributes.get("fileKey"))) {
      throw new IOException("solver job directory changed");
    }

    String code;
    try {
      code =
          Path.of(
                  CompanionDirectory.class
                      .getProtectionDomain()
                      .getCodeSource()
                      .getLocation()
                      .toURI())
              .toString();
    } catch (URISyntaxException failure) {
      throw new IOException("cannot locate solver worker", failure);
    }
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:-UsePerfData",
                "-cp",
                code,
                CompanionDirectory.class.getName(),
                identity(attributes),
                StoreDirectory.name(child).toString())
            .directory(job.toFile())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    try {
      if (process.waitFor() != 0) throw new IOException("cannot create solver companion directory");
    } catch (InterruptedException failure) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while creating solver companion directory", failure);
    }
  }

  /// Encodes both parts of the Unix directory identity from one attributes read.
  private static String identity(Map<String, Object> attributes) throws IOException {
    if (attributes.get("dev") instanceof Number device
        && attributes.get("ino") instanceof Number inode) {
      return device + ":" + inode;
    }
    throw new IOException("solver job directory has no device and inode");
  }

  /// The operating system pins the child's working directory before this identity check. Neither
  /// the check nor mkdir resolves the mutable pathname originally used to launch the child.
  public static void main(String[] arguments) throws IOException {
    var here = Files.readAttributes(Path.of("."), "unix:dev,ino");
    if (arguments.length != 2 || !arguments[0].equals(identity(here))) {
      throw new IOException("solver job directory changed");
    }
    Files.createDirectory(StoreDirectory.name(Path.of(arguments[1])));
  }
}
