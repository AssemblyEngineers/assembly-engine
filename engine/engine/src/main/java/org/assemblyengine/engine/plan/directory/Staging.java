package org.assemblyengine.engine.plan.directory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.PositionJson;

/// How a plan made with `--stage` is split into stages: the most cells a stage holds and the count
/// of consecutive units of each stage, in stage order, as `stages.json` records them. A unit that
/// fits in no stage refuses the split with `AE5260`.
///
/// @param maxCells the number `--stage` gave
/// @param stages the count of units of each stage
public record Staging(int maxCells, List<Integer> stages) {
  /// The least number `--stage` takes.
  public static final int MIN_CELLS = 1;

  /// The greatest number `--stage` takes, the most cells a transaction holds.
  public static final int MAX_CELLS = 2_000_000;

  /// The most request bytes a stage has: 63 MiB, which leaves 1 MiB of the 64 MiB body to the
  /// members of a request beside its units.
  public static final long MAX_REQUEST_BYTES = 66_060_288L;

  public static final String FILE = "stages.json";

  /// Copies the stages into an index of their unit boundaries.
  public Staging {
    stages = new PlanCellLayout.StageOffsets(stages);
  }

  PlanCellLayout.StageOffsets offsets() {
    return (PlanCellLayout.StageOffsets) stages;
  }

  /// Splits the units, in their order, into stages that each take as many of the units that follow
  /// the stage before as fit in `maxCells` cells and in [#MAX_REQUEST_BYTES] request bytes. A unit
  /// of more cells than `maxCells` refuses the split as `unit_cells`, and otherwise one of more
  /// request bytes than fit on its own as `unit_bytes`.
  public static Outcome<Staging> split(int maxCells, List<List<WriteCell>> units) {
    return split(maxCells, MAX_REQUEST_BYTES, units);
  }

  /// Splits the units as [#split(int, List)] does, with `maxBytes` as the most request bytes a
  /// stage has, which a test sets low so that it needs no payload of 63 MiB.
  public static Outcome<Staging> split(int maxCells, long maxBytes, List<List<WriteCell>> units) {
    for (List<WriteCell> unit : units) {
      if (unit.size() > maxCells) {
        return new Outcome.Refused<>(
            List.of(
                new Finding.Named(
                    Code.PLAN_STAGE, Cause.UNIT_CELLS, Place.NONE, String.valueOf(maxCells))));
      }
    }

    var bytes = new ArrayList<Long>(units.size());
    for (List<WriteCell> unit : units) {
      long size = unitBytes(unit);
      // A stage of one unit is the array that holds it: `[` and `]` around the unit's bytes.
      if (2 + size > maxBytes) {
        return new Outcome.Refused<>(
            List.of(
                new Finding.Named(
                    Code.PLAN_STAGE, Cause.UNIT_BYTES, Place.NONE, String.valueOf(maxCells))));
      }
      bytes.add(size);
    }

    var stages = new ArrayList<Integer>();
    int count = 0;
    long cells = 0;
    long stageBytes = 0;

    for (int i = 0; i < units.size(); i++) {
      int unitCells = units.get(i).size();
      long unitBytes = bytes.get(i);
      // The unit after the first of a stage adds a comma before it.
      if (count > 0 && (cells + unitCells > maxCells || stageBytes + 1 + unitBytes > maxBytes)) {
        stages.add(count);
        count = 0;
      }

      if (count == 0) {
        cells = unitCells;
        stageBytes = 2 + unitBytes;
      } else {
        cells += unitCells;
        stageBytes += 1 + unitBytes;
      }
      count++;
    }

    if (count > 0) {
      stages.add(count);
    }

    return new Outcome.Done<>(new Staging(maxCells, stages));
  }

  /// The bytes of `stages.json`.
  public byte[] bytes() {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("max_cells", new JsonInteger(maxCells));
    members.put(
        "stages",
        new JsonArray(stages.stream().map(count -> (JsonValue) new JsonInteger(count)).toList()));

    return CanonicalJson.write(new JsonObject(members));
  }

  /// The length of the canonical JSON of the array of a unit's request cells, each
  /// `{"at":[x,y,z],"expect":from,"write":to}`.
  private static long unitBytes(List<WriteCell> unit) {
    // `[` and `]`, and a comma between each two cells.
    long size = 2 + (unit.size() - 1L);
    for (WriteCell cell : unit) {
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("at", PositionJson.write(cell.at()));
      members.put("expect", Contents.write(cell.from()));
      members.put("write", Contents.write(cell.to()));

      size += CanonicalJson.write(new JsonObject(members)).length;
    }

    return size;
  }
}
