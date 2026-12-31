package org.assemblyengine.engine.world;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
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
import org.assemblyengine.engine.layout.WorldView.Invalid;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;

/// The checked inputs for a new world with one assembly.
public record WorldCreation(String world, String assembly, String dimension, Box bounds) {
  /// Validate the names before using them in a header or a path.
  public WorldCreation {
    new Name(world);
    OpenedWorld.checkAssemblyName(assembly);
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
    var created = new ArrayList<Created>();
    String path = ".ae-world";
    try {
      created.add(Created.claim(Files.createDirectory(root.resolve(path))));
      path = assembly;
      created.add(Created.claim(Files.createDirectory(root.resolve(path))));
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

  /// Keep the exclusive handle through the write so a replacement cannot receive our bytes.
  private static void write(List<Created> created, Path file, byte[] bytes) throws IOException {
    try (var out =
        Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      created.add(Created.claim(file));
      out.write(bytes);
    }
  }

  /// Retain the original identity until publication, even for a partially written file.
  record Created(Path path, BasicFileAttributes original) {
    static Created claim(Path path) throws IOException {
      return new Created(
          path, Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
    }

    /// A path alone cannot identify a file after a concurrent replacement.
    void remove() throws IOException {
      if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return;
      var current =
          Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      Object key = original.fileKey();
      if (key == null
          || !key.equals(current.fileKey())
          || !original.creationTime().equals(current.creationTime())) {
        throw new IOException("Cannot verify ownership of the created path.");
      }
      Files.delete(path);
    }
  }

  /// Never walk the directory on cleanup. A concurrent addition must survive.
  static void removeCreated(Path root, List<Created> created) throws IOException {
    EngineIoException first = null;
    for (Created entry : created.reversed()) {
      try {
        entry.remove();
      } catch (IOException failure) {
        var cleanup =
            new EngineIoException(
                root.relativize(entry.path()).toString(), "cleaning up failed creation", failure);
        if (first == null) first = cleanup;
        else first.addSuppressed(cleanup);
      }
    }
    if (first != null) throw first;
  }
}
