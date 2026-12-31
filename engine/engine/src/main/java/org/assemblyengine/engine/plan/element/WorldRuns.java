package org.assemblyengine.engine.plan.element;

import static org.assemblyengine.engine.plan.element.SolvedData.invalid;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.WorldReads;
import org.assemblyengine.sync.protocol.Content.Plain;
import org.jspecify.annotations.Nullable;

/// The world reads of a context that records each distinct answer once and the cells as vertical
/// runs. The record is checked to its end before the first question, so that one which is broken or
/// too large costs the world nothing. The runs are then read from the file's bytes a second time,
/// so that none of them is kept.
final class WorldRuns {
  /// Whether the world still answers one question about a cell as the solver was told.
  @FunctionalInterface
  private interface Question {
    /// Asks the question at one cell.
    boolean holds(CapturedWorld world, int x, int y, int z);
  }

  /// The cells of one column, from `y` upward, that were all told the same entry.
  private record Run(int x, int z, int y, int count, int entry) {
    long top() {
      return (long) y + count - 1;
    }

    /// Whether this run can stand after the other: later in the order by x, z and y, sharing no
    /// cell with it, and not one that should have been part of it.
    boolean follows(Run other) {
      if (x != other.x) return x > other.x;
      if (z != other.z) return z > other.z;
      long next = other.top() + 1;
      return y > next || (y == next && entry != other.entry);
    }
  }

  private final byte[] file;
  private final int runsStart;
  private final int runsEnd;
  private final List<List<Question>> entries;

  /// A checked record: where in the file its runs are and what each entry asks.
  private WorldRuns(byte[] file, int runsStart, int runsEnd, List<List<Question>> entries) {
    this.file = file;
    this.runsStart = runsStart;
    this.runsEnd = runsEnd;
    this.entries = entries;
  }

  /// Checks a whole record, whose opening brace the caller has consumed.
  static WorldRuns read(byte[] file, CanonicalStream input) throws NotCanonical {
    try {
      List<List<Question>> entries = entries(file, input);
      open(input, "runs");
      int start = input.offset() - 1;
      checkRuns(input, entries.size());
      int end = input.offset();
      require(input, Token.END_OBJECT);
      return new WorldRuns(file, start, end, entries);
    } catch (IllegalArgumentException | ClassCastException malformed) {
      throw new SolvedData.InvalidContext(malformed);
    }
  }

  /// Every entry is used by a run, so a record without entries has no run either.
  boolean isEmpty() {
    return entries.isEmpty();
  }

  /// Rebase the checked offsets onto the review's private copy of the same bytes.
  WorldRuns onCopy(byte[] copy) {
    return new WorldRuns(copy, runsStart, runsEnd, entries);
  }

  /// Asks the world what the record names, up to the first answer that differs.
  WorldObservations.Comparison compare(@Nullable CapturedWorld world) throws NotCanonical {
    if (world == null) return WorldObservations.Comparison.MATCH;
    var input = CanonicalJson.stream(file, runsStart, runsEnd - runsStart);
    require(input, Token.START_ARRAY);
    for (Token token = input.next(); token != Token.END_ARRAY; token = input.next()) {
      if (!holds(world, run(input, token))) return WorldObservations.Comparison.STALE;
    }
    return WorldObservations.Comparison.MATCH;
  }

  /// Whether every cell of the run still answers what its entry says, asking from the bottom up.
  private boolean holds(CapturedWorld world, Run run) {
    List<Question> questions = entries.get(run.entry());
    for (long y = run.y(); y <= run.top(); y++) {
      for (Question question : questions) {
        if (!question.holds(world, run.x(), (int) y, run.z())) return false;
      }
    }
    return true;
  }

  /// The entries in the order of their list, which holds no entry twice. They are told apart by
  /// their text, of which canonical JSON has one for each value. A file can be made of entries that
  /// share one hash code, and a hashed set stays quick on those only when it can sort them, as it
  /// can strings.
  private static List<List<Question>> entries(byte[] file, CanonicalStream input)
      throws NotCanonical {
    open(input, "cells");
    var seen = new LinkedHashSet<String>();
    var entries = new ArrayList<List<Question>>();
    for (Token token = input.next(); token != Token.END_ARRAY; token = input.next()) {
      if (token != Token.START_OBJECT) throw invalid();
      int start = input.offset() - 1;
      JsonValue entry = input.value();
      var text = new String(file, start, input.offset() - start, StandardCharsets.UTF_8);
      if (!seen.add(text)) throw invalid();
      entries.add(questions((JsonObject) entry));
    }
    return entries;
  }

  /// Checks the order of the runs, the number of their cells and that they use each entry in the
  /// order of the list.
  private static void checkRuns(CanonicalStream input, int entries) throws NotCanonical {
    Run previous = null;
    long cells = 0;
    int used = 0;
    for (Token token = input.next(); token != Token.END_ARRAY; token = input.next()) {
      Run run = run(input, token);
      cells += run.count();
      if (cells > WorldReads.MAX_CELLS) throw invalid();
      if (previous != null && !run.follows(previous)) throw invalid();
      // An entry past the end of the list leaves more used than there are.
      if (run.entry() > used) throw invalid();
      if (run.entry() == used) used++;
      previous = run;
    }
    if (used != entries) throw invalid();
  }

  /// Reads `[x, z, y, count, entry]`, whose opening token the caller has read.
  private static Run run(CanonicalStream input, Token opening) throws NotCanonical {
    if (opening != Token.START_ARRAY) throw invalid();
    var run =
        new Run(
            number(input, Integer.MIN_VALUE, Integer.MAX_VALUE),
            number(input, Integer.MIN_VALUE, Integer.MAX_VALUE),
            number(input, Integer.MIN_VALUE, Integer.MAX_VALUE),
            number(input, 1, WorldReads.MAX_CELLS),
            number(input, 0, Integer.MAX_VALUE));
    require(input, Token.END_ARRAY);
    if (run.top() > Integer.MAX_VALUE) throw invalid();
    return run;
  }

  /// Reads an integer of a run, refusing one outside its range before it is narrowed.
  private static int number(CanonicalStream input, int least, int most) throws NotCanonical {
    require(input, Token.INTEGER);
    long value = input.integer();
    if (value < least || value > most) throw invalid();
    return (int) value;
  }

  /// The questions an entry holds, in the order biome, entity, state.
  private static List<Question> questions(JsonObject entry) {
    var members = entry.members();
    if (members.isEmpty()) throw invalid();
    JsonValue entity = members.get("entity");
    JsonValue state = members.get("state");
    if (entity != null && state != null && (entity == JsonNull.NULL) != (state == JsonNull.NULL))
      throw invalid();

    var questions = new ArrayList<Question>();
    members.forEach((read, answer) ->
        questions.add(
            switch (read) {
              case "biome" -> biome(answer);
              case "entity" -> entity(answer);
              case "state" -> state(answer);
              default -> throw invalid();
            }));
    return questions;
  }

  private static Question biome(JsonValue answer) {
    Optional<String> told =
        answer == JsonNull.NULL ? Optional.empty() : Optional.of(biomeId(answer));
    return (world, x, y, z) -> world.biome(x, y, z).equals(told);
  }

  /// The id of a biome, held to the form the other list of reads requires of it.
  private static String biomeId(JsonValue answer) {
    String id = ((JsonString) answer).value();
    if (id.length() > WorldObservations.MAX_BIOME_ID_LENGTH
        || !WorldObservations.BIOME_ID.matcher(id).matches()) throw invalid();
    return id;
  }

  /// The question of whether a cell holds a block entity, which reads no block.
  private static Question entity(JsonValue answer) {
    Optional<Boolean> told =
        answer == JsonNull.NULL
            ? Optional.empty()
            : Optional.of((JsonBoolean) answer == JsonBoolean.TRUE);
    return (world, x, y, z) -> world.entity(x, y, z).equals(told);
  }

  private static Question state(JsonValue answer) {
    Optional<CapturedWorld.State> told =
        answer == JsonNull.NULL ? Optional.empty() : Optional.of(blockState(answer));
    return (world, x, y, z) -> world.state(x, y, z).equals(told);
  }

  /// Reads `[block, properties]`, refusing an id or a property that no block can have.
  private static CapturedWorld.State blockState(JsonValue answer) {
    List<JsonValue> pair = ((JsonArray) answer).elements();
    if (pair.size() != 2) throw invalid();
    var properties = new LinkedHashMap<String, String>();
    ((JsonObject) pair.getLast())
        .members()
        .forEach((key, value) -> properties.put(key, ((JsonString) value).value()));
    var checked = new Plain(((JsonString) pair.getFirst()).value(), properties);
    return new CapturedWorld.State(checked.block(), checked.properties());
  }

  /// Consumes the key of a member of the record and the bracket that opens its list.
  private static void open(CanonicalStream input, String key) throws NotCanonical {
    require(input, Token.KEY);
    if (!input.string().equals(key)) throw invalid();
    require(input, Token.START_ARRAY);
  }

  private static void require(CanonicalStream input, Token expected) throws NotCanonical {
    if (input.next() != expected) throw invalid();
  }
}
