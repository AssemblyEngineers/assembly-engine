package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// The rules reach each part a form can lay and each block id it lists, in the order of the
/// contract.
class LoweringChecksTest {
  private static final Role WEB =
      new Role(new RoleName("checks:web"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  // Half of a surrogate pair, which UTF-8 cannot write.
  private static final String BROKEN = "\uD800";
  private static final Part GOOD = part("minecraft:stone");
  private static final Name LINE = new Name("line");
  private static final Brace.End END = new Brace.End(LINE);
  private static final Brace.End RAISED = new Brace.End(LINE, 0, 2);

  /// Which band a line takes turns on its slope, so a block of a band no line has yet is as wrong
  /// as any other.
  @Test
  void aBlockOfAnySlopeBandOfABraceOrOfItsJointsIsChecked() {
    for (int band = 0; band < 4; band++) {
      var bands = new ArrayList<>(Collections.nCopies(4, GOOD));
      bands.set(band, part("birch_log"));
      var one = new Brace.Parts(bands.get(0), bands.get(1), bands.get(2), bands.get(3));

      assertEquals(
          Optional.of(Cause.MALFORMED_RESOURCE_ID),
          breach(new Brace(END, RAISED, 1, 1, 0, one)),
          "band " + band);
      assertEquals(
          Optional.of(Cause.MALFORMED_RESOURCE_ID),
          breach(new Brace(END, RAISED, 1, 1, 0, new Brace.Parts(GOOD), Optional.of(one))),
          "joints of band " + band);
    }

    assertEquals(Optional.empty(), breach(new Brace(END, RAISED, 1, 1, 0, new Brace.Parts(GOOD))));
  }

  @Test
  void aBrokenTagOfAPartAfterTheFirstIsRefused() {
    var parts = new LinkedHashMap<Position, Part>();
    parts.put(new Position(0, 0, 0), GOOD);
    parts.put(new Position(1, 0, 0), Part.of(WEB, BROKEN, STONE));

    assertEquals(Optional.of(Cause.MALFORMED_TAG), breach(new Form.Cells(parts)));
  }

  @Test
  void aBrokenBlockIdOfAGroundReadInsideAnotherIsRefused() {
    var inner =
        new Anchor.GroundBelow(
            new Anchor.At(new Position(0, 0, 0)), List.of("minecraft:" + BROKEN));
    var outer = new Anchor.GroundBelow(inner, List.of("minecraft:water"));

    assertEquals(
        Optional.of(Cause.MALFORMED_RESOURCE_ID), breach(new Form.Mark(new Name("here"), outer)));
  }

  /// A payload text the plan cannot use comes before a tag UTF-8 cannot write.
  @Test
  void anInvalidPayloadComesBeforeABrokenTag() {
    var at = new Position(0, 0, 0);
    var part = Part.withPayload(WEB, BROKEN, STONE, "{");

    assertEquals(Optional.of(Cause.INVALID_PAYLOAD), breach(new Form.Solid(new Box(at, at), part)));
  }

  /// The rule a sweep of one section of stone with one brace breaks first.
  private static Optional<Cause> breach(Brace brace) {
    Form sweep =
        new Form.Sweep(
            List.of(new Anchor.At(new Position(0, 0, 0)), new Anchor.At(new Position(1, 0, 0))),
            List.of(0L, 0L),
            Path.Laying.SEGMENTED,
            List.of(new Section(0, 0, 0, GOOD, Optional.of(LINE))),
            List.of(),
            List.of(),
            List.of(brace));
    return breach(sweep);
  }

  /// The rule one form breaks first.
  private static Optional<Cause> breach(Form form) {
    var roles = new TreeMap<String, Role>(Map.of("checks:web", WEB));

    return LoweringChecks.breach(
        List.of(form), roles, List.of(), new PartPayloads(PlanData.registry(), Map.of(), Map.of()));
  }

  private static Part part(String block) {
    return Part.of(WEB, "web", new BlockState(block, Map.of()));
  }
}
