package org.assemblyengine.engine.apply;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;

/// Supplies the snapshot and transaction answers of a scripted live server.
final class RollbackLiveReplies {
  static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  static final String STONE = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
  static final String COBBLESTONE = "{\"block\":\"minecraft:cobblestone\",\"properties\":{}}";
  static final String PLANKS = "{\"block\":\"minecraft:oak_planks\",\"properties\":{}}";

  private static final int LAYER = 256;
  private static final int HEIGHT = 384;
  private static final int MIN_Y = -64;

  private RollbackLiveReplies() {}

  // The chunk (0, 0) of the overworld, air but for the contents given at x 0, 1, 2 and so on of
  // the row at y 0 and z 0.
  static Reply snapshot(String... row) {
    var contents = new LinkedHashMap<Position, String>();
    for (int x = 0; x < row.length; x++) {
      contents.put(new Position(x, 0, 0), row[x]);
    }

    return world(contents);
  }

  // The chunk (0, 0) of the overworld, air but for the contents at the positions given.
  static Reply world(Map<Position, String> contents) {
    var palette = new ArrayList<>(List.of(AIR));
    var cells = new int[HEIGHT * LAYER];
    for (Map.Entry<Position, String> entry : contents.entrySet()) {
      if (!palette.contains(entry.getValue())) {
        palette.add(entry.getValue());
      }

      Position at = entry.getKey();
      cells[(int) ((at.y() - MIN_Y) * LAYER + at.z() * 16 + at.x())] =
          palette.indexOf(entry.getValue());
    }

    var runs = new ArrayList<String>();
    int start = 0;
    for (int cell = 1; cell <= cells.length; cell++) {
      if (cell == cells.length || cells[cell] != cells[start]) {
        runs.add(cells[start] + "," + (cell - start));
        start = cell;
      }
    }

    return new Reply(
        200,
        chunk(
            "\"palette\":["
                + String.join(",", palette)
                + "],\"runs\":["
                + String.join(",", runs)
                + "],\"status\":\"ok\""));
  }

  static String chunk(String members) {
    return "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{\"chunk\":[0,0],"
        + members
        + "}],\"dimension\":\"minecraft:overworld\",\"height\":384,\"min_y\":-64,\"tick\":1728000}";
  }

  // The answer of the mod for a key, the state of a transaction of the cells given, naming the body
  // last posted to it.
  private static Reply answer(int status, String key, long cells, long written, Progress progress) {
    var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
    var state = new TransactionState(key, request, cells, written, progress);
    return new Reply(status, new String(state.toBytes(), StandardCharsets.UTF_8));
  }

  static Reply queued(String key, long cells) {
    return answer(202, key, cells, 0, new Progress.Queued());
  }

  static Reply failed(String key, long cells, FailureCode code, Position place) {
    var failure = new Failure(code, "It failed.", List.of(new Place.AtCell(place)), 0);
    return answer(200, key, cells, 0, new Progress.Failed(failure, 1, List.of()));
  }

  static Reply done(String key, long cells) {
    return answer(200, key, cells, cells, new Progress.Done(1728005));
  }
}
