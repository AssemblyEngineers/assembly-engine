package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// Lays the files of an asset archive build case out in a working directory as the case's README
/// describes them. A folder whose name ends in `.jar` or `.zip` becomes the zip file of the files
/// below it, a folder of that name below one is a zip file inside it, and a few file name endings
/// stand for what a folder of files cannot hold: an entry twice, a run of zero bytes, a symbolic
/// link, a file or a folder the system refuses to the process.
final class AssetsBuildInputs {
  private static final String ZEROS = "~zeros";
  private static final String SYMLINK = "~symlink";
  private static final String UNREADABLE = "~unreadable";
  private static final String UNLISTABLE = "~unlistable";
  private static final Pattern TWICE = Pattern.compile("(.*)#[0-9]+");
  private static final Pattern SLASH = Pattern.compile("/");
  private static final Set<PosixFilePermission> NONE = Set.of();
  private static final Set<PosixFilePermission> OWNER_ALL =
      PosixFilePermissions.fromString("rwx------");

  private AssetsBuildInputs() {}

  /// Lays the files of `base` and then those of `over` in the working directory, a file of `over`
  /// replacing a file of `base` at the same path. Either folder may be absent.
  ///
  /// @return the paths that were made unreadable or unlistable, to give back with [#restore]
  static List<Path> lay(Path base, Path over, Path work) throws IOException {
    var files = new TreeMap<String, byte[]>();
    for (Path root : List.of(base, over)) {
      if (Files.isDirectory(root)) {
        files.putAll(CaseFiles.read(root));
      }
    }

    var restricted = new ArrayList<Path>();
    var links = new TreeMap<String, String>();
    var zips = new TreeMap<String, Map<String, byte[]>>();
    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      String[] parts = file.getKey().split("/");
      int zip = zipFolder(parts);
      if (zip >= 0) {
        String root = String.join("/", Arrays.copyOfRange(parts, 0, zip + 1));
        String below = String.join("/", Arrays.copyOfRange(parts, zip + 1, parts.length));
        zips.computeIfAbsent(root, _ -> new TreeMap<>()).put(below, file.getValue());
      } else {
        plain(work, file.getKey(), file.getValue(), links, restricted);
      }
    }

    for (Map.Entry<String, Map<String, byte[]>> zip : zips.entrySet()) {
      write(work.resolve(zip.getKey()), FixtureZip.write(entries(zip.getValue())));
    }
    for (Map.Entry<String, String> link : links.entrySet()) {
      Path path = work.resolve(link.getKey());
      Files.createDirectories(path.getParent());
      Files.createSymbolicLink(path, Path.of(link.getValue()));
    }

    for (Path path : restricted) {
      Files.setPosixFilePermissions(path, NONE);
    }
    return restricted;
  }

  /// Gives back the permissions of the paths [#lay] restricted, so that the directory can be
  /// removed.
  static void restore(List<Path> restricted) throws IOException {
    for (Path path : restricted.reversed()) {
      if (Files.exists(path)) {
        Files.setPosixFilePermissions(path, OWNER_ALL);
      }
    }
  }

  // The index of the first folder of the path that is a zip file, or -1 when none is: the last
  // name is a file, so it is never one.
  private static int zipFolder(String[] parts) {
    for (int i = 0; i < parts.length - 1; i++) {
      if (isZip(parts[i])) {
        return i;
      }
    }
    return -1;
  }

  private static boolean isZip(String name) {
    return name.endsWith(".jar") || name.endsWith(".zip");
  }

  // A file outside every zip file: a plain file, or one of the endings that stand for a link, a
  // file the process cannot read or a folder it cannot list.
  private static void plain(
      Path work, String path, byte[] bytes, Map<String, String> links, List<Path> restricted)
      throws IOException {
    if (path.endsWith(SYMLINK)) {
      links.put(strip(path, SYMLINK), new String(bytes, StandardCharsets.UTF_8).strip());
    } else if (path.endsWith(UNLISTABLE)) {
      Path folder = work.resolve(strip(path, UNLISTABLE));
      Files.createDirectories(folder);
      restricted.add(folder);
    } else if (path.endsWith(UNREADABLE)) {
      Path file = work.resolve(strip(path, UNREADABLE));
      write(file, bytes);
      restricted.add(file);
    } else {
      write(work.resolve(path), bytes);
    }
  }

  private static String strip(String path, String ending) {
    return path.substring(0, path.length() - ending.length());
  }

  private static void write(Path file, byte[] bytes) throws IOException {
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }

  // The entries of a zip file from the files below its folder. A folder of a zip file name below
  // it is a zip file of its own.
  private static List<FixtureZip.Entry> entries(Map<String, byte[]> files) throws IOException {
    var entries = new ArrayList<FixtureZip.Entry>();
    var nested = new TreeMap<String, Map<String, byte[]>>();

    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      String[] parts = file.getKey().split("/");
      int zip = zipFolder(parts);
      if (zip >= 0) {
        String root = String.join("/", Arrays.copyOfRange(parts, 0, zip + 1));
        String below = String.join("/", Arrays.copyOfRange(parts, zip + 1, parts.length));
        nested.computeIfAbsent(root, _ -> new TreeMap<>()).put(below, file.getValue());
      } else {
        entries.add(entry(file.getKey(), file.getValue()));
      }
    }

    for (Map.Entry<String, Map<String, byte[]>> zip : nested.entrySet()) {
      byte[] bytes = FixtureZip.write(entries(zip.getValue()));
      entries.add(new FixtureZip.Entry(named(zip.getKey()), new FixtureZip.Bytes(bytes)));
    }
    return entries;
  }

  private static FixtureZip.Entry entry(String path, byte[] bytes) {
    String name = path;
    Matcher twice = TWICE.matcher(name);
    if (twice.matches()) {
      name = twice.group(1);
    }

    if (name.endsWith(ZEROS)) {
      long count = Long.parseLong(new String(bytes, StandardCharsets.UTF_8).strip());
      return new FixtureZip.Entry(named(strip(name, ZEROS)), new FixtureZip.Zeros(count));
    }
    return new FixtureZip.Entry(named(name), new FixtureZip.Bytes(bytes));
  }

  // A folder cannot be named `.` or `..`, so a name of the case that is `~dot` or `~dotdot` stands
  // for one in the name of an entry.
  private static String named(String path) {
    return SLASH
        .splitAsStream(path)
        .map(name -> name.equals("~dot") ? "." : name.equals("~dotdot") ? ".." : name)
        .collect(Collectors.joining("/"));
  }
}
