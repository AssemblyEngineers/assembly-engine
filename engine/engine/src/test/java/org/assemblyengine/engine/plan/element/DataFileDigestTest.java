package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// The digest of a data file member over a solved file, whose whole bytes and payload differ, and
/// the buffer each call gives. The element digests fixtures hold the digests of raw files.
class DataFileDigestTest {
  private static final Name RAW = new Name("raw");
  private static final Name SOLVED = new Name("solved");
  private static final String PATH = "data/solved/tile.solved";
  private static final byte[] FILE = bytes("context then payload");
  private static final byte[] PAYLOAD = bytes("payload");

  private static final List<Member> MEMBERS =
      List.of(
          Member.required(RAW, Member.Type.DATA_FILE),
          new Member(
              SOLVED,
              Member.Type.DATA_FILE,
              Member.Presence.OPTIONAL,
              List.of(),
              List.of(),
              Member.DataFileKind.SOLVED));

  @Test
  void aSolvedMemberDigestsItsPayloadAndARawMemberTheWholeFile() throws Exception {
    // Both members name one path, so only the kind of the member tells the two reads apart.
    ElementBlock element = element(Map.of(RAW.text(), file(), SOLVED.text(), file()));

    assertArrayEquals(sha256(PAYLOAD), read(element.dataFileDigest(SOLVED)));
    assertArrayEquals(sha256(FILE), read(element.dataFileDigest(RAW)));
  }

  @Test
  void eachCallGivesANewReadOnlyBufferOf32BytesAtTheStart() {
    ElementBlock element = element(Map.of(RAW.text(), file()));

    ByteBuffer first = element.dataFileDigest(RAW);
    assertTrue(first.isReadOnly());
    assertEquals(0, first.position());
    assertEquals(32, first.remaining());
    assertThrows(ReadOnlyBufferException.class, () -> first.put((byte) 1));
    first.get();

    ByteBuffer second = element.dataFileDigest(RAW);
    assertEquals(0, second.position());
    assertEquals(32, second.remaining());
  }

  @Test
  void aSolvedMemberWithNoFileThrowsAsItsBytesDo() {
    ElementBlock element = element(Map.of(RAW.text(), file()));

    assertThrows(IllegalStateException.class, () -> element.dataFile(SOLVED));
    assertThrows(IllegalStateException.class, () -> element.dataFileDigest(SOLVED));
  }

  private static Site.MemberValue file() {
    return new Site.MemberValue.DataFileValue(PATH);
  }

  private static ElementBlock element(Map<String, Site.MemberValue> held) {
    var extension =
        new Site.Extension(
            "tile", new Place.Position("design.ae", 1, 1), "fixture.looks", "pane", held, Map.of());
    var files = Map.of(PATH, FILE);
    var data = new ElementData(files, Map.of(PATH, PAYLOAD));
    return ElementBlock.ofRule(
        extension,
        MEMBERS,
        List.of(),
        new Digests(List.of(extension), files),
        data,
        GroupSettings.NONE.reads(extension, new SettingRefusals()),
        List.of());
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] sha256(byte[] bytes) throws NoSuchAlgorithmException {
    return MessageDigest.getInstance("SHA-256").digest(bytes);
  }

  private static byte[] read(ByteBuffer buffer) {
    byte[] read = new byte[buffer.remaining()];
    buffer.get(read);
    return read;
  }
}
