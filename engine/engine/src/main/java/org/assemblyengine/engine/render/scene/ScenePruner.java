package org.assemblyengine.engine.render.scene;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.ScenePruneRequest;
import org.assemblyengine.engine.command.ScenePruned;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;

/// Removes the files of a site's scene store that nothing keeps: every file under `.ae/scene/`,
/// scratch files and files of any other name among them, except the tiles and design cells files
/// whose digests the request names. Nothing outside `.ae/scene/` is read or removed.
///
/// A symbolic link is never followed, since a link can lead out of the site. A link under
/// `.ae/scene/`, at a tile's name or at `tiles` or `cells` itself, is a file of its own name that
/// is kept or removed as any other, and a store whose `.ae/scene` is a link is refused before
/// anything is read. A digest that names no tile and no design cells file refuses the prune, which
/// then removes nothing, since a mistyped digest would otherwise remove the file that was meant to
/// stay.
///
/// The prune takes no lock: whoever runs it runs it with no scene request in flight.
public final class ScenePruner {
  private static final List<SceneStore.Folder> FOLDERS = List.of(SceneStore.Folder.values());

  private final Path site;
  private final SceneStore store;

  /// A pruner of the scene store of the site.
  public ScenePruner(Path site) {
    this(new SceneStore(site));
  }

  /// Use the same scene namespace as the requests that produced the cached files.
  public ScenePruner(SceneStore store) {
    this.store = store;
    this.site = store.root();
  }

  /// Removes, or with a dry run only lists, every file of the store that the request does not keep,
  /// in ascending code point order of path, or refuses with nothing removed.
  ///
  /// @throws EngineIoException when the store cannot be listed or a file cannot be removed; the
  ///   files before that one are removed
  public Outcome<ScenePruned> prune(ScenePruneRequest request) throws EngineIoException {
    Path scene = site.resolve(store.directory());
    if (Files.isSymbolicLink(scene)) {
      return refused(Cause.STORE_IS_LINK);
    }

    for (String keep : request.keep()) {
      if (FOLDERS.stream().noneMatch(folder -> holds(folder, keep))) {
        return refused(Cause.UNKNOWN_KEEP);
      }
    }

    Set<String> kept = Set.copyOf(request.keep().stream().flatMap(this::named).toList());
    List<String> removed = files(scene).stream().filter(path -> !kept.contains(path)).toList();
    if (!request.dryRun()) {
      remove(removed);
    }
    return new Outcome.Done<>(new ScenePruned(request.dryRun(), removed));
  }

  /// The paths a digest names in the store: its tile and its design cells file.
  private Stream<String> named(String digest) {
    return FOLDERS.stream().map(folder -> store.file(folder, digest));
  }

  /// Whether a folder of the store holds a file at `<digest>.json`, a link at that name among them,
  /// looked up without following a link at the folder.
  private boolean holds(SceneStore.Folder folder, String digest) {
    Path file = site.resolve(store.file(folder, digest));
    return Files.isDirectory(site.resolve(store.folder(folder)), LinkOption.NOFOLLOW_LINKS)
        && Files.exists(file, LinkOption.NOFOLLOW_LINKS)
        && !Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS);
  }

  /// Every file under the store, a link of any kind among them and no folder, relative to the site
  /// with `/` between names, in ascending code point order. A store that is not there holds none.
  private List<String> files(Path scene) throws EngineIoException {
    if (!Files.isDirectory(scene, LinkOption.NOFOLLOW_LINKS)) {
      return List.of();
    }

    // A walk follows no link, so a link to a folder is met as itself and not entered.
    try (Stream<Path> walk = Files.walk(scene)) {
      return walk.filter(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
          .map(path -> store.directory() + "/" + slashed(scene.relativize(path)))
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(store.directory(), "listing the scene store", e);
    } catch (UncheckedIOException e) {
      // A walk that fails partway wraps the failure, which is always there.
      IOException cause = Objects.requireNonNull(e.getCause(), "a walk's failure has a cause");
      throw new EngineIoException(store.directory(), "listing the scene store", cause);
    }
  }

  /// Removes each file in order, a link as itself.
  private void remove(List<String> paths) throws EngineIoException {
    for (String path : paths) {
      try {
        Files.delete(site.resolve(path));
      } catch (IOException e) {
        throw new EngineIoException(path, "removing the scene file", e);
      }
    }
  }

  /// A relative path with `/` between its names, whatever the platform's separator.
  private static String slashed(Path relative) {
    var names = new StringBuilder();
    for (Path name : relative) {
      names.append(names.isEmpty() ? "" : "/").append(name);
    }
    return names.toString();
  }

  private static Outcome<ScenePruned> refused(Cause cause) {
    return new Outcome.Refused<>(List.of(new Finding.Plain(Code.SCENE_PRUNE, cause, Place.NONE)));
  }
}
