package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.conversion.evidence.AcceptJournal;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;

/// A selected assembly validated against its headers and store declaration.
public final class WorldLayout extends WorldView {
  private final OpenedWorld opened;

  private WorldLayout(OpenedWorld opened) {
    super(opened);
    this.opened = opened;
  }

  /// A shared compile must validate captured yield rules against the original inventory.
  WorldView compileView() {
    return features().contains(WorldFormat.SHARED_CLAIMS) ? opened : this;
  }

  /// Finds the enclosing root without treating a lock or a store as a header.
  public static WorldLayout discover(Path directory) throws IOException {
    return new WorldLayout(OpenedWorld.discover(directory));
  }

  /// Preserve the ordinary layout and its command-specific name diagnostics. A shared world
  /// requires an exact selection, even from inside a different assembly.
  public static WorldView discoverAssembly(Path directory, String assembly) throws IOException {
    var views = OpenedWorld.discoverAll(directory);
    var first = views.getFirst();
    if (!first.features().contains(WorldFormat.SHARED_CLAIMS)) return new WorldLayout(first);
    return OpenedWorld.selectAssembly(views, assembly);
  }

  /// Settlement acts on the world independently of the assembly that started the publication.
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
    } catch (Invalid interrupted) {
      return interrupted.path().equals(OpenedWorld.ACTIVATION)
          ? Optional.of(interrupted)
          : Optional.empty();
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

  /// Solving needs the selected editor inputs and job store. Ordinary publication still requires an
  /// ordinary declaration, and a caller-supplied subclass cannot establish this scope.
  public static WorldLayout forSolve(WorldView view) {
    if (view instanceof WorldLayout ordinary) return ordinary;
    if (view instanceof OpenedWorld opened
        && opened.features().contains(WorldFormat.SHARED_CLAIMS)) {
      return new WorldLayout(opened);
    }
    throw new IllegalArgumentException("Expected a validated world.");
  }

  /// A worker receives the checked source paths rather than an independent assembly argument.
  public static WorldLayout capturedForSolve(Path root, Set<String> sources) throws IOException {
    return new WorldLayout(OpenedWorld.readCapture(root, sources));
  }

  /// A ledger or review must reopen the same assembly at the exact root. An ordinary command that
  /// crossed activation must still refuse the new declaration.
  public WorldLayout reopenForSolve(Path root) throws IOException {
    if (!features().contains(WorldFormat.SHARED_CLAIMS)) return open(root);
    var current = OpenedWorld.readAssembly(root, assembly());
    if (!current.world().equals(world())
        || !current.features().equals(features())
        || !current.legacyHistory().equals(legacyHistory())
        || !current.designPaths().equals(designPaths())) {
      throw new Invalid(
          ".ae-world/format.json", "The world declaration changed. Reopen the world.");
    }
    return new WorldLayout(current);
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
