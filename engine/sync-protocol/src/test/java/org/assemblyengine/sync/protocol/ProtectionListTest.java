package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins the wire form of a site's protection list and of the file that holds every site's list.
class ProtectionListTest {
  private static final Box BOX =
      new Box("minecraft:overworld", new Position(0, 64, 0), new Position(15, 80, 15));
  private static final String BOX_JSON =
      "{\"dimension\":\"minecraft:overworld\",\"max\":[15,80,15],\"min\":[0,64,0]}";

  private static byte[] bytes(String json) {
    return json.getBytes(StandardCharsets.UTF_8);
  }

  private static Refusal refusal(Parsed<?> parsed) {
    return assertInstanceOf(Parsed.Invalid.class, parsed).refusal();
  }

  @Test
  void aListIsWrittenWithItsSiteBetweenItsBoxesAndItsVersion() {
    var list = new ProtectionList("harbor", List.of(BOX), 3);

    assertArrayEquals(
        bytes("{\"protections\":[" + BOX_JSON + "],\"site\":\"harbor\",\"version\":3}"),
        list.toBytes());
  }

  @Test
  void aListReadsBackAsItWasWritten() {
    var list = new ProtectionList("/sites/harbor", List.of(BOX, BOX), 9);

    var read = assertInstanceOf(Parsed.Accepted.class, ProtectionList.read(list.toBytes()));

    assertEquals(list, read.value());
  }

  @Test
  void aSiteHoldsOneToFourThousandNinetySixCharactersCountedAsCodePoints() {
    String emoji = new String(Character.toChars(0x1F600));

    assertDoesNotThrow(() -> new ProtectionList("a", List.of(), 1));
    assertDoesNotThrow(() -> new ProtectionList("a".repeat(4096), List.of(), 1));
    assertDoesNotThrow(() -> new ProtectionList(emoji.repeat(4096), List.of(), 1));

    for (String bad : List.of("", "a".repeat(4097), emoji.repeat(4097))) {
      Violation violation =
          assertThrows(Violation.class, () -> new ProtectionList(bad, List.of(), 1));
      assertEquals("/site", violation.pointer());
    }
  }

  @Test
  void aBodyWithoutASiteIsRefusedForTheMemberItLacks() {
    Refusal refusal = refusal(ProtectionList.read(bytes("{\"protections\":[],\"version\":1}")));

    assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
    assertEquals(List.of(new Place.Member("")), refusal.places());
  }

  @Test
  void aSiteThatIsNotAStringOrIsEmptyIsRefusedAtTheSite() {
    for (String site : List.of("3", "\"\"")) {
      Refusal refusal =
          refusal(
              ProtectionList.read(
                  bytes("{\"protections\":[],\"site\":" + site + ",\"version\":1}")));

      assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
      assertEquals(List.of(new Place.Member("/site")), refusal.places());
    }
  }

  @Test
  void theListsOfSeveralSitesAreWrittenAndReadInTheOrderOfTheirSites() {
    var lists =
        new ProtectionLists(
            List.of(
                new ProtectionList("harbor", List.of(BOX), 3),
                new ProtectionList("quarry", List.of(), 8)));

    var read = assertInstanceOf(Parsed.Accepted.class, ProtectionLists.read(lists.toBytes()));

    assertEquals(lists, read.value());
    assertArrayEquals(
        bytes(
            "{\"lists\":[{\"protections\":["
                + BOX_JSON
                + "],\"site\":\"harbor\",\"version\":3},"
                + "{\"protections\":[],\"site\":\"quarry\",\"version\":8}]}"),
        lists.toBytes());
  }

  @Test
  void listsThatRepeatASiteOrAreOutOfOrderAreRefusedAtTheSecond() {
    var harbor = new ProtectionList("harbor", List.of(), 1);
    var quarry = new ProtectionList("quarry", List.of(), 1);

    for (List<ProtectionList> bad : List.of(List.of(harbor, harbor), List.of(quarry, harbor))) {
      Violation violation = assertThrows(Violation.class, () -> new ProtectionLists(bad));
      assertEquals("/lists/1/site", violation.pointer());
    }
  }

  @Test
  void theFileOfSitesIsReadOnlyWithItsOneMember() {
    Refusal refusal = refusal(ProtectionLists.read(bytes("{\"lists\":[],\"x\":1}")));

    assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
    assertEquals(List.of(new Place.Member("/x")), refusal.places());
  }
}
