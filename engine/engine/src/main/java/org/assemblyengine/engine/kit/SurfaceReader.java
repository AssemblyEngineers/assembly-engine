package org.assemblyengine.engine.kit;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.BlockState;

/// Checks each list against its own full block and keeps the partial variants in file order.
final class SurfaceReader {
  private SurfaceReader() {}

  /// Judge names even when the corresponding list is empty.
  static List<Kit.Surface> read(
      Judge judge, RecordValue record, Declared declared, List<Kit.Role> roles) {
    var members = judge.members(record);
    if (members.isEmpty()) {
      judge.fault(record.offset(), Code.KIT_SURFACE, Cause.EMPTY_SURFACE, "surfaces");
    }
    var surfaces = new ArrayList<Kit.Surface>();
    for (Member member : members) {
      String name = member.name().text();
      if (!declared.mayBeRole(name)) {
        judge.fault(member.name().offset(), Code.KIT_NAME, Cause.UNDECLARED_ROLE, name);
      }
      judge
          .records(member)
          .ifPresent(records -> {
            if (records.isEmpty()) {
              judge.fault(member.value().offset(), Code.KIT_SURFACE, Cause.EMPTY_SURFACE, name);
            }
            var states = new LinkedHashSet<BlockState>();
            roles.stream()
                .filter(role -> role.name().equals(name))
                .findFirst()
                .ifPresent(role -> states.add(judge.completed(role.block())));
            var heights = new LinkedHashSet<Rational>();
            var variants = new ArrayList<Kit.Variant>();
            for (RecordValue variant : records) {
              readVariant(judge, name, variant, states, heights, variants);
            }
            surfaces.add(new Kit.Surface(name, variants));
          });
    }
    return surfaces;
  }

  /// Compare the first value of each key even if the other key is missing.
  private static void readVariant(
      Judge judge,
      String name,
      RecordValue record,
      Set<BlockState> states,
      Set<Rational> heights,
      List<Kit.Variant> variants) {
    var keys = judge.keys(record, List.of("block", "height"), List.of(), record.offset());
    var block = Judge.first(keys.of("block"), judge::block);
    var height = Judge.first(keys.of("height"), judge::number);
    block.ifPresent(value -> {
      if (!states.add(judge.completed(value))) {
        judge.fault(
            keys.of("block").getFirst().value().offset(),
            Code.KIT_SURFACE,
            Cause.DUPLICATE_STATE,
            name);
      }
    });
    height.ifPresent(value -> {
      int offset = keys.of("height").getFirst().value().offset();
      if (value.numerator() <= 0 || value.numerator() >= value.denominator()) {
        judge.fault(offset, Code.KIT_SURFACE, Cause.INVALID_HEIGHT, name);
      } else if (!heights.add(value)) {
        judge.fault(offset, Code.KIT_SURFACE, Cause.DUPLICATE_HEIGHT, name);
      }
    });
    if (block.isPresent() && height.isPresent()) {
      variants.add(new Kit.Variant(block.orElseThrow(), height.orElseThrow()));
    }
  }
}
