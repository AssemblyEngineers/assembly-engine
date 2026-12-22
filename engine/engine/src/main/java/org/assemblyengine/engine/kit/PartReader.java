package org.assemblyengine.engine.kit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;

/// Reads the `part` entries, small stamps that name one another with `else`.
final class PartReader {
  private static final List<String> REQUIRED = List.of("cells");
  private static final List<String> OPTIONAL = List.of("else");
  private static final List<String> CELL_KEYS = List.of("at", "role");
  private static final int AT_AXES = 3;

  private PartReader() {}

  /// Judges each part and then the chains their `else` words make.
  static List<Kit.Part> read(Judge judge, List<Block> blocks, Declared declared) {
    List<Kit.Part> parts =
        blocks.stream().flatMap(block -> part(judge, block, declared).stream()).toList();
    loops(judge, blocks);
    return parts;
  }

  /// One part. Two cells of it may not lie at one place.
  private static Optional<Kit.Part> part(Judge judge, Block block, Declared declared) {
    String name = block.name().text();
    Judge.Keys keys = judge.keys(block.body(), REQUIRED, OPTIONAL, block.type().offset());
    var places = new LinkedHashSet<List<Long>>();
    Optional<List<Kit.Cell>> cells =
        Judge.first(
            keys.of("cells"),
            member ->
                judge
                    .records(member)
                    .map(records ->
                        records.stream()
                            .flatMap(record -> cell(judge, record, name, places, declared).stream())
                            .toList()));
    Optional<String> fallback =
        Judge.first(keys.of("else"), member -> fallback(judge, member, declared));

    return cells.map(read -> new Kit.Part(name, read, fallback));
  }

  /// One cell, whose position is taken from its first `at`, the one a repeated key is read by.
  private static Optional<Kit.Cell> cell(
      Judge judge, RecordValue record, String part, Set<List<Long>> places, Declared declared) {
    Judge.Keys keys = judge.keys(record, CELL_KEYS, List.of(), record.offset());
    List<Member> written = keys.of("at");
    Optional<List<Long>> at = Judge.first(written, member -> judge.integers(member, AT_AXES));
    if (at.isPresent() && !places.add(at.orElseThrow())) {
      int offset = written.getFirst().value().offset();
      judge.fault(offset, Code.KIT_PART, Cause.DUPLICATE_CELL, part);
    }
    Optional<String> role = Judge.first(keys.of("role"), member -> role(judge, member, declared));

    return at.flatMap(
        place -> role.map(found -> new Kit.Cell(place.get(0), place.get(1), place.get(2), found)));
  }

  /// The role of a cell, which a brace's name is not.
  private static Optional<String> role(Judge judge, Member member, Declared declared) {
    Optional<String> role = judge.word(member);
    role.filter(word -> !declared.mayBeRole(word))
        .ifPresent(word ->
            judge.fault(member.value().offset(), Code.KIT_NAME, Cause.UNDECLARED_ROLE, word));
    return role;
  }

  /// The part an `else` names.
  private static Optional<String> fallback(Judge judge, Member member, Declared declared) {
    Optional<String> fallback = judge.word(member);
    fallback
        .filter(word -> !declared.parts().contains(word))
        .ifPresent(word ->
            judge.fault(member.value().offset(), Code.KIT_NAME, Cause.UNDECLARED_PART, word));
    return fallback;
  }

  /// A finding for each part that following `else` leads back to, placed at its `else`. A chain is
  /// followed by the first `else` of the first part of each name.
  private static void loops(Judge judge, List<Block> blocks) {
    var next = new LinkedHashMap<String, WordValue>();
    var seen = new LinkedHashSet<String>();
    for (Block block : blocks) {
      if (seen.add(block.name().text())) {
        Judge.written(block.body()).stream()
            .filter(member -> member.name().text().equals("else"))
            .findFirst()
            .ifPresent(member -> {
              if (member.value() instanceof WordValue word) next.put(block.name().text(), word);
            });
      }
    }

    Set<String> looped = looped(next);
    next.forEach((part, word) -> {
      if (looped.contains(part)) {
        judge.fault(word.offset(), Code.KIT_PART, Cause.ELSE_LOOP, part);
      }
    });
  }

  /// The parts that following `else` comes back to, which a part that only leads into a loop is not
  /// among. A walk stops at a part an earlier walk passed, so each part is passed once however long
  /// the chains are.
  private static Set<String> looped(Map<String, WordValue> next) {
    var looped = new LinkedHashSet<String>();
    var passed = new LinkedHashSet<String>();
    for (String start : next.keySet()) {
      var walk = new ArrayList<String>();
      String part = start;
      while (part != null && passed.add(part)) {
        walk.add(part);
        WordValue word = next.get(part);
        part = word == null ? null : word.text();
      }

      // A walk that stops at one of its own parts has gone round a loop from there on. One that
      // stops at an earlier walk's part has not, because that walk has already taken any loop.
      int closes = walk.indexOf(part);
      if (closes >= 0) looped.addAll(walk.subList(closes, walk.size()));
    }

    return looped;
  }
}
