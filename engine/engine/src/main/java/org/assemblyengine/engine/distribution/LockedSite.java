package org.assemblyengine.engine.distribution;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.registry.JarDeclaration;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.engine.store.RegistryFiles;
import org.jspecify.annotations.Nullable;

/// What a site locks and what a load of it finds, for the commands that change the lock. A command
/// compares a load of the lock to be with one of the lock as it is, so that it refuses for what it
/// would break and not for what was broken before. No load here reaches a class of a component.
final class LockedSite {
  // How a load finds a library directory that no longer has the files it was stored with.
  private static final Set<Cause> EDITED = EnumSet.of(Cause.FINGERPRINT_MISMATCH, Cause.NOT_A_FILE);

  private final Path site;
  private final @Nullable WorldView layout;
  private final RegistryFiles files;

  /// The site directory, or the world when there is a layout.
  LockedSite(Path site, @Nullable WorldView layout, RegistryFiles files) {
    this.site = site;
    this.layout = layout;
    this.files = files;
  }

  /// The lock as it is now.
  Outcome<SiteLock.Present> lock() throws EngineIoException {
    return layout == null ? SiteLock.read(site) : SiteLock.read(layout);
  }

  /// A jar the lock names, with its release when the site holds the jar.
  ComponentsAdded.LockedJar jar(Fingerprint fingerprint) throws EngineIoException {
    return new ComponentsAdded.LockedJar(
        SiteStore.held(files, fingerprint).flatMap(JarDeclaration::release), fingerprint.text());
  }

  /// The findings a load of the site as it is gives.
  List<Finding> loaded() throws EngineIoException {
    return findings(layout == null ? ComponentRegistry.read(site) : ComponentRegistry.read(layout));
  }

  /// The findings a load of the candidate gives, in the order a load gives them.
  List<Finding> loaded(ComponentRegistry.Candidate candidate) throws EngineIoException {
    return findings(
        layout == null
            ? ComponentRegistry.read(site, candidate)
            : ComponentRegistry.read(layout, candidate));
  }

  private static List<Finding> findings(Outcome<Families> read) {
    return read instanceof Outcome.Refused<Families> refused ? refused.findings() : List.of();
  }

  /// The finding, without the names of the components it lacks if it is of an unmet requirement.
  /// Adding one of several missing components shortens that list, and the finding stays one that
  /// the site already gives.
  static Finding withoutUnmetNames(Finding finding) {
    return finding instanceof Finding.Named named && named.cause() == Cause.UNKNOWN_REQUIREMENT
        ? new Finding.Named(named.code(), named.cause(), named.place(), named.name())
        : finding;
  }

  /// The finding that refuses where the lock would stop naming a directory that holds something of
  /// the author's: a load of the lock to be no longer looks there, so it would drop out of the
  /// design without a word. A place with nothing at it, not even a link, has nothing to lose.
  ///
  /// @param locked the fingerprint the lock has for the library `id`
  /// @param change the word for what the command does to the library, such as `update`
  Optional<Finding> lost(String id, Fingerprint locked, String change) throws EngineIoException {
    String directory = files.library(locked);
    for (Finding finding : loaded()) {
      if (!(finding instanceof Finding.Named named
          && named.code() == Code.LOCK_LIBRARY
          && named.name().equals(id))) {
        continue;
      }
      if (EDITED.contains(named.cause())) {
        return Optional.of(
            withReason(
                named,
                "The files of the library "
                    + id
                    + " in "
                    + directory
                    + " were edited, and this "
                    + change
                    + " would stop using them. Copy your changes to a library of your own under"
                    + " another ID, give its elements other names, then delete that directory and"
                    + " repeat this command."));
      }
      // A load calls a plain file or a dangling link at the directory's place a missing library.
      if (named.cause() == Cause.MISSING && SiteStore.at(files, directory).isPresent()) {
        return Optional.of(
            withReason(
                named,
                "Something that is not a directory is at "
                    + directory
                    + ", where the library "
                    + id
                    + " is stored. Move it away, then repeat this command."));
      }
    }
    return Optional.empty();
  }

  /// The load's own finding of a library, with the reason a command refuses for it.
  private static Finding withReason(Finding.Named load, String reason) {
    return new Finding.Named(
        load.code(), load.cause(), load.place(), load.name(), FindingCells.NONE, reason);
  }
}
