package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.read.Read.OfDigest;
import org.junit.jupiter.api.Test;

/// An element that leaves out members with element and data file defaults, over two members that
/// have none.
class MemberDefaultBlockTest {
  private static final Name PEER = new Name("peer");
  private static final Name RAW = new Name("raw");
  private static final Name BARE_PEER = new Name("other");
  private static final Name BARE_FILE = new Name("unset");

  private static final List<Member> MEMBERS =
      List.of(
          Member.optional(Member.required(PEER, Member.Type.ELEMENT)),
          Member.optional(Member.required(RAW, Member.Type.DATA_FILE)),
          Member.optional(Member.required(BARE_PEER, Member.Type.ELEMENT)),
          Member.optional(Member.required(BARE_FILE, Member.Type.DATA_FILE)));

  private static final Map<String, byte[]> FILES =
      Map.of("data/one", bytes("kept"), "data/copy", bytes("kept"), "data/two", bytes("other"));

  @Test
  void aReadOfWhatWasWrittenIsRefusedAsForAnyMemberLeftOut() {
    ElementBlock element = element("data/one");

    assertFalse(element.has(PEER));
    assertFalse(element.has(RAW));
    assertThrows(IllegalStateException.class, () -> element.element(PEER));
    assertThrows(IllegalStateException.class, () -> element.dataFile(RAW));
  }

  @Test
  void theReadersWithADefaultGiveItAndRefuseAMemberWithNeither() {
    ElementBlock element = element("data/one");

    assertEquals(new Name("standing"), element.elementOrDefault(MEMBERS.get(0)));
    assertEquals(4, element.dataFileOrDefault(MEMBERS.get(1)).remaining());
    assertThrows(IllegalArgumentException.class, () -> element.elementOrDefault(MEMBERS.get(2)));
    assertThrows(IllegalArgumentException.class, () -> element.dataFileOrDefault(MEMBERS.get(3)));
    assertThrows(IllegalStateException.class, () -> element.dataFileDigest(BARE_FILE));
  }

  @Test
  void thePathOfADefaultFileIsInNoDigest() {
    Site.Extension one = extension("data/one");
    Site.Extension copy = extension("data/copy");
    Site.Extension two = extension("data/two");

    assertArrayEquals(digest(one), digest(copy));
    assertFalse(Arrays.equals(digest(one), digest(two)));
  }

  private static byte[] digest(Site.Extension element) {
    return new Digests(List.of(element), FILES).named(element.name());
  }

  private static ElementBlock element(String path) {
    Site.Extension extension = extension(path);
    return ElementBlock.ofRule(
        extension,
        MEMBERS,
        List.of(new OfDigest(PEER)),
        new Digests(List.of(extension), FILES),
        FILES);
  }

  private static Site.Extension extension(String path) {
    var defaults = new TreeMap<String, Site.Default>(CodePointOrder.INSTANCE);
    defaults.put(
        PEER.text(), new Site.Default("standing", new Site.MemberValue.ElementValue("standing")));
    defaults.put(
        RAW.text(),
        new Site.Default("fixture.looks:" + path, new Site.MemberValue.DataFileValue(path)));
    return new Site.Extension(
        "tile",
        new Place.Position("design.ae", 1, 1),
        "fixture.looks",
        "pane",
        Map.of(),
        Map.of(),
        defaults);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
