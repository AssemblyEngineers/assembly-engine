package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.StreamSupport;

/// How the running copy of `ae` was installed, which decides who may replace it.
sealed interface InstalledCopy {
  /// A copy the install script put in place.
  ///
  /// @param folder the folder of the copy
  /// @param home the folder of versions, written as the script was given it
  /// @param link the command that leads to the copy
  record FromScript(Path folder, Path home, Path link) implements InstalledCopy {
    /// The install script the copy carries.
    Path script() {
      return folder.resolve("libexec", "install.sh");
    }
  }

  /// A copy Homebrew installed and updates.
  record FromHomebrew() implements InstalledCopy {}

  /// Any other copy: a checkout, a package somebody unpacked, or the part of another program.
  record Other() implements InstalledCopy {}

  /// How the copy was installed that runs on the Java runtime at `javaHome`. A package holds its
  /// own runtime, so the runtime's place gives the folder of the package.
  static InstalledCopy of(Path javaHome) {
    try {
      Path folder = javaHome.toRealPath().getParent();
      if (folder == null || !Files.isRegularFile(folder.resolve("ae"))) return new Other();
      boolean cellar =
          StreamSupport.stream(folder.spliterator(), false)
              .anyMatch(name -> name.toString().equals("Cellar"));
      if (cellar) return new FromHomebrew();
      return fromScript(folder).<InstalledCopy>map(copy -> copy).orElseGet(Other::new);
    } catch (IOException | InvalidPathException _) {
      return new Other();
    }
  }

  /// The copy in `folder` if the link the script recorded leads to it. Another version may be the
  /// one in use by now, and a folder of versions may have been moved or copied.
  private static Optional<FromScript> fromScript(Path folder) throws IOException {
    Path recorded = folder.resolveSibling("command-link");
    if (!Files.isRegularFile(recorded)) return Optional.empty();
    Path link = Path.of(Files.readString(recorded, StandardCharsets.UTF_8).stripTrailing());
    if (!link.isAbsolute() || !Files.isSymbolicLink(link) || !link.endsWith("ae")) {
      return Optional.empty();
    }
    // The script compares the link's target with its folder of versions as text, so the folder is
    // taken from the target and not from the real path.
    Path target = Files.readSymbolicLink(link);
    Path named = target.getParent();
    Path home = named == null ? null : named.getParent();
    if (home == null
        || !target.isAbsolute()
        || !link.toRealPath().equals(folder.resolve("ae").toRealPath())) {
      return Optional.empty();
    }
    return Optional.of(new FromScript(folder, home, link));
  }
}
