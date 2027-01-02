package org.assemblyengine.engine.kit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.NumberValue;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Collects the findings of one kit and reads its values. A value that is refused reads as nothing,
/// so whatever would need it is not judged.
final class Judge {
  private static final Comparator<Finding.Named> ORDER =
      Comparator.<Finding.Named>comparingInt(finding -> position(finding).line())
          .thenComparingInt(finding -> position(finding).column())
          .thenComparing(finding -> finding.code().text(), CodePointOrder.INSTANCE)
          .thenComparing(finding -> finding.cause().text(), CodePointOrder.INSTANCE)
          .thenComparing(Finding.Named::name, CodePointOrder.INSTANCE);

  private final SourceText source;
  private final @Nullable Registry registry;
  private final @Nullable FamilyDeclarations families;
  private final List<Finding.Named> found = new ArrayList<>();

  Judge(SourceText source, @Nullable Registry registry, @Nullable FamilyDeclarations families) {
    this.source = source;
    this.registry = registry;
    this.families = families;
  }

  private static Place.Position position(Finding.Named finding) {
    return (Place.Position) finding.place();
  }

  /// Adds a finding placed at an offset of the kit's text.
  void fault(int offset, Code code, Cause cause, String name) {
    SourceText.LineColumn at = source.lineColumn(offset);
    var place = new Place.Position(source.path(), at.line(), at.column());
    found.add(new Finding.Named(code, cause, place, name));
  }

  boolean clean() {
    return found.isEmpty();
  }

  /// The findings by line, then column, then code, cause and name.
  List<Finding> findings() {
    return found.stream().sorted(ORDER).map(Finding.class::cast).toList();
  }

  /// The members of a record as written, without its comments and with nothing judged.
  static List<Member> written(RecordValue record) {
    return record.entries().stream()
        .filter(Member.class::isInstance)
        .map(Member.class::cast)
        .toList();
  }

  /// The members of a record, with a finding at each place a repeated key is written.
  List<Member> members(RecordValue record) {
    for (var entry : record.entries()) {
      if (entry instanceof Block child) {
        fault(child.type().offset(), Code.MEMBER, Cause.UNKNOWN, child.type().text());
      }
    }
    List<Member> members = written(record);
    Map<String, Long> counts =
        members.stream()
            .collect(
                Collectors.groupingBy(
                    member -> member.name().text(), LinkedHashMap::new, Collectors.counting()));
    for (Member member : members) {
      if (counts.getOrDefault(member.name().text(), 0L) > 1) {
        fault(member.name().offset(), Code.MEMBER, Cause.DUPLICATE, member.name().text());
      }
    }

    return members;
  }

  /// The values of each key of a record whose keys are fixed. An unknown key is a finding and its
  /// value is left out, and each required key the record does not write is a finding at
  /// `missingAt`.
  Keys keys(RecordValue record, List<String> required, List<String> optional, int missingAt) {
    var written = new LinkedHashMap<String, List<Member>>();
    for (Member member : members(record)) {
      String name = member.name().text();
      if (required.contains(name) || optional.contains(name)) {
        written.computeIfAbsent(name, _ -> new ArrayList<>()).add(member);
      } else {
        fault(member.name().offset(), Code.MEMBER, Cause.UNKNOWN, name);
      }
    }
    for (String name : required) {
      if (!written.containsKey(name)) fault(missingAt, Code.MEMBER, Cause.MISSING, name);
    }

    return new Keys(written);
  }

  /// The members of a record by key, each key's in the order written.
  record Keys(Map<String, List<Member>> written) {
    List<Member> of(String name) {
      return written.getOrDefault(name, List.of());
    }
  }

  /// Reads, and so judges, each value of a key, and gives what the first one read as, which is the
  /// one the rest of the kit is compared with.
  static <T> Optional<T> first(List<Member> members, Function<Member, Optional<T>> read) {
    Optional<T> first = Optional.empty();
    for (int i = 0; i < members.size(); i++) {
      Optional<T> value = read.apply(members.get(i));
      if (i == 0) first = value;
    }
    return first;
  }

  /// Refuses a value of another type than the one its key takes.
  private <T> Optional<T> wrongType(Member member) {
    fault(member.value().offset(), Code.VALUE, Cause.WRONG_TYPE, member.name().text());
    return Optional.empty();
  }

  Optional<RecordValue> record(Member member) {
    return member.value() instanceof RecordValue record ? Optional.of(record) : wrongType(member);
  }

  /// The syntax stage has already checked the reduced numerator and denominator.
  Optional<Rational> number(Member member) {
    String spelling =
        switch (member.value()) {
          case IntegerValue integer -> integer.text();
          case NumberValue number -> number.text();
          case ListValue _, RecordValue _, StringValue _, WordValue _, Placeholder _ -> "";
        };
    if (spelling.isEmpty()) return wrongType(member);
    var value = Numbers.reduced(spelling).orElseThrow();
    return Optional.of(
        new Rational(value.numerator().longValueExact(), value.denominator().longValueExact()));
  }

  /// Only comparisons use the defaults. A role or variant keeps the state its author wrote.
  BlockState completed(BlockState block) {
    if (registry == null) return block;
    var family = registry.blocks().get(block.block());
    if (family == null) return block;
    var properties = new LinkedHashMap<>(family.states().defaults());
    properties.putAll(block.properties());
    return new BlockState(block.block(), properties);
  }

  Optional<StringValue> string(Member member) {
    return member.value() instanceof StringValue string ? Optional.of(string) : wrongType(member);
  }

  /// A word, telling a string apart from other values because removing its quotes repairs it.
  Optional<String> word(Member member) {
    if (member.value() instanceof StringValue string) {
      fault(string.offset(), Code.VALUE, Cause.QUOTED_WORD, member.name().text());
      return Optional.empty();
    }
    return member.value() instanceof WordValue word ? Optional.of(word.text()) : wrongType(member);
  }

  /// An integer of any size a file can hold.
  Optional<Long> integer(Member member) {
    // The syntax stage has refused an integer outside the signed 64-bit range.
    return member.value() instanceof IntegerValue integer
        ? Optional.of(Long.parseLong(integer.text()))
        : wrongType(member);
  }

  /// A list that holds records alone, which may be none.
  Optional<List<RecordValue>> records(Member member) {
    if (member.value() instanceof ListValue list
        && list.items().stream().allMatch(RecordValue.class::isInstance)) {
      return Optional.of(list.items().stream().map(RecordValue.class::cast).toList());
    }
    return wrongType(member);
  }

  /// A list of a given number of integers.
  Optional<List<Long>> integers(Member member, int count) {
    if (member.value() instanceof ListValue list
        && list.items().size() == count
        && list.items().stream().allMatch(IntegerValue.class::isInstance)) {
      return Optional.of(
          list.items().stream().map(item -> Long.parseLong(((IntegerValue) item).text())).toList());
    }
    return wrongType(member);
  }

  /// A block string, judged against the registry when the kit is read with one. It reads as the
  /// block it writes even when the registry refuses it, and as nothing when it is malformed.
  Optional<BlockState> block(Member member) {
    Optional<StringValue> string = string(member);
    if (string.isEmpty()) return Optional.empty();

    int offset = string.orElseThrow().offset();
    String written = string.orElseThrow().text();
    Optional<BlockState> block = BlockStrings.parse(written);
    if (block.isEmpty()) {
      fault(offset, Code.KIT_BLOCK, Cause.MALFORMED_BLOCK, written);
    } else {
      refusal(block.orElseThrow(), registry, families)
          .ifPresent(cause -> fault(offset, Code.KIT_BLOCK, cause, written));
    }

    return block;
  }

  /// Why the registry and the families refuse a block that a string gives, or nothing. With no
  /// registry nothing is refused. A block the registry does not list has no states to judge its
  /// properties against, and one with a state it does not take is not judged further.
  static Optional<Cause> refusal(
      BlockState block, @Nullable Registry registry, @Nullable FamilyDeclarations families) {
    if (registry == null) return Optional.empty();

    Registry.Family family = registry.blocks().get(block.block());
    if (family == null) return Optional.of(Cause.UNLISTED_BLOCK);
    if (!Composition.valid(block.properties(), family.states())) {
      return Optional.of(Cause.INVALID_STATE);
    }
    boolean undescribed =
        families != null
            && families.leavesUndescribed(block.block(), family, block.properties().keySet());

    return undescribed ? Optional.of(Cause.UNDESCRIBED_STATE) : Optional.empty();
  }
}
