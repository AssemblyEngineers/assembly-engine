package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.MemberDefaultObservations;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// The element the worker gives a solver or a tool for a design that leaves out members with
/// element and data file defaults: what each read gives, and what a solve records of it.
class WorkerMemberDefaultsTest {
  private static final Member PEER = optional("peer", Member.Type.ELEMENT);
  private static final Member RAW = optional("raw", Member.Type.DATA_FILE);
  private static final Member BARE_PEER = optional("other", Member.Type.ELEMENT);
  private static final Member BARE_FILE = optional("unset", Member.Type.DATA_FILE);

  private final MemberDefaultObservations observations = new MemberDefaultObservations();

  @Test
  void aReadOfWhatWasWrittenIsRefusedAsForAnyMemberLeftOut() {
    Element element = element();

    assertFalse(element.has(PEER.name()));
    assertFalse(element.has(RAW.name()));
    assertThrows(IllegalStateException.class, () -> element.element(PEER.name()));
    assertThrows(IllegalStateException.class, () -> element.dataFile(RAW.name()));
    assertEquals("", rows());
  }

  @Test
  void eachDefaultLookedUpIsARowAndOneThatIsNotThereIsANullRow() {
    Element element = element();

    assertEquals(new Name("standing"), element.elementOrDefault(PEER));
    assertEquals(ByteBuffer.wrap(new byte[] {7}), element.dataFileOrDefault(RAW));
    assertThrows(IllegalArgumentException.class, () -> element.elementOrDefault(BARE_PEER));
    assertThrows(IllegalArgumentException.class, () -> element.dataFileOrDefault(BARE_FILE));

    assertEquals(
        """
        [[["route3","other"],"ELEMENT",null],[["route3","peer"],"ELEMENT","standing"],\
        [["route3","raw"],"DATA_FILE","fixture.roads:raw"],[["route3","unset"],"DATA_FILE",null]]\
        """,
        rows());
  }

  @Test
  void aDigestThroughAMemberLeftOutLooksTheDefaultUp() {
    Element element = element();

    element.digestOf(PEER.name());
    element.dataFileDigest(RAW.name());
    assertThrows(IllegalStateException.class, () -> element.dataFileDigest(BARE_FILE.name()));

    assertEquals(
        """
        [[["route3","peer"],"ELEMENT","standing"],[["route3","raw"],"DATA_FILE",\
        "fixture.roads:raw"],[["route3","unset"],"DATA_FILE",null]]\
        """,
        rows());
  }

  private String rows() {
    return observations
        .observation()
        .map(rows -> new String(CanonicalJson.write(rows), StandardCharsets.UTF_8))
        .filter(rows -> !rows.equals("[]"))
        .orElse("");
  }

  private Element element() {
    var presentation =
        new EditorResult.Presentation(
            Map.of(
                "peer", defaulted("standing"),
                "raw", defaulted("fixture.roads:raw")),
            List.of());
    return new ElementValues(
            "fixture.roads",
            new Name("route3"),
            List.of(PEER, RAW, BARE_PEER, BARE_FILE),
            Map.of(),
            ByteBuffer.wrap(new byte[] {1}),
            Map.of("raw", ByteBuffer.wrap(new byte[] {7})),
            Map.of("peer", List.of(ByteBuffer.wrap(new byte[] {5}))),
            presentation)
        .element(new SiteSettings(List.of(), Map.of(), observations));
  }

  private static EditorResult.MemberPresentation defaulted(String named) {
    return new EditorResult.MemberPresentation(
        new JsonObject(Map.of("default", new JsonString(named))), Map.of());
  }

  private static Member optional(String name, Member.Type type) {
    return Member.optional(new Name(name), type);
  }
}
