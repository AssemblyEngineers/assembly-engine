package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.solve.SolveInputs.Query;

/// What one solve was told of the world, which its context records as the distinct answers and the
/// cells as vertical runs. A long structure asks about millions of cells, nearly all of them told
/// the same few things, so each cell is held as the number of its answers and not as the answers.
public final class WorldReads {
  /// The most cells a record names, which bounds what a later compile asks of its world.
  public static final int MAX_CELLS = 67_108_864;

  private static final int SECTION = 16;
  private static final JsonObject UNREAD = new JsonObject(Map.of());

  private final int maxCells;
  private final NavigableMap<Section, int[]> sections = new TreeMap<>();
  // The distinct answers of a cell. A section holds one more than an index here, and 0 for a cell
  // that was not asked about.
  private final List<JsonObject> entries = new ArrayList<>();
  private final Map<JsonObject, Integer> numbers = new LinkedHashMap<>();
  private long cells;

  /// A record without reads.
  public WorldReads() {
    this(MAX_CELLS);
  }

  WorldReads(int maxCells) {
    this.maxCells = maxCells;
  }

  /// Sixteen cells of one column, ordered as the record orders its runs.
  private record Section(int x, int z, int index) implements Comparable<Section> {
    @Override
    public int compareTo(Section other) {
      int order = Integer.compare(x, other.x);
      if (order == 0) order = Integer.compare(z, other.z);
      return order == 0 ? Integer.compare(index, other.index) : order;
    }
  }

  /// Keeps the first answer to a question, and works it out only for a question not asked before.
  ///
  /// @param answer the value the record holds for the question, null for an unknown cell
  public synchronized void record(Query query, Supplier<JsonValue> answer) {
    var section = new Section(query.x(), query.z(), Math.floorDiv(query.y(), SECTION));
    int[] held = sections.computeIfAbsent(section, _ -> new int[SECTION]);
    int at = Math.floorMod(query.y(), SECTION);
    JsonObject before = held[at] == 0 ? UNREAD : entries.get(held[at] - 1);
    if (before.members().containsKey(query.read().wire)) return;

    if (held[at] == 0) cells++;
    var members = new LinkedHashMap<>(before.members());
    members.put(query.read().wire, answer.get());
    held[at] = numbers.computeIfAbsent(new JsonObject(members), this::number);
  }

  private int number(JsonObject entry) {
    entries.add(entry);
    return entries.size();
  }

  /// Whether no cell was asked about.
  public synchronized boolean isEmpty() {
    return cells == 0;
  }

  /// The `world` member of a context.
  ///
  /// @throws IllegalArgumentException when the solve read more cells than a record can name
  public synchronized JsonObject encode() {
    if (cells > maxCells) {
      throw new IllegalArgumentException(
          String.format(Locale.ROOT, "a solve reads at most %,d cells", maxCells));
    }

    var runs = new Runs(entries);
    for (var section : sections.entrySet()) {
      int[] held = section.getValue();
      int bottom = section.getKey().index() * SECTION;
      for (int at = 0; at < SECTION; at++) {
        if (held[at] != 0) {
          runs.add(section.getKey().x(), section.getKey().z(), bottom + at, held[at]);
        }
      }
    }
    return runs.encoded();
  }

  /// Joins cells that arrive in the order of the record into runs, and lists the entries in the
  /// order in which the runs first use them.
  private static final class Runs {
    private final List<JsonObject> entries;
    // One more than the place of each entry in the written list, 0 until a run uses it.
    private final int[] places;
    private final List<JsonValue> cells = new ArrayList<>();
    private final List<JsonValue> runs = new ArrayList<>();
    // The open run, of which there is none while the count is 0.
    private int x;
    private int z;
    private int y;
    private int count;
    private int number;

    Runs(List<JsonObject> entries) {
      this.entries = entries;
      this.places = new int[entries.size()];
    }

    /// Takes the next cell, which lengthens the open run or closes it and opens another.
    void add(int x, int z, int y, int number) {
      if (count > 0
          && x == this.x
          && z == this.z
          && number == this.number
          && y == (long) this.y + count) {
        count++;
        return;
      }

      close();
      this.x = x;
      this.z = z;
      this.y = y;
      this.number = number;
      count = 1;
    }

    /// Writes the open run, and lists its entry if no run before it used it.
    private void close() {
      if (count == 0) return;
      int entry = number - 1;
      if (places[entry] == 0) {
        cells.add(entries.get(entry));
        places[entry] = cells.size();
      }
      var run =
          List.<JsonValue>of(
              JsonInteger.of(x),
              JsonInteger.of(z),
              JsonInteger.of(y),
              JsonInteger.of(count),
              JsonInteger.of(places[entry] - 1));
      runs.add(new JsonArray(run));
      count = 0;
    }

    JsonObject encoded() {
      close();
      return new JsonObject(Map.of("cells", new JsonArray(cells), "runs", new JsonArray(runs)));
    }
  }
}
