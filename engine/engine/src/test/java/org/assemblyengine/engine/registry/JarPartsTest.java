package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// How a jar's `component.json` declares the authoring and studio parts, and what the jar holds of
/// them: the members the schema accepts and refuses, the entries kept as parts, and the rule for a
/// part that is missing or that no member declares.
class JarPartsTest {
  private static final String AUTHORING = "META-INF/assembly/authoring.jar";
  private static final String STUDIO = "META-INF/assembly/studio.jar";
  private static final String AUTHORING_MEMBER =
      "\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.tools.Tools\",\"exports\":[\"a.tools\"]}";
  private static final String STUDIO_MEMBER =
      "\"studio\":{\"api\":\"3.2.1\",\"entry\":\"a.studio.Pane\"}";

  @TempDir Path site;

  @Test
  void keepsTheMembersOfBothDeclaredParts() throws IOException {
    Jar.Held held =
        accepted(
            component(AUTHORING_MEMBER + "," + STUDIO_MEMBER), entry(AUTHORING), entry(STUDIO));

    assertEquals(
        Optional.of(new Jar.Authoring("0.1.0", "a.tools.Tools", List.of("a.tools"))),
        held.descriptor().authoring());
    assertEquals(Optional.of(new Jar.Studio("3.2.1", "a.studio.Pane")), held.descriptor().studio());
    assertEquals(new TreeSet<>(Set.of(AUTHORING, STUDIO)), held.parts());
  }

  @Test
  void aJarThatDeclaresNoPartHasNone() throws IOException {
    Jar.Held held = accepted(component(""));

    assertEquals(Optional.empty(), held.descriptor().authoring());
    assertEquals(Optional.empty(), held.descriptor().studio());
    assertEquals(new TreeSet<String>(), held.parts());
  }

  @Test
  void anAuthoringMemberMayOfferNoPackage() throws IOException {
    Jar.Held held =
        accepted(
            component("\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.Tools\",\"exports\":[]}"),
            entry(AUTHORING));

    assertEquals(
        Optional.of(new Jar.Authoring("0.1.0", "a.Tools", List.of())),
        held.descriptor().authoring());
  }

  @Test
  void eachMemberTheSchemaRefusesIsInvalidMembers() throws IOException {
    List<String> refused =
        List.of(
            "\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.Tools\"}",
            "\"authoring\":{\"api\":\"0.1.0\",\"exports\":[]}",
            "\"authoring\":{\"entry\":\"a.Tools\",\"exports\":[]}",
            "\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.Tools\",\"exports\":[],\"x\":1}",
            "\"authoring\":{\"api\":\"0.1\",\"entry\":\"a.Tools\",\"exports\":[]}",
            "\"authoring\":{\"api\":\"01.0.0\",\"entry\":\"a.Tools\",\"exports\":[]}",
            "\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"1.Tools\",\"exports\":[]}",
            "\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.Tools\",\"exports\":[\"a\",\"a\"]}",
            "\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.Tools\",\"exports\":[\"a-b\"]}",
            "\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.Tools\",\"exports\":\"a\"}",
            "\"authoring\":\"a.Tools\"",
            "\"studio\":{\"api\":\"1.0.0\"}",
            "\"studio\":{\"entry\":\"a.Pane\"}",
            "\"studio\":{\"api\":\"1.0.0\",\"entry\":\"a.Pane\",\"exports\":[]}",
            "\"studio\":{\"api\":\"x\",\"entry\":\"a.Pane\"}",
            "\"studio\":{\"api\":\"1.0.0\",\"entry\":\"a b\"}",
            "\"studio\":true",
            "\"version\":\"1\"");
    for (String member : refused) {
      assertEquals(Cause.INVALID_MEMBERS, refusal("example.part", component(member)), member);
    }
  }

  @Test
  void theSchemaPrecedesTheIdOfADescriptorWithABrokenPart() throws IOException {
    assertEquals(
        Cause.INVALID_MEMBERS,
        refusal("example.other", component("\"studio\":{\"api\":\"1.0.0\"}")));
    assertEquals(Cause.WRONG_ID, refusal("example.other", component(STUDIO_MEMBER)));
    assertEquals(
        Cause.INVALID_MEMBERS,
        refusal(
            "example.other", component("\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.Tools\"}")));
  }

  @Test
  void aBrokenMemberIsJudgedBeforeEachLaterRuleOfTheDescriptor() throws IOException {
    String authoring = "\"authoring\":{\"api\":\"0.1.0\",\"entry\":\"a.Tools\"}";
    String studio = "\"studio\":{\"api\":\"1.0.0\"}";
    // Each descriptor breaks one rule that follows the schema, and the finding it gets without the
    // broken member shows that the case reaches the rule.
    var later = new java.util.LinkedHashMap<Cause, String>();
    later.put(Cause.WRONG_ID, descriptor("example.other", "0.5.0", "[]", "[]", "a.Entry"));
    later.put(Cause.UNSUPPORTED_API, descriptor("example.part", "9.0.0", "[]", "[]", "a.Entry"));
    later.put(
        Cause.UNKNOWN_REQUIREMENT,
        descriptor("example.part", "0.5.0", "[\"x.y\"]", "[]", "a.Entry"));
    later.put(
        Cause.UNKNOWN_EXPORT, descriptor("example.part", "0.5.0", "[]", "[\"x\"]", "a.Entry"));
    later.put(Cause.UNKNOWN_ENTRY, descriptor("example.part", "0.5.0", "[]", "[]", "a.Missing"));
    for (var rule : later.entrySet()) {
      assertEquals(
          rule.getKey(),
          refusal("example.part", new Entry("component.json", "{" + rule.getValue() + "}")));
      for (String member : List.of(authoring, studio)) {
        assertEquals(
            Cause.INVALID_MEMBERS,
            refusal(
                "example.part",
                new Entry("component.json", "{" + rule.getValue() + "," + member + "}")),
            rule.getKey() + " with " + member);
      }
    }
  }

  private static String descriptor(
      String id, String api, String requires, String exports, String entry) {
    return "\"id\":\""
        + id
        + "\",\"api\":\""
        + api
        + "\",\"requires\":"
        + requires
        + ",\"exports\":"
        + exports
        + ",\"entry\":\""
        + entry
        + "\"";
  }

  @Test
  void aStudioLevelIsNotJudgedAgainstTheEngine() throws IOException {
    accepted(component("\"studio\":{\"api\":\"999.999.999\",\"entry\":\"a.Pane\"}"));
  }

  @Test
  void anAuthoringLevelIsNotJudgedByTheRegistry() throws IOException {
    accepted(
        component("\"authoring\":{\"api\":\"9.0.0\",\"entry\":\"a.Tools\",\"exports\":[\"x\"]}"));
  }

  @Test
  void aJarThatHoldsWhatItDeclaresHasNoPartFinding() throws IOException {
    assertEquals(Optional.empty(), Jar.partRefusal(accepted(component(""))));
    assertEquals(
        Optional.empty(), Jar.partRefusal(accepted(component(AUTHORING_MEMBER), entry(AUTHORING))));
    assertEquals(
        Optional.empty(), Jar.partRefusal(accepted(component(STUDIO_MEMBER), entry(STUDIO))));
    assertEquals(
        Optional.empty(),
        Jar.partRefusal(
            accepted(
                component(AUTHORING_MEMBER + "," + STUDIO_MEMBER),
                entry(AUTHORING),
                entry(STUDIO))));
  }

  @Test
  void aDeclaredPartTheJarLacksIsMissing() throws IOException {
    assertEquals(
        Optional.of(Cause.MISSING_PART), Jar.partRefusal(accepted(component(AUTHORING_MEMBER))));
    assertEquals(
        Optional.of(Cause.MISSING_PART), Jar.partRefusal(accepted(component(STUDIO_MEMBER))));
  }

  @Test
  void eachPartIsMissingWhenTheOtherIsHeld() throws IOException {
    String both = AUTHORING_MEMBER + "," + STUDIO_MEMBER;

    assertEquals(
        Optional.of(Cause.MISSING_PART), Jar.partRefusal(accepted(component(both), entry(STUDIO))));
    assertEquals(
        Optional.of(Cause.MISSING_PART),
        Jar.partRefusal(accepted(component(both), entry(AUTHORING))));
  }

  @Test
  void aPartNoMemberDeclaresIsUndeclared() throws IOException {
    assertEquals(
        Optional.of(Cause.UNDECLARED_PART),
        Jar.partRefusal(accepted(component(""), entry(AUTHORING))));
    assertEquals(
        Optional.of(Cause.UNDECLARED_PART),
        Jar.partRefusal(accepted(component(""), entry(STUDIO))));
  }

  @Test
  void eachPartIsUndeclaredWhenTheOtherIsDeclared() throws IOException {
    assertEquals(
        Optional.of(Cause.UNDECLARED_PART),
        Jar.partRefusal(accepted(component(AUTHORING_MEMBER), entry(AUTHORING), entry(STUDIO))));
    assertEquals(
        Optional.of(Cause.UNDECLARED_PART),
        Jar.partRefusal(accepted(component(STUDIO_MEMBER), entry(AUTHORING), entry(STUDIO))));
  }

  @Test
  void anyOtherEntryUnderTheDirectoryOfPartsIsUndeclared() throws IOException {
    for (String name :
        List.of(
            "META-INF/assembly/notes.txt",
            "META-INF/assembly/Authoring.jar",
            "META-INF/assembly/sub/authoring.jar",
            "META-INF/assembly/authoring.jar.bak",
            "META-INF/assembly/a/Tool.class")) {
      assertEquals(
          Optional.of(Cause.UNDECLARED_PART),
          Jar.partRefusal(accepted(component(""), entry(name))),
          name);
    }
  }

  @Test
  void aNameThatOnlyLooksLikeTheDirectoryOfPartsIsNoPart() throws IOException {
    Jar.Held held =
        accepted(
            component(""),
            entry("META-INF/assembly"),
            entry("META-INF/assembly-extra/authoring.jar"),
            entry("META-INF/Assembly/authoring.jar"),
            entry("assembly/authoring.jar"),
            entry("x/META-INF/assembly/authoring.jar"));

    assertEquals(Optional.empty(), Jar.partRefusal(held));
    assertEquals(new TreeSet<String>(), held.parts());
  }

  @Test
  void aDirectoryEntryIsNoPart() throws IOException {
    Jar.Held held =
        accepted(
            component(AUTHORING_MEMBER),
            directory("META-INF/"),
            directory("META-INF/assembly/"),
            entry(AUTHORING),
            directory("META-INF/assembly/more/"));

    assertEquals(Optional.empty(), Jar.partRefusal(held));
    assertEquals(new TreeSet<>(Set.of(AUTHORING)), held.parts());
  }

  @Test
  void aMissingPartIsReportedBeforeAnUndeclaredOne() throws IOException {
    assertEquals(
        Optional.of(Cause.MISSING_PART),
        Jar.partRefusal(
            accepted(component(AUTHORING_MEMBER), entry("META-INF/assembly/stray.txt"))));
    assertEquals(
        Optional.of(Cause.MISSING_PART),
        Jar.partRefusal(accepted(component(STUDIO_MEMBER), entry(AUTHORING))));
    assertEquals(
        Optional.of(Cause.MISSING_PART),
        Jar.partRefusal(
            accepted(
                component(AUTHORING_MEMBER + "," + STUDIO_MEMBER),
                entry(STUDIO),
                entry("META-INF/assembly/stray.txt"))));
  }

  @Test
  void aPartsBytesAreThoseTheFingerprintCoversAndItsEntryIsChecked() throws IOException {
    byte[] bytes = archive(component(AUTHORING_MEMBER), new Entry(AUTHORING, "inner jar bytes"));
    Fingerprint locked = Fingerprint.of(bytes);

    byte[] changed = bytes.clone();
    changed[indexOf(changed, "inner jar bytes")] ^= 1;
    assertEquals(Cause.FINGERPRINT_MISMATCH, inspected(locked, changed));

    // The CRC-32 of the part is checked as that of any entry, and the file stays the locked one.
    byte[] crc = bytes.clone();
    crc[indexOf(crc, "inner jar bytes")] ^= 1;
    assertEquals(Cause.CRC_MISMATCH, inspected(Fingerprint.of(crc), crc));
  }

  @Test
  void aPartsSizeCountsTowardTheBoundOfTheJar() throws IOException {
    byte[] bytes = archive(component(AUTHORING_MEMBER), entry(AUTHORING));
    int header = centralHeader(bytes, AUTHORING);
    // The central directory gives the part an uncompressed size past the bound of 64 MiB.
    bytes[header + 27] = 5;

    assertEquals(Cause.ENTRIES_TOO_LARGE, inspected(Fingerprint.of(bytes), bytes));
  }

  private static int indexOf(byte[] bytes, String text) {
    byte[] needle = text.getBytes(StandardCharsets.UTF_8);
    for (int at = 0; at + needle.length <= bytes.length; at++) {
      if (java.util.Arrays.equals(bytes, at, at + needle.length, needle, 0, needle.length)) {
        return at;
      }
    }
    throw new IllegalArgumentException(text);
  }

  /// The offset of the central directory header of an entry.
  private static int centralHeader(byte[] bytes, String name) {
    for (int at = 0; at + 46 <= bytes.length; at++) {
      if (bytes[at] == 0x50 && bytes[at + 1] == 0x4b && bytes[at + 2] == 1 && bytes[at + 3] == 2) {
        int length = (bytes[at + 28] & 0xff) | ((bytes[at + 29] & 0xff) << 8);
        String found = new String(bytes, at + 46, length, StandardCharsets.UTF_8);
        if (found.equals(name)) {
          return at;
        }
      }
    }
    throw new IllegalArgumentException(name);
  }

  private Cause inspected(Fingerprint locked, byte[] bytes) throws IOException {
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(locked.digits() + ".jar"), bytes);
    Reading<Jar.Captured> result = Jar.inspect(site, "example.part", locked, Set.of()).result();
    return assertInstanceOf(Reading.Refused.class, result).refusal().cause();
  }

  private Jar.Held accepted(Entry... entries) throws IOException {
    byte[] bytes = archive(entries);
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), bytes);
    Reading<Jar.Captured> result =
        Jar.inspect(site, "example.part", fingerprint, Set.of()).result();
    var read = assertInstanceOf(Reading.Accepted.class, result);
    return ((Jar.Captured) read.value()).held();
  }

  private Cause refusal(String id, Entry... entries) throws IOException {
    byte[] bytes = archive(entries);
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), bytes);
    Reading<Jar.Captured> result = Jar.inspect(site, id, fingerprint, Set.of()).result();
    return assertInstanceOf(Reading.Refused.class, result).refusal().cause();
  }

  private static Entry entry(String name) {
    return new Entry(name, "data of " + name);
  }

  private static Entry directory(String name) {
    return new Entry(name, "");
  }

  /// The `component.json` of `example.part`, which holds the class `a.Entry` that `archive` adds,
  /// with the given members added.
  private static Entry component(String members) {
    return new Entry(
        "component.json",
        "{\"id\":\"example.part\",\"api\":\"0.5.0\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"a.Entry\""
            + (members.isEmpty() ? "" : "," + members)
            + "}");
  }

  private static byte[] archive(Entry... entries) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (Entry entry : entries) {
        stored(zip, entry.name(), entry.text().getBytes(StandardCharsets.UTF_8));
      }
      stored(zip, "a/Entry.class", "class".getBytes(StandardCharsets.UTF_8));
    }
    return bytes.toByteArray();
  }

  private static void stored(ZipOutputStream zip, String name, byte[] data) throws IOException {
    var crc = new CRC32();
    crc.update(data);

    var member = new ZipEntry(name);
    member.setMethod(ZipEntry.STORED);
    member.setSize(data.length);
    member.setCompressedSize(data.length);
    member.setCrc(crc.getValue());

    zip.putNextEntry(member);
    zip.write(data);
    zip.closeEntry();
  }

  /// An entry used to construct a small jar.
  private record Entry(String name, String text) {}
}
