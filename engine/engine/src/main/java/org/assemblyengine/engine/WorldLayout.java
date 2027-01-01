package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.engine.conversion.evidence.AcceptJournal;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;

/// A single-assembly world validated against its headers and store declaration.
public final class WorldLayout extends WorldView {
  private WorldLayout(OpenedWorld opened) {
    super(opened);
  }

  /// Finds the enclosing root without treating a lock or a store as a header.
  public static WorldLayout discover(Path directory) throws IOException {
    return new WorldLayout(OpenedWorld.discover(directory));
  }

  /// Only settlement admits a shared world. Its read-only view carries no ordinary write authority.
  public static WorldView discoverForSettlement(Path directory) throws IOException {
    var opened = OpenedWorld.discoverAll(directory).getFirst();
    if (opened.features().contains(WorldFormat.SHARED_CLAIMS)) return opened;
    return new WorldLayout(opened);
  }

  /// Before reporting an omitted assembly, check whether the enclosing site needs conversion. An
  /// unreadable or unrelated directory leaves the original usage error in place.
  public static Optional<Invalid> conversionRequired(Path directory) {
    try {
      return OpenedWorld.conversionRequired(directory);
    } catch (IOException unavailable) {
      return Optional.empty();
    }
  }

  /// Select the server allow-list path for info, including before a world is created.
  public static Path infoRoot(Path directory) throws IOException {
    return OpenedWorld.infoRoot(directory);
  }

  /// Opens exactly the given root. Does not acquire locks, recover work or create files.
  public static WorldLayout open(Path directory) throws IOException {
    return new WorldLayout(OpenedWorld.open(directory));
  }

  /// Accept only the internal opener's validated view. A caller cannot mint a layout by
  /// constructing a view with arbitrary paths or identities.
  public static WorldLayout checked(WorldView view) {
    if (!(view instanceof OpenedWorld opened)
        || opened.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new IllegalArgumentException("Expected a validated world.");
    }
    return new WorldLayout(opened);
  }

  /// The original accept journal names paths that cannot be replayed in this world.
  public void checkSolveAcceptance() throws Invalid {
    AcceptJournal.checkPending(root());
  }

  /// Both formats must wait for conversion or undo recovery, including sibling cleanup.
  public static void checkFence(Path root) throws Invalid {
    OpenedWorld.checkFence(root);
  }

  /// Refuse competing original files when a converted world already exists.
  public static void checkOriginal(Path root) throws Invalid {
    OpenedWorld.checkOriginal(root);
  }
}
