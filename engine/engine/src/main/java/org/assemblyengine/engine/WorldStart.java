package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.sync.ServersFile;

/// How far the world around a folder has come on the way to its first plan, for a caller that says
/// what to do next. Looking loads no extension, contacts no server and writes nothing.
public sealed interface WorldStart {
  /// Neither the folder nor one above it holds a world.
  record None() implements WorldStart {}

  /// There is a world, or a site to convert, and it cannot be opened.
  ///
  /// @param reason why, as every command that needs the world says it
  record Refused(WorldView.Invalid reason) implements WorldStart {}

  /// The world opens.
  ///
  /// @param world the world's name
  /// @param assembly the name of its assembly
  /// @param server whether its `servers.json` names a server that serves it
  /// @param snapshot whether a snapshot is stored
  /// @param registry whether a registry dump is stored
  record Opened(String world, String assembly, boolean server, boolean snapshot, boolean registry)
      implements WorldStart {}

  /// Looks at the world that encloses the folder.
  static WorldStart of(Path directory) {
    try {
      if (!OpenedWorld.isEnclosed(directory)) return new None();
      OpenedWorld world = OpenedWorld.discover(directory);
      return new Opened(
          world.world(),
          world.assembly(),
          ServersFile.hasServer(world.root()),
          StoredKind.SNAPSHOT.isStored(world),
          StoredKind.REGISTRY.isStored(world));
    } catch (WorldView.Invalid refused) {
      return new Refused(refused);
    } catch (IOException _) {
      // The message of a denied read is only a path, so this is what the commands say instead.
      return new Refused(new WorldView.Invalid(".", "Could not open the world."));
    }
  }
}
