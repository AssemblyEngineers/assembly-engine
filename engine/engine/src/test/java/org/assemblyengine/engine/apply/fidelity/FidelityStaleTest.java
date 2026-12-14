package org.assemblyengine.engine.apply.fidelity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Nbt;
import org.junit.jupiter.api.Test;

/// Pins when a written payload makes a family stale: it differs from the family's default payload
/// in a tag at no path of the family's design set, whatever the properties of the written cell.
class FidelityStaleTest {
  private static final String BLOCK = "roadmarks:marker";

  private static Nbt.Raw string(String value) {
    var bytes = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(bytes)) {
      out.writeUTF(value);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return new Nbt.Raw(8, new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1));
  }

  // A payload of the tags `style`, `width` and `Owner`, as strings.
  private static String payload(String style, String width, String owner) {
    var entries = new TreeMap<String, Nbt.Tag>(CodePointOrder.INSTANCE);
    entries.put("style", string(style));
    entries.put("width", string(width));
    entries.put("Owner", string(owner));
    return Nbt.encode(new Nbt.Compound(entries));
  }

  private static final String DEFAULT = payload("solid", "3", "");

  private static Family family(List<List<String>> designSet) {
    var origin = new Family.Origin("fixture.pack", "pack.jar");
    var declared = new Family.Declared("{}", "sha256:" + "0".repeat(64));
    var writes =
        new Family.Writes(
            Optional.of(DEFAULT),
            new Mask(List.of(), List.of(List.of("Owner")), List.of()),
            List.of(),
            designSet);
    var behavior = new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false);
    return new Family(BLOCK, origin, declared, writes, behavior);
  }

  private static Content write(String payload, Map<String, String> properties) {
    return new Content.WithPayload(BLOCK, properties, payload);
  }

  private static boolean stale(Family family, Content... writes) {
    return Fidelity.stale(List.of(writes), family);
  }

  @Test
  void aWriteOfTheDefaultPayloadIsNotStaleWhateverItsProperties() {
    Family family = family(List.of());

    assertFalse(stale(family, write(DEFAULT, Map.of())));
    assertFalse(stale(family, write(DEFAULT, Map.of("facing", "east"))));
  }

  @Test
  void aFamilyWithNoDesignSetIsStaleForAnyOtherPayload() {
    Family family = family(List.of());

    assertTrue(stale(family, write(payload("dashed", "3", ""), Map.of())));
    assertTrue(stale(family, write(payload("solid", "4", ""), Map.of())));
    // A masked tag is not a design-set tag: a difference in it is stale too.
    assertTrue(stale(family, write(payload("solid", "3", "bob"), Map.of())));
  }

  @Test
  void aDefaultPayloadThatIsNoPayloadIsComparedAsWrittenWhenThereIsNoDesignSet() {
    // The read decodes a default payload only for a family with a design set.
    var origin = new Family.Origin("fixture.pack", "pack.jar");
    var declared = new Family.Declared("{}", "sha256:" + "0".repeat(64));
    var writes =
        new Family.Writes(
            Optional.of("AQID"), new Mask(List.of(), List.of(), List.of()), List.of(), List.of());
    var behavior = new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false);
    var family = new Family(BLOCK, origin, declared, writes, behavior);

    assertFalse(stale(family, write("AQID", Map.of())));
    assertTrue(stale(family, write(DEFAULT, Map.of())));
  }

  @Test
  void aDifferenceAtADesignSetPathIsNotStaleAndOneAnywhereElseIs() {
    Family family = family(List.of(List.of("style")));

    assertFalse(stale(family, write(payload("dashed", "3", ""), Map.of())));
    assertTrue(stale(family, write(payload("dashed", "4", ""), Map.of())));
    assertTrue(stale(family, write(payload("dashed", "3", "bob"), Map.of())));
    assertTrue(stale(family, write(payload("solid", "4", ""), Map.of())));
  }

  @Test
  void anyWriteOfTheBlockCanMakeTheFamilyStale() {
    Family family = family(List.of(List.of("style")));
    Content good = write(payload("dashed", "3", ""), Map.of());
    Content bad = write(payload("dashed", "4", ""), Map.of());

    assertTrue(stale(family, good, bad));
    assertTrue(stale(family, bad, good));
    assertFalse(stale(family, good, good));
    assertFalse(Fidelity.stale(List.of(), family));
  }

  @Test
  void aWriteOfAnotherBlockIsNotJudgedByTheFamily() {
    Family family = family(List.of());
    var other = new Content.WithPayload("minecraft:chest", Map.of(), payload("x", "y", "z"));

    assertFalse(stale(family, other));
  }

  @Test
  void aWriteWithNoPayloadOrOneThatIsNoPayloadIsStaleForADesignSetToo() {
    Family family = family(List.of(List.of("style")));

    assertTrue(stale(family, new Content.Plain(BLOCK, Map.of())));
    assertTrue(stale(family, write("AAAA", Map.of())));
    assertEquals(true, stale(family(List.of()), write("AAAA", Map.of())));
  }
}
