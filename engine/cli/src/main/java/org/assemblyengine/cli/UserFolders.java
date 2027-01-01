package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/// The folders where the operating system expects what a program keeps for the current user.
///
/// @param settings what the person chose
/// @param cache what can be deleted at any time
record UserFolders(Path settings, Path cache) {
  /// The folders on a system with this name, home folder and environment. Empty when the system
  /// names no home folder: a relative path would put the files into the folder `ae` was started in,
  /// which can be a world.
  static Optional<UserFolders> of(String system, Path home, Map<String, String> environment) {
    UserFolders folders;
    if (system.toLowerCase(Locale.ROOT).startsWith("mac")) {
      String name = "Assembly Engine";
      folders =
          new UserFolders(
              home.resolve("Library", "Application Support", name),
              home.resolve("Library", "Caches", name));
    } else {
      String name = "assembly-engine";
      folders =
          new UserFolders(
              absolute(environment, "XDG_CONFIG_HOME")
                  .orElse(home.resolve(".config"))
                  .resolve(name),
              absolute(environment, "XDG_CACHE_HOME").orElse(home.resolve(".cache")).resolve(name));
    }
    return Optional.of(folders)
        .filter(found -> found.settings().isAbsolute() && found.cache().isAbsolute());
  }

  private static Optional<Path> absolute(Map<String, String> environment, String variable) {
    return Optional.ofNullable(environment.get(variable)).map(Path::of).filter(Path::isAbsolute);
  }
}
