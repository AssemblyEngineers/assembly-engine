package org.assemblyengine.engine.world;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.HeaderWriter;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldView.Invalid;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;

/// The checked inputs for a new world with one assembly.
public record WorldCreation(String world, String assembly, String dimension, Box bounds) {
  /// Validate the names before using them in a header or a path.
  public WorldCreation {
    new Name(world);
    ElementScope.of(assembly);
    Objects.requireNonNull(bounds);
    if (!ResourceLocation.isValid(dimension)) {
      throw new IllegalArgumentException("Invalid dimension.");
    }
  }

  /// Reserve the store first so simultaneous creators cannot both publish a world.
  public void create(Path directory) throws IOException {
    byte[] worldHeader = HeaderWriter.canonical("world.ae", HeaderWriter.world(world, List.of()));
    byte[] assemblyHeader =
        HeaderWriter.canonical(
            assembly + "/assembly.ae", HeaderWriter.assembly(assembly, dimension, bounds));
    Path root = OpenedWorld.requireNew(directory, assembly);
    var created = new ArrayList<Path>();
    String path = ".ae-world";
    try {
      created.add(Files.createDirectory(root.resolve(path)));
      path = assembly;
      created.add(Files.createDirectory(root.resolve(path)));
      path = ".ae-world/format.json";
      write(created, root.resolve(path), format());
      path = assembly + "/assembly.ae";
      write(created, root.resolve(path), assemblyHeader);
      path = "world.ae";
      write(created, root.resolve(path), worldHeader);
    } catch (IOException failure) {
      removeCreated(root, created);
      if (failure instanceof FileAlreadyExistsException) {
        throw new Invalid(path, "Path already exists.");
      }
      throw new EngineIoException(path, "creating the world", failure);
    }
  }

  /// The new store has no legacy record or optional features.
  private byte[] format() {
    return CanonicalJson.write(
        new JsonObject(
            Map.of(
                "features", new JsonArray(List.of()),
                "format", new JsonInteger(2),
                "world", new JsonString(world))));
  }

  /// Record the exclusive claim before writing so a short write is also cleaned up.
  private static void write(List<Path> created, Path file, byte[] bytes) throws IOException {
    created.add(Files.createFile(file));
    Files.write(file, bytes, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
  }

  /// Never walk the directory on cleanup. A concurrent addition must survive.
  private static void removeCreated(Path root, List<Path> created) throws IOException {
    EngineIoException first = null;
    for (Path path : created.reversed()) {
      try {
        Files.deleteIfExists(path);
      } catch (IOException failure) {
        var cleanup =
            new EngineIoException(
                root.relativize(path).toString(), "cleaning up failed creation", failure);
        if (first == null) first = cleanup;
        else first.addSuppressed(cleanup);
      }
    }
    if (first != null) throw first;
  }
}
