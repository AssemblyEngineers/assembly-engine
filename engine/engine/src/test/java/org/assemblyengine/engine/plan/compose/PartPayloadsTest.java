package org.assemblyengine.engine.plan.compose;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.junit.jupiter.api.Test;

/// Pins what a client's reader is charged for a payload, tag by tag, and the first cause that keeps
/// a block from taking a payload text.
class PartPayloadsTest {
  private static Nbt.Compound read(String text) {
    return PayloadText.read(text).orElseThrow();
  }

  // The charge of a compound whose one entry is named `a` and holds the tag the text gives.
  private static long charged(String value) {
    return PartPayloads.charge(read("{\"a\":" + value + "}"));
  }

  // The root, and an entry named by one character: 48 and 64 + 2 for the name.
  private static final long ONE = 48 + 64 + 2;

  @Test
  void eachTagIsChargedAsTheClientsReaderChargesIt() {
    assertEquals(48, PartPayloads.charge(read("{}")));
    assertEquals(ONE + 9, charged("1b"));
    assertEquals(ONE + 10, charged("1s"));
    assertEquals(ONE + 12, charged("1"));
    assertEquals(ONE + 16, charged("1L"));
    assertEquals(ONE + 36, charged("\"\""));
    assertEquals(ONE + 36 + 2 * 2, charged("\"ab\""));
    assertEquals(ONE + 24, charged("[B;]"));
    assertEquals(ONE + 24 + 3, charged("[B;1b,2b,3b]"));
    assertEquals(ONE + 24 + 4 * 2, charged("[I;1,2]"));
    assertEquals(ONE + 24 + 8, charged("[L;1L]"));
    assertEquals(ONE + 37, charged("[]"));
    // A list: 37, 4 for each element and the charge of each.
    assertEquals(ONE + 37 + 2 * (4 + 12), charged("[1,2]"));
    assertEquals(ONE + 37 + 4 + 48, charged("[{}]"));
    // A compound: 48, and for each entry 64, 2 for each UTF-16 unit of its name and its tag.
    assertEquals(ONE + 48 + 64 + 2 + 9, charged("{\"b\":1b}"));
    assertEquals(ONE + 48 + 64 + 6 + 9, charged("{\"abc\":1b}"));
  }

  @Test
  void aStringAndANameAreChargedByTheirUtf16UnitsNotTheirBytes() {
    // Two bytes to the character and three bytes to the character count one unit each, and a
    // character outside the basic plane counts two.
    assertEquals(ONE + 36 + 2, charged("\"é\""));
    assertEquals(ONE + 36 + 2, charged("\"€\""));
    assertEquals(ONE + 36 + 4, charged("\"😀\""));
    assertEquals(48 + 64 + 2 * 2 + 9, PartPayloads.charge(read("{\"😀\":1b}")));
    assertEquals(48 + 64 + 2 + 9, PartPayloads.charge(read("{\"€\":1b}")));
  }

  @Test
  void aFloatAndADoubleOfADefaultPayloadAreChargedAsAnIntAndALong() {
    var entries = new TreeMap<String, Nbt.Tag>(CodePointOrder.INSTANCE);
    entries.put("f", new Nbt.Raw(5, "\0\0\0\0"));
    entries.put("d", new Nbt.Raw(6, "\0\0\0\0\0\0\0\0"));

    assertEquals(
        48 + (64 + 2 + 12) + (64 + 2 + 16), PartPayloads.charge(new Nbt.Compound(entries)));
  }

  @Test
  void theBoundIsTheQuotaLessTheKeptReserve() {
    assertEquals(2_097_152L - 65_536L, PartPayloads.BOUND);
    assertEquals(2_031_616L, PartPayloads.BOUND);
  }

  private static final String BLOCK = "fixture:block";

  private static PartPayloads payloads(
      boolean entity, Map<String, String> defaults, List<List<String>> designSet) {
    var states = new Registry.States(Map.of(), Map.of());
    var blocks =
        Map.of(
            BLOCK,
            RegistryFixtures.family(
                states, entity ? RegistryFixtures.blockEntity() : RegistryFixtures.plain()));
    return new PartPayloads(
        new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks),
        defaults,
        designSet.isEmpty() ? Map.of() : Map.of(BLOCK, designSet));
  }

  private static Lowered.SetCell cell(String block, String text) {
    return new Lowered.SetCell(
        block, Map.of(), Optional.empty(), Lowered.Standing.STRUCTURE, Optional.ofNullable(text));
  }

  private static String payload(String text) {
    return Nbt.encode(read(text));
  }

  @Test
  void aBlockWithNoBlockEntityTakesNoTextAndAUnlistedBlockTakesAnyText() {
    PartPayloads plain = payloads(false, Map.of(), List.of());

    assertEquals(
        new PartPayloads.Plan.Refused(Cause.NO_BLOCK_ENTITY), plain.plan(cell(BLOCK, "{}")));
    assertEquals(new PartPayloads.Plan.Planned(Optional.empty()), plain.plan(cell(BLOCK, null)));
    assertEquals(
        new PartPayloads.Plan.Planned(Optional.empty()), plain.plan(cell("fixture:other", "{}")));
  }

  @Test
  void theChargeIsJudgedOnlyForABlockWithABlockEntityThatHasADefaultPayload() {
    var ints = new java.util.ArrayList<Nbt.Tag>();
    for (int i = 0; i < 130_000; i++) {
      ints.add(new Nbt.Raw(3, "\0\0\0\1"));
    }
    var entries = new TreeMap<String, Nbt.Tag>(CodePointOrder.INSTANCE);
    entries.put("a", new Nbt.Listed(3, ints));
    String heavy = Nbt.encode(new Nbt.Compound(entries));
    Part text =
        Part.withPayload(
            new Role(new RoleName("fixture:body"), SpatialClass.BODY, Scope.UNSCOPED),
            "t",
            new BlockState(BLOCK, Map.of()),
            "{}");

    // The default is charged more than the bound, and a text on top of it is refused only when the
    // block has a block entity and the family has the default.
    assertTrue(payloads(true, Map.of(BLOCK, heavy), List.of()).invalid(text));
    assertFalse(payloads(false, Map.of(BLOCK, heavy), List.of()).invalid(text));
    assertFalse(payloads(true, Map.of(), List.of()).invalid(text));
    assertFalse(payloads(true, Map.of(BLOCK, payload("{}")), List.of()).invalid(text));
  }

  @Test
  void aBlockEntityWithNoDefaultPayloadTakesNothing() {
    PartPayloads bare = payloads(true, Map.of(), List.of());

    assertEquals(new PartPayloads.Plan.Refused(Cause.BLOCK_ENTITY), bare.plan(cell(BLOCK, null)));
    assertEquals(new PartPayloads.Plan.Refused(Cause.BLOCK_ENTITY), bare.plan(cell(BLOCK, "{}")));
  }

  @Test
  void aTextIsJudgedByTheFirstCauseThatHoldsAndPlannedWithTheTagsItGives() {
    String base = payload("{\"a\":[1],\"b\":\"x\",\"c\":{\"d\":1b,\"e\":2b}}");
    PartPayloads family =
        payloads(true, Map.of(BLOCK, base), List.of(List.of("a"), List.of("c", "d")));

    // No text is the default as declared.
    assertEquals(new PartPayloads.Plan.Planned(Optional.of(base)), family.plan(cell(BLOCK, null)));
    // A tag outside the design set, a design-set tag of another type and of another list type.
    assertEquals(
        new PartPayloads.Plan.Refused(Cause.UNDECLARED_FIELD),
        family.plan(cell(BLOCK, "{\"b\":\"y\"}")));
    assertEquals(
        new PartPayloads.Plan.Refused(Cause.UNDECLARED_FIELD),
        family.plan(cell(BLOCK, "{\"c\":\"y\"}")));
    assertEquals(
        new PartPayloads.Plan.Refused(Cause.UNDECLARED_FIELD),
        family.plan(cell(BLOCK, "{\"c\":{\"e\":1b}}")));
    assertEquals(
        new PartPayloads.Plan.Refused(Cause.FIELD_TYPE), family.plan(cell(BLOCK, "{\"a\":1}")));
    assertEquals(
        new PartPayloads.Plan.Refused(Cause.FIELD_TYPE), family.plan(cell(BLOCK, "{\"a\":[1b]}")));
    assertEquals(
        new PartPayloads.Plan.Refused(Cause.FIELD_TYPE),
        family.plan(cell(BLOCK, "{\"c\":{\"d\":1}}")));
    // The first of the two causes that hold.
    assertEquals(
        new PartPayloads.Plan.Refused(Cause.UNDECLARED_FIELD),
        family.plan(cell(BLOCK, "{\"a\":1,\"b\":\"y\"}")));
    // An empty list is not judged by its elements, and the tags that are given replace the
    // default's.
    assertEquals(
        new PartPayloads.Plan.Planned(
            Optional.of(payload("{\"a\":[],\"b\":\"x\",\"c\":{\"d\":1b,\"e\":2b}}"))),
        family.plan(cell(BLOCK, "{\"a\":[]}")));
    assertEquals(
        new PartPayloads.Plan.Planned(
            Optional.of(payload("{\"a\":[5,6],\"b\":\"x\",\"c\":{\"d\":9b,\"e\":2b}}"))),
        family.plan(cell(BLOCK, "{\"c\":{\"d\":9b},\"a\":[5,6]}")));
  }

  @Test
  void aTextOnAFamilyWithNoDesignSetIsUndeclaredWhateverItHolds() {
    PartPayloads family = payloads(true, Map.of(BLOCK, payload("{\"a\":1b}")), List.of());

    assertEquals(
        new PartPayloads.Plan.Refused(Cause.UNDECLARED_FIELD), family.plan(cell(BLOCK, "{}")));
  }
}
