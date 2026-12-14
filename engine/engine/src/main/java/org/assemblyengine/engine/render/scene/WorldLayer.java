package org.assemblyengine.engine.render.scene;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.engine.render.raster.CellBiomes;
import org.assemblyengine.engine.render.raster.Looks;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;

/// The world layer of a scene: the cells of a snapshot as its view gives them, whichever of its
/// stored files holds each chunk. A cell has the content its chunk gives it when the chunk is `ok`
/// and the cell is within the snapshot's height, and no content otherwise, which is unknown and
/// never air. Every quad of the layer has the mark 0.
final class WorldLayer implements SceneLayer {
  // The columns along each edge of a tile, and the cells along each edge of a chunk.
  private static final int COLUMNS = 64;
  private static final int CHUNK = 16;
  private static final int WORLD = 0;

  private final SnapshotView view;
  private final SceneDrawings drawings;
  private final long minY;
  private final long height;

  /// The layer of the snapshot, every cell in the plains.
  WorldLayer(SnapshotTiles snapshot) {
    this(snapshot, new SceneDrawings(Map.of()));
  }

  /// The layer of the snapshot, each cell carrying the biomes its drawing needs of the colors the
  /// drawings give.
  WorldLayer(SnapshotTiles snapshot, SceneDrawings drawings) {
    this.view = new SnapshotView(snapshot);
    this.drawings = drawings;
    this.minY = snapshot.minY();
    this.height = snapshot.height();
  }

  @Override
  public Optional<SceneItem> at(int x, int y, int z) {
    return item(x, y, z);
  }

  @Override
  public void cells(int tx, int tz, Visitor visitor) {
    int west = COLUMNS * tx;
    int north = COLUMNS * tz;

    for (long y = minY; y < minY + height; y++) {
      for (int z = north; z < north + COLUMNS; z++) {
        for (int x = west; x < west + COLUMNS; x++) {
          Optional<SceneItem> item = item(x, (int) y, z);
          if (item.isPresent()) {
            visitor.visit(x, (int) y, z, item.get());
          }
        }
      }
    }
  }

  /// The count of the cells of a tile's columns within the snapshot's height that have no content.
  /// An `ok` chunk gives every cell of its column within the height a content, so a column's cells
  /// are either all known or all unknown.
  long unknown(int tx, int tz) {
    long unknown = 0;
    long top = minY + height - 1;

    for (long cz = (long) COLUMNS * tz; cz < (long) COLUMNS * tz + COLUMNS; cz += CHUNK) {
      for (long cx = (long) COLUMNS * tx; cx < (long) COLUMNS * tx + COLUMNS; cx += CHUNK) {
        var column =
            new Box(new Position(cx, minY, cz), new Position(cx + CHUNK - 1, top, cz + CHUNK - 1));
        unknown += view.knows(column) ? 0 : (long) CHUNK * CHUNK * height;
      }
    }

    return unknown;
  }

  private Optional<SceneItem> item(int x, int y, int z) {
    Optional<Content> content = view.read(new Position(x, y, z));
    return content.map(found -> block(found, x, y, z));
  }

  /// A cell with its content and, when the biome decides how it is drawn, the biomes of the cell
  /// and the cell below it.
  private SceneItem block(Content content, int x, int y, int z) {
    Looks.Need need = drawings.need(content);
    if (need == Looks.Need.NONE) {
      return new SceneItem.Block(content, WORLD);
    }

    Optional<String> below =
        need == Looks.Need.OWN_AND_BELOW
            ? view.biomeAt(new Position(x, y - 1L, z))
            : Optional.empty();
    var biomes = new CellBiomes(view.biomeAt(new Position(x, y, z)), below);
    return new SceneItem.Block(content, WORLD, biomes);
  }
}
