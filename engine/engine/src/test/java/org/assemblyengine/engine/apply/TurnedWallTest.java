package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ShapingGame.restoresAFaultAfterAnyUnit;
import static org.assemblyengine.engine.apply.ShapingGame.wall;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how requests mask a wall's post for each protocol, with the vanilla pack: a run of joined
/// walls changed in place, where the game raises or lowers a post before its cell's turn.
class TurnedWallTest {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  // A run from west to east whose middle wall has no post, and the cell south of the middle.
  private static final Position WEST = new Position(4, 1, 5);
  private static final Position MIDDLE = new Position(5, 1, 5);
  private static final Position EAST = new Position(6, 1, 5);
  private static final Position SOUTH = new Position(5, 1, 6);

  private static final Content WEST_END = wall("cobblestone", true, "east");
  private static final Content EAST_END = wall("cobblestone", true, "west");

  @TempDir Path site;
  private Families families;

  @BeforeEach
  void lockThePack() throws IOException {
    new RollbackSite(site).lockVanilla();
    families = ((Outcome.Done<Families>) ComponentRegistry.read(site)).value();
  }

  private static Map<Position, Content> run() {
    var walls = new LinkedHashMap<Position, Content>();
    walls.put(WEST, WEST_END);
    walls.put(MIDDLE, wall("cobblestone", false, "east", "west"));
    walls.put(EAST, EAST_END);

    return walls;
  }

  // The run turned south at its middle.
  private static Map<Position, Content> turnedRun() {
    var walls = new LinkedHashMap<Position, Content>();
    walls.put(MIDDLE, wall("cobblestone", true, "east", "south"));
    walls.put(EAST, EAST_END);
    walls.put(SOUTH, wall("cobblestone", true, "north"));

    return walls;
  }

  private static List<Cell> turning() {
    return List.of(
        new Cell(WEST, WEST_END, AIR),
        new Cell(MIDDLE, run().get(MIDDLE), turnedRun().get(MIDDLE)),
        new Cell(SOUTH, AIR, turnedRun().get(SOUTH)));
  }

  // The request of an apply of the turn, each cell a unit of its own.
  private StoredReceipt apply(RequestMasks.Form form) throws IOException {
    var units = turning().stream().map(List::of).toList();
    var masks = Fidelity.masks(families.families(), units, form);

    return new RollbackReceipts(site)
        .doneReceipt(id ->
            new TransactionRequest(
                RollbackReceipts.PLAN + ":" + id, "minecraft:overworld", 1728600, masks, units));
  }

  @Test
  void failsAtThePostThatAnEarlierWriteRaisedOnAModThatTakesNoPredicted() throws IOException {
    var game = new ShapingGame(run());
    TransactionRequest request =
        new ReceiptStore(site).request(apply(RequestMasks.Form.WITHOUT_PREDICTED));

    assertEquals(Optional.of(MIDDLE), game.run(request));
    assertEquals(run(), game.world());
  }

  @Test
  void turnsARunOfJoinedWallsInPlaceAndRollsItBack() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = apply(RequestMasks.Form.PREDICTING);
    var game = new ShapingGame(run());
    assertEquals(run(), new ShapingGame(run()).settle().world());
    TransactionRequest request = store.request(applied);

    assertEquals(Optional.empty(), game.run(request));
    assertEquals(turnedRun(), game.world());

    StoredReceipt rolledBack =
        store.prepareRollback(
            applied,
            "sandbox",
            1728600,
            Fidelity.posts(families.families()),
            Fidelity.corners(families.families()),
            RequestMasks.Form.PREDICTING,
            new ReceiptStore.RollbackExtras(List.of(), new ReceiptStore.Review(Optional.empty())));
    TransactionRequest rollback = store.request(rolledBack);

    assertEquals(Optional.empty(), game.run(rollback));
    assertEquals(run(), game.world());
    restoresAFaultAfterAnyUnit(run(), request);
    restoresAFaultAfterAnyUnit(turnedRun(), rollback);
  }
}
