package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;
import java.util.HexFormat;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import org.junit.jupiter.api.Test;

/// Pins the payload of a content: uncompressed binary NBT with an empty root name, each compound's
/// entries in ascending code point order of their names, as padded base64.
class PayloadsTest {
  private static String hex(String payload) {
    return HexFormat.of().formatHex(Base64.getDecoder().decode(payload));
  }

  @Test
  void anEmptyListIsTheBytesTheContractFixtureHolds() {
    var data = new CompoundTag();
    data.put("Items", new ListTag());

    String payload = Payloads.of(data);

    // The `snapshot` fixture's chest: compound, empty name, list "Items", type 0, size 0, end.
    assertEquals("CgAACQAFSXRlbXMAAAAAAAA=", payload);
  }

  @Test
  void entriesAreWrittenInNameOrderWhateverOrderTheyWereAdded() {
    var data = new CompoundTag();
    data.put("b", IntTag.valueOf(1));
    data.put("a", ByteTag.valueOf((byte) 2));

    String payload = Payloads.of(data);

    // 0a 0000: compound with the empty name. 01 0001 61 02: byte "a" = 2. 03 0001 62 00000001: int
    // "b" = 1. 00: end of the compound.
    assertEquals("0a0000" + "0100016102" + "03000162" + "00000001" + "00", hex(payload));
  }

  @Test
  void compoundsInsideAListAreSortedToo() {
    var inner = new CompoundTag();
    inner.put("z", ByteTag.valueOf((byte) 1));
    inner.put("y", ByteTag.valueOf((byte) 2));
    var data = new CompoundTag();
    var list = new ListTag();
    list.add(inner);
    data.put("L", list);

    String payload = Payloads.of(data);

    // 0a 0000. 09 0001 4c: list "L". 0a 00000001: of compounds, one. 01 0001 79 02: byte "y" = 2.
    // 01 0001 7a 01: byte "z" = 1. 00: end of the inner compound. 00: end of the outer one.
    assertEquals(
        "0a0000" + "0900014c" + "0a00000001" + "0100017902" + "0100017a01" + "00" + "00",
        hex(payload));
  }

  @Test
  void namesAreOrderedByCodePointNotByUtf16Unit() {
    // U+FF5E is one UTF-16 unit, 0xFF5E, and U+1F600 is the pair 0xD83D 0xDE00, so by UTF-16 unit
    // the emoji sorts first. By code point U+FF5E is first.
    String fullwidthTilde = "～";
    String emoji = new String(Character.toChars(0x1F600));
    var data = new CompoundTag();
    data.put(emoji, StringTag.valueOf("e"));
    data.put(fullwidthTilde, StringTag.valueOf("t"));

    String bytes = hex(Payloads.of(data));

    // The game's string encoding is modified UTF-8: U+FF5E is ef bd 9e, and the emoji is its two
    // surrogates, ed a0 bd and ed b8 80.
    int tilde = bytes.indexOf("efbd9e");
    int pair = bytes.indexOf("eda0bd" + "edb880");
    assertTrue(tilde >= 0 && pair >= 0, bytes);
    assertTrue(tilde < pair, "U+FF5E comes before U+1F600: " + bytes);
  }

  @Test
  void aLoneSurrogateNameIsWrittenAfterACharacterBelowIt() {
    // The game's string encoding keeps U+D800 as ed a0 80. Encoded as UTF-8 text it would be "?"
    // (0x3F) and sort before "A" (0x41); by code point "A" is first.
    var data = new CompoundTag();
    data.put("\uD800", ByteTag.valueOf((byte) 0));
    data.put("A", ByteTag.valueOf((byte) 0));

    String payload = Payloads.of(data);

    // 0a 0000. 01 0001 41 00: byte "A" = 0. 01 0003 eda080 00: byte U+D800 = 0. 00: end.
    assertEquals("0a0000" + "01000141" + "00" + "010003eda080" + "00" + "00", hex(payload));
  }

  @Test
  void decodingGivesBackTheDataThatWasEncoded() {
    var inner = new CompoundTag();
    inner.put("z", ByteTag.valueOf((byte) 1));
    var list = new ListTag();
    list.add(inner);
    var data = new CompoundTag();
    data.put("L", list);
    data.put("b", IntTag.valueOf(7));
    data.put("name", StringTag.valueOf("chest"));

    CompoundTag decoded = Payloads.decode(Payloads.of(data));

    assertEquals(data, decoded);
  }

  @Test
  void decodingTheContractsEmptyItemsPayloadGivesAnEmptyListNamedItems() {
    CompoundTag decoded = Payloads.decode("CgAACQAFSXRlbXMAAAAAAAA=");

    var expected = new CompoundTag();
    expected.put("Items", new ListTag());
    assertEquals(expected, decoded);
  }
}
