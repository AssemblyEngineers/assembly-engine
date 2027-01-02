package org.assemblyengine.cli;

import java.nio.file.InvalidPathException;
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
  /// which can be a world. Also empty when Java cannot express a name as a path, as with an accent
  /// in the name and a locale without one: the files are not worth ending a command for.
  static Optional<UserFolders> of(String system, String home, Map<String, String> environment) {
    try {
      return Optional.of(named(system, Path.of(home), environment))
          .filter(found -> found.settings().isAbsolute() && found.cache().isAbsolute());
    } catch (InvalidPathException _) {
      return Optional.empty();
    }
  }

  /// The folders by the rules of the system, which are relative when the home folder is.
  private static UserFolders named(String system, Path home, Map<String, String> environment) {
    if (system.toLowerCase(Locale.ROOT).startsWith("mac")) {
      String name = "Assembly Engine";
      return new UserFolders(
          home.resolve("Library", "Application Support", name),
          home.resolve("Library", "Caches", name));
    }
    String name = "assembly-engine";
    return new UserFolders(
        absolute(environment, "XDG_CONFIG_HOME").orElse(home.resolve(".config")).resolve(name),
        absolute(environment, "XDG_CACHE_HOME").orElse(home.resolve(".cache")).resolve(name));
  }

  private static Optional<Path> absolute(Map<String, String> environment, String variable) {
    return Optional.ofNullable(environment.get(variable)).map(Path::of).filter(Path::isAbsolute);
  }
}
