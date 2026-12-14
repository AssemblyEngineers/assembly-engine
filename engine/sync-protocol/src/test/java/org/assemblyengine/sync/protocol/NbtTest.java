package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Pins the payload form as the core reads and writes it: one uncompressed NBT compound with an
/// empty root name, entries in ascending code point order of their names, and no `id`, `x`, `y` or
/// `z` at the root; and the path edits that the masks need. Payloads are built byte by byte here,
/// not with the code under test.
class NbtTest {
  private static final String EMPTY_ITEMS = "CgAACQAFSXRlbXMAAAAAAAA=";

  /// A payload written by hand, one tag at a time.
  private static final class Wire {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final DataOutputStream out = new DataOutputStream(bytes);

    Wire byteValue(int value) {
      try {
        out.writeByte(value);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return this;
    }

    Wire shortValue(int value) {
      try {
        out.writeShort(value);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return this;
    }

    Wire intValue(int value) {
      try {
        out.writeInt(value);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return this;
    }

    Wire name(String value) {
      try {
        out.writeUTF(value);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return this;
    }

    /// An entry of a compound: its type and its name.
    Wire entry(int type, String name) {
      return byteValue(type).name(name);
    }

    /// The start of a payload: a compound with an empty root name.
    Wire root() {
      return byteValue(10).name("");
    }

    Wire end() {
      return byteValue(0);
    }

    String base64() {
      return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }
  }

  private static Optional<Nbt.Compound> parse(Wire wire) {
    return Nbt.parse(wire.base64());
  }

  @Test
  void readsAndWritesTheEmptyItemsPayloadOfAChest() {
    Optional<Nbt.Compound> parsed = Nbt.parse(EMPTY_ITEMS);

    assertTrue(parsed.isPresent());
    assertEquals(List.of("Items"), List.copyOf(parsed.get().entries().keySet()));
    assertEquals(EMPTY_ITEMS, Nbt.encode(parsed.get()));
  }

  @Test
  void roundTripsEveryTagTypeIncludingNestedCompoundsAndLists() {
    String payload =
        new Wire()
            .root()
            .entry(1, "byte")
            .byteValue(9)
            .entry(7, "bytes")
            .intValue(3)
            .byteValue(1)
            .byteValue(2)
            .byteValue(3)
            .entry(6, "double")
            .intValue(0x40090000)
            .intValue(0)
            .entry(5, "float")
            .intValue(0x40490fdb)
            .entry(11, "ints")
            .intValue(1)
            .intValue(5)
            .entry(9, "list")
            .byteValue(3)
            .intValue(2)
            .intValue(1)
            .intValue(2)
            .entry(9, "listOfCompounds")
            .byteValue(10)
            .intValue(2)
            .entry(1, "a")
            .byteValue(1)
            .end()
            .entry(1, "a")
            .byteValue(2)
            .end()
            .entry(4, "long")
            .intValue(0)
            .intValue(7)
            .entry(12, "longs")
            .intValue(0)
            .entry(10, "nested")
            .entry(8, "text")
            .shortValue(2)
            .byteValue('h')
            .byteValue('i')
            .end()
            .entry(2, "short")
            .shortValue(300)
            .entry(8, "text")
            .shortValue(0)
            .end()
            .base64();

    Optional<Nbt.Compound> parsed = Nbt.parse(payload);

    assertTrue(parsed.isPresent());
    assertEquals(payload, Nbt.encode(parsed.get()));
  }

  @Test
  void anEmptyListMayNameAnyElementType() {
    String payload = new Wire().root().entry(9, "none").byteValue(8).intValue(0).end().base64();

    assertTrue(Nbt.parse(payload).isPresent());
  }

  @Test
  void acceptsNamesInCodePointOrderWhereUtf16OrderWouldDiffer() {
    // U+FF5E sorts before U+1F600 by code point, but its UTF-16 unit is after the high surrogate
    // D83D that starts U+1F600: String.compareTo would call the order wrong.
    String ascending =
        new Wire().root().entry(1, "～").byteValue(0).entry(1, "😀").byteValue(0).end().base64();
    String descending =
        new Wire().root().entry(1, "😀").byteValue(0).entry(1, "～").byteValue(0).end().base64();

    assertTrue(Nbt.parse(ascending).isPresent());
    assertTrue(Nbt.parse(descending).isEmpty());
  }

  @Test
  void aCompoundIteratesItsEntriesInCodePointOrderOfTheirNames() {
    // Natural String order puts U+1F600 (high surrogate D83D) before U+FF5E; code point order
    // puts it after.
    var natural = new TreeMap<String, Nbt.Tag>();
    natural.put("😀", new Nbt.Raw(1, "\0"));
    natural.put("～", new Nbt.Raw(1, "\0"));

    var compound = new Nbt.Compound(natural);

    assertEquals(List.of("～", "😀"), List.copyOf(compound.entries().keySet()));
  }

  @Test
  void ordersALoneSurrogateAfterACharacterBelowItWhereUtf8BytesWouldNot() {
    // The game reads names with readUTF, which accepts U+D800 from the bytes ed a0 80. Encoded as
    // UTF-8 text it is "?" (0x3F), which sorts before "A" (0x41); by code point "A" is first.
    String ascending =
        new Wire().root().entry(1, "A").byteValue(0).entry(1, "\uD800").byteValue(0).end().base64();
    String descending =
        new Wire().root().entry(1, "\uD800").byteValue(0).entry(1, "A").byteValue(0).end().base64();

    assertTrue(Nbt.parse(ascending).isPresent());
    assertTrue(Nbt.parse(descending).isEmpty());
  }

  @Test
  void refusesNamesOutOfOrderAndNamesRepeated() {
    String descending =
        new Wire().root().entry(1, "b").byteValue(0).entry(1, "a").byteValue(0).end().base64();
    String repeated =
        new Wire().root().entry(1, "a").byteValue(0).entry(1, "a").byteValue(0).end().base64();
    String nestedDescending =
        new Wire()
            .root()
            .entry(10, "inner")
            .entry(1, "z")
            .byteValue(0)
            .entry(1, "y")
            .byteValue(0)
            .end()
            .end()
            .base64();

    assertTrue(Nbt.parse(descending).isEmpty());
    assertTrue(Nbt.parse(repeated).isEmpty());
    assertTrue(Nbt.parse(nestedDescending).isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"id", "x", "y", "z"})
  void refusesTheTagsAPayloadDoesNotHoldAtItsRoot(String name) {
    String payload = new Wire().root().entry(1, name).byteValue(0).end().base64();

    assertTrue(Nbt.parse(payload).isEmpty());
  }

  @Test
  void allowsThoseNamesBelowTheRoot() {
    String payload =
        new Wire().root().entry(10, "pos").entry(1, "x").byteValue(0).end().end().base64();

    assertTrue(Nbt.parse(payload).isPresent());
  }

  @Test
  void refusesAPayloadThatIsNotOneCompoundWithAnEmptyRootName() {
    String list = new Wire().byteValue(9).name("").byteValue(0).intValue(0).base64();
    String named = new Wire().byteValue(10).name("root").end().base64();
    String trailing = new Wire().root().end().byteValue(0).base64();
    String unfinished = new Wire().root().entry(1, "a").byteValue(0).base64();
    String cut = new Wire().root().entry(3, "a").shortValue(0).base64();

    assertTrue(Nbt.parse(list).isEmpty());
    assertTrue(Nbt.parse(named).isEmpty());
    assertTrue(Nbt.parse(trailing).isEmpty());
    assertTrue(Nbt.parse(unfinished).isEmpty());
    assertTrue(Nbt.parse(cut).isEmpty());
  }

  @Test
  void refusesTextThatIsNotBase64() {
    assertTrue(Nbt.parse("!!!!").isEmpty());
  }

  @Test
  void refusesATagTypeNoVersionHas() {
    assertTrue(parse(new Wire().root().entry(13, "a").end()).isEmpty());
  }

  @Test
  void refusesListsAndArraysLongerThanThePayload() {
    String list = new Wire().root().entry(9, "l").byteValue(3).intValue(1_000_000).end().base64();
    String array = new Wire().root().entry(7, "b").intValue(1_000_000).end().base64();
    String negative = new Wire().root().entry(7, "b").intValue(-1).end().base64();
    String untyped = new Wire().root().entry(9, "l").byteValue(0).intValue(2).end().base64();

    assertTrue(Nbt.parse(list).isEmpty());
    assertTrue(Nbt.parse(array).isEmpty());
    assertTrue(Nbt.parse(negative).isEmpty());
    assertTrue(Nbt.parse(untyped).isEmpty());
  }

  @Test
  void refusesCompoundsNestedTooDeepWithoutOverflowingTheStack() {
    var wire = new Wire().root();
    int depth = 2000;
    for (int i = 0; i < depth; i++) {
      wire.entry(10, "n");
    }
    for (int i = 0; i < depth; i++) {
      wire.end();
    }
    wire.end();

    assertTrue(parse(wire).isEmpty());
  }

  @Test
  void removesTheTagAtAPathAndOnlyThat() {
    Nbt.Compound payload =
        new EqualityFixtures.Payload()
            .number("keep", 1)
            .number("drop", 2)
            .compound("inner", new EqualityFixtures.Payload().number("drop", 3).number("keep", 4))
            .tree();

    Nbt.Compound top = Nbt.without(payload, List.of(List.of("drop")));
    Nbt.Compound nested = Nbt.without(payload, List.of(List.of("inner", "drop")));

    assertEquals(List.of("inner", "keep"), List.copyOf(top.entries().keySet()));
    assertEquals(payload.entries().get("inner"), top.entries().get("inner"));
    assertEquals(payload.entries().get("drop"), nested.entries().get("drop"));
    var inner = (Nbt.Compound) nested.entries().get("inner");
    assertEquals(List.of("keep"), List.copyOf(inner.entries().keySet()));
  }

  @Test
  void leavesAPayloadAloneWhenThePathIsNotThere() {
    Nbt.Compound payload =
        new EqualityFixtures.Payload()
            .number("a", 1)
            .compound("b", new EqualityFixtures.Payload())
            .tree();

    Nbt.Compound same =
        Nbt.without(
            payload, List.of(List.of("missing"), List.of("a", "deeper"), List.of("b", "c", "d")));

    assertEquals(payload, same);
  }

  @Test
  void carriesTheTagAtAPathFromTheCurrentPayloadAndRemovesItWhenTheCurrentOneLacksIt() {
    Nbt.Compound write =
        new EqualityFixtures.Payload().number("owned", 1).number("planned", 2).tree();
    Nbt.Compound current =
        new EqualityFixtures.Payload().number("owned", 9).number("planned", 8).tree();
    Nbt.Compound bare = new EqualityFixtures.Payload().number("planned", 8).tree();

    Nbt.Compound kept = Nbt.carried(write, current, List.of(List.of("owned")));
    Nbt.Compound dropped = Nbt.carried(write, bare, List.of(List.of("owned")));

    assertEquals(current.entries().get("owned"), kept.entries().get("owned"));
    assertEquals(write.entries().get("planned"), kept.entries().get("planned"));
    assertFalse(dropped.entries().containsKey("owned"));
    assertEquals(write.entries().get("planned"), dropped.entries().get("planned"));
  }

  @Test
  void carriesANestedTagAndCreatesTheCompoundsOnTheWay() {
    Nbt.Compound write = new EqualityFixtures.Payload().number("planned", 2).tree();
    Nbt.Compound current =
        new EqualityFixtures.Payload()
            .compound(
                "a",
                new EqualityFixtures.Payload()
                    .compound("b", new EqualityFixtures.Payload().number("c", 5)))
            .tree();

    Nbt.Compound carried = Nbt.carried(write, current, List.of(List.of("a", "b", "c")));

    assertEquals(Optional.of(current.entries().get("a")), Nbt.find(carried, List.of("a")));
    assertEquals(
        Nbt.find(current, List.of("a", "b", "c")), Nbt.find(carried, List.of("a", "b", "c")));
    assertTrue(carried.entries().containsKey("planned"));
  }

  @Test
  void replacesATagThatIsNotACompoundOnTheWayToACarriedTag() {
    Nbt.Compound write = new EqualityFixtures.Payload().number("a", 1).tree();
    Nbt.Compound current =
        new EqualityFixtures.Payload()
            .compound("a", new EqualityFixtures.Payload().number("b", 5))
            .tree();

    Nbt.Compound carried = Nbt.carried(write, current, List.of(List.of("a", "b")));

    assertEquals(Nbt.find(current, List.of("a", "b")), Nbt.find(carried, List.of("a", "b")));
  }

  @Test
  void findsATagOnlyThroughCompounds() {
    Nbt.Compound payload =
        new EqualityFixtures.Payload()
            .number("a", 1)
            .compound("b", new EqualityFixtures.Payload().number("c", 2))
            .tree();

    assertTrue(Nbt.find(payload, List.of("b", "c")).isPresent());
    assertTrue(Nbt.find(payload, List.of("a", "c")).isEmpty());
    assertTrue(Nbt.find(payload, List.of("nope")).isEmpty());
  }
}
