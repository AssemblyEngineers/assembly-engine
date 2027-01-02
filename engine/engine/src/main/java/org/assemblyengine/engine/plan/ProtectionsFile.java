package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.StoreLocks;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// The site's protections file, `.ae/protections.json`, which `ae plan` writes from the site's
/// `protection` blocks and `ae apply` reads, never the design files. It names the site by its
/// `site` block, which is how a server that holds the lists of several sites tells them apart.
public final class ProtectionsFile {
  /// Where the file is, relative to the site, with `/` between names.
  public static final String PATH = ".ae/protections.json";

  private static final List<String> MEMBERS = List.of("protections", "site");
  private static final List<String> BOX_MEMBERS = List.of("dimension", "max", "min");
  // The name of a `site` block, no longer than the protocol allows a site id to be.
  private static final Pattern SITE_NAME = Pattern.compile("[a-z][a-z0-9_]{0,4095}");
  private static final String SITE_NAME_RULE =
      "must be a name of 1 to 4096 lowercase letters, digits and underscores that starts with a"
          + " letter";

  private ProtectionsFile() {}

  /// What the file holds.
  ///
  /// @param site the name of the site's `site` block
  /// @param boxes the site's protections that let no element through, in ascending order of their
  ///   `min` corner's y, then z, then x
  public record Content(String site, List<Box> boxes) {
    /// Copies the boxes.
    public Content {
      boxes = List.copyOf(boxes);
    }
  }

  /// The bytes of the file for a compiled site: canonical JSON with the name of the site's `site`
  /// block and, in the order the site holds them, the protections a server can enforce.
  static byte[] of(Site site) {
    var boxes = new ArrayList<JsonValue>();
    for (var box : site.publishedProtections()) {
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("dimension", new JsonString(site.dimension()));
      members.put("max", PositionJson.write(box.max()));
      members.put("min", PositionJson.write(box.min()));
      boxes.add(new JsonObject(members));
    }

    var root = new LinkedHashMap<String, JsonValue>();
    root.put("protections", new JsonArray(boxes));
    root.put("site", new JsonString(site.name()));

    return CanonicalJson.write(new JsonObject(root));
  }

  /// Reads the site's file and checks its members, the name of its site and the order of its boxes,
  /// and that no two of its boxes share a cell, which the language guarantees of the blocks it is
  /// written from.
  public static Reading<Content> read(Path site) throws EngineIoException {
    return read(site, null, PATH);
  }

  /// The world name is the server's protection identity, including after conversion.
  public static Reading<Content> read(WorldView layout) throws EngineIoException {
    if (layout instanceof OpenedWorld world
        && world.features().contains(WorldFormat.SHARED_CLAIMS)) {
      try {
        var shares = new SharedPublication(world, FileDurability.SYSTEM).readCommitted();
        return new Reading.Accepted<>(shares.serverList());
      } catch (IOException failure) {
        return refused(
            Cause.INVALID_RECORD, "Cannot read shared protections. " + failure.getMessage());
      }
    }
    return read(layout.root(), layout, layout.store().getFileName() + "/protections.json");
  }

  /// Checks only the committed file, using the same schema in both namespaces.
  private static Reading<Content> read(Path site, @Nullable WorldView layout, String path)
      throws EngineIoException {
    byte[] bytes;
    try {
      bytes = committedBytes(site, layout, path);
    } catch (NoSuchFileException e) {
      return refused(Cause.MISSING, path + " does not exist");
    } catch (EngineIoException e) {
      throw e;
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the protections", e);
    }

    return parse(path, bytes, layout);
  }

  /// Activation already holds the publication lock. Parse the exact bytes it will replace.
  static Reading<Content> parse(String path, byte[] bytes, @Nullable WorldView layout) {
    JsonValue value;
    switch (CanonicalJson.read(bytes)) {
      case ReadResult.Refused _ -> {
        return refused(Cause.NOT_CANONICAL, path + " is not canonical JSON");
      }
      case ReadResult.Accepted accepted -> value = accepted.value();
    }

    try {
      Tree root = Tree.of(value, Cause.INVALID_MEMBERS, path);
      root.object(MEMBERS, List.of());

      String name = root.member("site").string(SITE_NAME, SITE_NAME_RULE);
      if (layout != null && !name.equals(layout.world())) {
        throw root.member("site").mismatch("must match the world name");
      }
      return new Reading.Accepted<>(new Content(name, boxes(root.member("protections"))));
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
    }
  }

  /// Reads one committed version without creating a lock file at sites that have never published.
  private static byte[] committedBytes(Path site, @Nullable WorldView layout, String path)
      throws IOException {
    if (lockAbsent(site, layout)) {
      // Legacy sites have no lock file. If the first publisher created it during our read, the
      // bytes may be provisional and must be read again under the lock. Publishers keep the lock
      // file in place, so a second absence is enough even if publication starts immediately after.
      try {
        byte[] bytes = Files.readAllBytes(site.resolve(path));
        if (lockAbsent(site, layout)) {
          return bytes;
        }
      } catch (IOException e) {
        if (lockAbsent(site, layout)) {
          throw e;
        }
      }
    }

    try (StoreLocks.Publication lock =
        layout == null ? StoreLocks.readPublication(site) : StoreLocks.readPublication(layout)) {
      var publication =
          layout == null
              ? new PlanPublication(site)
              : new PlanPublication(layout, FileDurability.SYSTEM);
      Path committed = publication.visibleProtections();
      return lock.keeping(Files.readAllBytes(committed));
    }
  }

  private static boolean lockAbsent(Path site, @Nullable WorldView layout) {
    return layout == null
        ? StoreLocks.publicationLockAbsent(site)
        : StoreLocks.publicationLockAbsent(layout);
  }

  private static Reading<Content> refused(Cause cause, String reason) {
    return new Reading.Refused<>(new Refusal(cause, reason));
  }

  /// The boxes of the file's `protections` member, which must be in the order the site holds its
  /// protections and share no cell.
  static List<Box> boxes(Tree protections) {
    List<Tree> listed = protections.array();
    var boxes = new ArrayList<Box>();

    for (Tree node : listed) {
      Tree box = node.object(BOX_MEMBERS, List.of());
      String dimension = box.member("dimension").resourceId();
      Position min = box.member("min").position();
      Position max = box.member("max").position();

      if (!(min.x() <= max.x() && min.y() <= max.y() && min.z() <= max.z())) {
        throw box.mismatch("must have a min that exceeds its max on no axis");
      }

      for (Box other : boxes) {
        if (overlaps(other, dimension, min, max)) {
          throw box.mismatch("must share no cell with another box");
        }
      }

      if (!boxes.isEmpty()) {
        if (!ascending(boxes.getLast().min(), min)) {
          throw box.mismatch("must come after the box before it by y, z, x");
        }
      }

      boxes.add(new Box(dimension, min, max));
    }

    return boxes;
  }

  /// Whether the box shares a cell with the box in the dimension from `min` to `max`.
  private static boolean overlaps(Box box, String dimension, Position min, Position max) {
    return box.dimension().equals(dimension)
        && box.min().x() <= max.x()
        && min.x() <= box.max().x()
        && box.min().y() <= max.y()
        && min.y() <= box.max().y()
        && box.min().z() <= max.z()
        && min.z() <= box.max().z();
  }

  /// Whether `after` comes strictly after `before` by y, then z, then x.
  private static boolean ascending(Position before, Position after) {
    if (before.y() != after.y()) {
      return before.y() < after.y();
    }

    if (before.z() != after.z()) {
      return before.z() < after.z();
    }

    return before.x() < after.x();
  }
}
