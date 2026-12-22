package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the element and the settings the worker gives a part: each member type read from its JSON,
/// the type checked before the absence, the reads no plan can answer, and a component's own
/// settings.
class WorkerElementTest {
  private static final int PAYLOAD_FIRST_BYTE = 1;
  private static final int PAYLOAD_SECOND_BYTE = 2;
  private static final int PAYLOAD_THIRD_BYTE = 3;
  private static final int SINGLE_BYTE_PAYLOAD = 1;

  /// Whether the fixture supplies the named answer file.
  private enum AnswerFilePresence {
    HELD,
    ABSENT
  }

  private static final Member.Presence REQUIRED = Member.Presence.REQUIRED;
  private static final Member.Presence OPTIONAL = Member.Presence.OPTIONAL;
  private static final Name PIERS = new Name("piers");
  private static final Name PIER_AT = new Name("at");
  private static final Name PIER_GRADE = new Name("grade");
  private static final Name PIER_SUPPORT = new Name("support");
  private static final Member PIER_RECORDS =
      Member.optional(
          Member.records(
              PIERS,
              Member.required(PIER_AT, Member.Type.INTEGER),
              Member.choice(new Name("kind"), "stone", "steel"),
              Member.optional(Member.number(PIER_GRADE)),
              Member.optional(Member.required(PIER_SUPPORT, Member.Type.ELEMENT))));

  private static Member member(String name, Member.Type type, Member.Presence presence) {
    return new Member(new Name(name), type, presence, List.of(), List.of());
  }

  private static final List<Member> MEMBERS =
      List.of(
          member("area", Member.Type.BOX, REQUIRED),
          member("lanes", Member.Type.INTEGER, OPTIONAL),
          member("path", Member.Type.POSITIONS, REQUIRED),
          member("block", Member.Type.RESOURCE_ID, OPTIONAL),
          new Member(
              new Name("side"),
              Member.Type.CHOICE,
              OPTIONAL,
              List.of("left", "right", "both"),
              List.of()),
          member("grade", Member.Type.NUMBER, OPTIONAL),
          member("bridge", Member.Type.ELEMENT, OPTIONAL),
          member("stops", Member.Type.ELEMENTS, OPTIONAL),
          member("solved", Member.Type.DATA_FILE, OPTIONAL),
          PIER_RECORDS);

  private static JsonArray corner(long x, long y, long z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }

  private static final Map<String, JsonValue> VALUES =
      Map.of(
          "area",
          new JsonObject(Map.of("min", corner(0, 1, 2), "max", corner(3, 4, 5))),
          "lanes",
          new JsonInteger(4),
          "path",
          new JsonArray(List.of(corner(1, 2, 3), corner(-4, 5, 6))),
          "block",
          new JsonString("minecraft:stone"),
          "side",
          new JsonString("both"),
          "grade",
          new JsonString("6.25"),
          "bridge",
          new JsonString("bridge1"),
          "stops",
          new JsonArray(List.of(new JsonString("a"), new JsonString("b"))),
          "solved",
          new JsonString("route3_ab.bin"),
          "piers",
          new JsonArray(
              List.of(
                  pier(
                      new JsonInteger(7),
                      Map.of(
                          "grade",
                          new JsonString("1/3"),
                          "support",
                          new JsonString("unbuilt_pier"))),
                  pier(new JsonInteger(8), Map.of()))));

  private static JsonObject pier(JsonValue at, Map<String, JsonValue> optionalFields) {
    var fields = new LinkedHashMap<>(optionalFields);
    fields.put("at", at);
    fields.put("kind", new JsonString("steel"));
    return new JsonObject(fields);
  }

  private static ByteBuffer bytes(int... values) {
    var buffer = ByteBuffer.allocate(values.length);
    for (int value : values) {
      buffer.put((byte) value);
    }
    return buffer.flip();
  }

  private static Element element(Map<String, JsonValue> values, SiteSettings settings) {
    return new ElementValues(
            "fixture.roads",
            new Name("route3"),
            MEMBERS,
            values,
            bytes(1, 2, 3),
            Map.of("solved", bytes(9, 8)),
            Map.of("bridge", List.of(bytes(5)), "stops", List.of(bytes(6), bytes(7))),
            EditorResult.Presentation.EMPTY)
        .element(settings);
  }

  private static final SiteSettings NO_SETTINGS = new SiteSettings(List.of(), Map.of());

  @Test
  void fallbackReadsUseWrittenScalarsEvenWithoutPresentation() {
    var element = element(VALUES, NO_SETTINGS);
    var record = element.record(PIERS, 0);

    assertEquals(4, element.integerOrDefault(MEMBERS.get(1)));
    assertEquals(new Rational(25, 4), element.numberOrDefault(MEMBERS.get(5)));
    assertEquals(2, element.choiceOrDefault(MEMBERS.get(4)));
    assertEquals(7, record.integerOrDefault(PIER_RECORDS.fields().get(0)));
    assertEquals(new Rational(1, 3), record.numberOrDefault(PIER_RECORDS.fields().get(2)));
    assertEquals(1, record.choiceOrDefault(PIER_RECORDS.fields().get(1)));
  }

  @Test
  void fallbackReadsRefuseUnsetOrMismatchedDeclarationsWithoutInventingAValue() {
    var element = element(Map.of("piers", VALUES.get("piers")), NO_SETTINGS);
    var row = element.record(PIERS, 1);
    var lanes = MEMBERS.get(1);
    var grade = PIER_RECORDS.fields().get(2);

    assertThrows(IllegalArgumentException.class, () -> element.integerOrDefault(lanes));
    assertThrows(IllegalArgumentException.class, () -> element.numberOrDefault(grade));
    assertThrows(IllegalArgumentException.class, () -> element.choiceOrDefault(MEMBERS.get(4)));
    assertThrows(IllegalArgumentException.class, () -> row.numberOrDefault(grade));
    assertThrows(IllegalArgumentException.class, () -> row.integerOrDefault(lanes));
    var differentChoices = Member.choice(new Name("kind"), "steel", "stone");
    assertThrows(IllegalArgumentException.class, () -> row.choiceOrDefault(differentChoices));
  }

  @Test
  void eachTypeIsReadFromItsJson() {
    Element element = element(VALUES, NO_SETTINGS);

    assertEquals(new Name("route3"), element.name());
    assertEquals(
        new Box(new Position(0, 1, 2), new Position(3, 4, 5)), element.box(new Name("area")));
    assertEquals(4, element.integer(new Name("lanes")));
    assertEquals(
        List.of(new Position(1, 2, 3), new Position(-4, 5, 6)),
        element.positions(new Name("path")));
    assertEquals("minecraft:stone", element.resourceId(new Name("block")));
    assertEquals(2, element.choice(new Name("side")));
    assertEquals(new Rational(25, 4), element.number(new Name("grade")));
    assertEquals(new Name("bridge1"), element.element(new Name("bridge")));
    assertEquals(2, element.count(new Name("stops")));
    assertEquals(new Name("b"), element.element(new Name("stops"), 1));
    assertEquals(bytes(9, 8), element.dataFile(new Name("solved")));
    assertEquals(2, element.count(PIERS));
    assertEquals(7, element.record(PIERS, 0).integer(PIER_AT));
    assertEquals(1, element.record(PIERS, 0).choice(new Name("kind")));
    assertEquals(bytes(1, 2, 3), element.digest());
    assertEquals(bytes(5), element.digestOf(new Name("bridge")));
    assertEquals(bytes(7), element.digestOf(new Name("stops"), 1));
  }

  @Test
  void aWorkerRecordDecodesPresentFieldsAndDistinguishesOmission() {
    Element element = element(VALUES, NO_SETTINGS);
    RecordValue detailed = element.record(PIERS, 0);
    RecordValue plain = element.record(PIERS, 1);

    assertTrue(detailed.has(PIER_GRADE));
    assertTrue(detailed.has(PIER_SUPPORT));
    assertEquals(new Rational(1, 3), detailed.number(PIER_GRADE));
    assertEquals(new Name("unbuilt_pier"), detailed.element(PIER_SUPPORT));

    assertFalse(plain.has(PIER_GRADE));
    assertFalse(plain.has(PIER_SUPPORT));
    assertThrows(IllegalStateException.class, () -> plain.number(PIER_GRADE));
    assertThrows(IllegalStateException.class, () -> plain.element(PIER_SUPPORT));
  }

  @Test
  void aWorkerRecordChecksTheFieldDeclarationBeforeLookingAtItsValue() {
    RecordValue plain = element(VALUES, NO_SETTINGS).record(PIERS, 1);
    var unknown = new Name("unknown");

    assertThrows(IllegalArgumentException.class, () -> plain.has(PIER_AT));
    assertThrows(IllegalArgumentException.class, () -> plain.has(unknown));
    assertThrows(NullPointerException.class, () -> plain.has(null));

    assertThrows(IllegalArgumentException.class, () -> plain.number(PIER_SUPPORT));
    assertThrows(IllegalArgumentException.class, () -> plain.element(PIER_GRADE));
    assertThrows(IllegalArgumentException.class, () -> plain.number(unknown));
    assertThrows(NullPointerException.class, () -> plain.number(null));
    assertThrows(NullPointerException.class, () -> plain.element(null));
  }

  @Test
  void aWorkerRecordRejectsInvalidNumberAndElementValues() {
    var at = new JsonInteger(7);
    for (JsonValue invalid : List.of(new JsonInteger(1), new JsonString("1/0"))) {
      var record = new WorkerRecord(PIER_RECORDS, pier(at, Map.of("grade", invalid)), Map.of());
      assertThrows(IllegalArgumentException.class, () -> record.number(PIER_GRADE));
    }

    var invalidName = new JsonString("Invalid");
    var record = new WorkerRecord(PIER_RECORDS, pier(at, Map.of("support", invalidName)), Map.of());
    assertThrows(IllegalArgumentException.class, () -> record.element(PIER_SUPPORT));
  }

  @Test
  void thePrinterUsesDeclarationOrderAndLeavesOmittedFieldsOut() {
    var detailed =
        pier(
            new JsonInteger(7),
            Map.of("grade", new JsonString("2/6"), "support", new JsonString("unbuilt_pier")));
    var plain = pier(new JsonInteger(8), Map.of());
    var rows = new JsonArray(List.of(detailed, plain));

    var edited = assertInstanceOf(MemberEdit.Edited.class, printPiers(rows));

    assertEquals(
        """
        route route3 {
          piers = [
            { at = 7 kind = steel grade = 1/3 support = unbuilt_pier },
            { at = 8 kind = steel }
          ]
        }\
        """,
        edited.block());
  }

  @Test
  void thePrinterRejectsExplicitNullAndMalformedRecordFieldValues() {
    var at = new JsonInteger(7);
    for (JsonValue invalid : List.of(JsonNull.NULL, new JsonString("1/0"))) {
      var rows = new JsonArray(List.of(pier(at, Map.of("grade", invalid))));
      assertInstanceOf(MemberEdit.InvalidValue.class, printPiers(rows), invalid.toString());
    }

    var rows = new JsonArray(List.of(pier(at, Map.of("support", new JsonString("Invalid")))));
    assertInstanceOf(MemberEdit.InvalidValue.class, printPiers(rows));
  }

  /// Prints a JSON edit using the same pier field declarations the worker reads.
  private static MemberEdit printPiers(JsonArray rows) {
    var fields =
        PIER_RECORDS.fields().stream()
            .map(field ->
                new EditorResult.Field(
                    field.name().text(),
                    field.type().name(),
                    field.presence() == OPTIONAL,
                    field.choices()))
            .toList();
    var declaration = new MemberEdit.Declaration("RECORDS", true, List.of(), fields);

    var engine = new Engine(Path.of("."));
    String path = "route.ae";
    byte[] source = "route route3 {}".getBytes(StandardCharsets.UTF_8);
    var start = new Place.Position(path, 1, 1);
    return engine.printMember(
        path,
        source,
        start,
        Map.of("piers", declaration),
        "piers",
        rows,
        List.of(),
        Map.of(),
        Map.of());
  }

  @Test
  void eachBufferReadStartsAfreshAndIsReadOnly() {
    Element element = element(VALUES, NO_SETTINGS);

    element.dataFile(new Name("solved")).get();
    assertEquals(2, element.dataFile(new Name("solved")).remaining());
    element.digest().get();
    assertEquals(3, element.digest().remaining());
    assertTrue(element.digestOf(new Name("bridge")).isReadOnly());
  }

  @Test
  void solvedDataReadsOnlyThePayloadEvenWithUnrelatedContext() {
    byte[] context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"other\",\"protections\":[]}"
            .getBytes(StandardCharsets.UTF_8);
    byte[] envelope = Engine.solvedEnvelope(context, new byte[] {1, 2, 3});
    Element element =
        dataFileElement(
            Member.solvedDataFile(new Name("answer")), envelope, AnswerFilePresence.HELD);

    ByteBuffer first = element.dataFile(new Name("answer"));
    ByteBuffer second = element.dataFile(new Name("answer"));
    assertTrue(first.isReadOnly());
    assertTrue(second.isReadOnly());
    assertEquals(bytes(PAYLOAD_FIRST_BYTE, PAYLOAD_SECOND_BYTE, PAYLOAD_THIRD_BYTE), first);
    first.get();
    assertEquals(bytes(PAYLOAD_FIRST_BYTE, PAYLOAD_SECOND_BYTE, PAYLOAD_THIRD_BYTE), second);
    assertEquals(
        bytes(PAYLOAD_FIRST_BYTE, PAYLOAD_SECOND_BYTE, PAYLOAD_THIRD_BYTE),
        element.dataFile(new Name("answer")));
  }

  @Test
  void theDigestOfASolvedMemberCoversItsPayloadInANewReadOnlyBufferOnEachCall() throws Exception {
    byte[] context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"other\",\"protections\":[]}"
            .getBytes(StandardCharsets.UTF_8);
    byte[] payload = {1, 2, 3};
    Element element =
        dataFileElement(
            Member.solvedDataFile(new Name("answer")),
            Engine.solvedEnvelope(context, payload),
            AnswerFilePresence.HELD);
    ByteBuffer digest = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(payload));

    ByteBuffer first = element.dataFileDigest(new Name("answer"));
    assertTrue(first.isReadOnly());
    assertEquals(digest, first);
    first.get();
    assertEquals(digest, element.dataFileDigest(new Name("answer")));
  }

  @Test
  void solvedDataRejectsMalformedAndUnsupportedFilesWhenRead() {
    byte[] context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"other\",\"protections\":[]}"
            .getBytes(StandardCharsets.UTF_8);
    byte[] unsupported = Engine.solvedEnvelope(context, new byte[] {1});
    unsupported[8] = 2;
    for (byte[] invalid : List.of(new byte[] {1, 2, 3}, unsupported)) {
      Element element =
          dataFileElement(
              Member.solvedDataFile(new Name("answer")), invalid, AnswerFilePresence.HELD);
      IllegalStateException failure =
          assertThrows(IllegalStateException.class, () -> element.dataFile(new Name("answer")));
      assertEquals("invalid solved data: answer", failure.getMessage());
      IllegalStateException digestFailure =
          assertThrows(
              IllegalStateException.class, () -> element.dataFileDigest(new Name("answer")));
      assertEquals("invalid solved data: answer", digestFailure.getMessage());
    }
  }

  @Test
  void theDigestOfADataFileThrowsWhatAReadOfItsBytesThrows() {
    byte[] file = {1, 2, 3};
    Element absent =
        dataFileElement(
            member("answer", Member.Type.DATA_FILE, OPTIONAL), file, AnswerFilePresence.ABSENT);
    assertEquals(
        "route3 leaves out answer",
        assertThrows(IllegalStateException.class, () -> absent.dataFileDigest(new Name("answer")))
            .getMessage());
    assertThrows(
        IllegalArgumentException.class, () -> absent.dataFileDigest(new Name("undeclared")));
    assertThrows(NullPointerException.class, () -> absent.dataFileDigest(null));

    Element wrongType =
        dataFileElement(
            member("answer", Member.Type.INTEGER, OPTIONAL), file, AnswerFilePresence.ABSENT);
    assertThrows(
        IllegalArgumentException.class, () -> wrongType.dataFileDigest(new Name("answer")));
  }

  @Test
  void rawDataKeepsMagicAndDataFileErrorsKeepTheirPrecedence() {
    byte[] magic = "AEJOBDAT".getBytes(StandardCharsets.UTF_8);
    Element raw =
        dataFileElement(
            member("answer", Member.Type.DATA_FILE, OPTIONAL), magic, AnswerFilePresence.HELD);
    assertEquals(ByteBuffer.wrap(magic), raw.dataFile(new Name("answer")));

    Element absent =
        dataFileElement(
            Member.solvedDataFile(new Name("answer")), magic, AnswerFilePresence.ABSENT);
    assertEquals(
        "route3 leaves out answer",
        assertThrows(IllegalStateException.class, () -> absent.dataFile(new Name("answer")))
            .getMessage());
    Element wrongType =
        dataFileElement(
            member("answer", Member.Type.INTEGER, OPTIONAL), magic, AnswerFilePresence.ABSENT);
    assertThrows(IllegalArgumentException.class, () -> wrongType.dataFile(new Name("answer")));

    Element missing =
        new ElementValues(
                "fixture.roads",
                new Name("route3"),
                List.of(Member.solvedDataFile(new Name("answer"))),
                Map.of("answer", new JsonString("answer.bin")),
                bytes(SINGLE_BYTE_PAYLOAD),
                Map.of(),
                Map.of(),
                EditorResult.Presentation.EMPTY)
            .element(NO_SETTINGS);
    assertEquals(
        "the worker was not given the file of answer",
        assertThrows(IllegalStateException.class, () -> missing.dataFile(new Name("answer")))
            .getMessage());
  }

  @Test
  void aKitMemberReadsTheKitTheWorkerWasGivenAndNoOtherMemberDoes() {
    var name = new Name("answer");
    var kit =
        (Kit)
            Proxy.newProxyInstance(
                Kit.class.getClassLoader(), new Class<?>[] {Kit.class}, (_, _, _) -> null);

    assertSame(kit, kitElement(Member.kitFile(name), Map.of("answer", kit)).kit(name));
    var withFinding = kitElement(Member.kitFile(name), Map.of());
    assertEquals(
        "the worker has no kit for answer, since its file has a finding or was not given to the"
            + " worker",
        assertThrows(IllegalStateException.class, () -> withFinding.kit(name)).getMessage());
    var raw = kitElement(new Member(name, Member.Type.DATA_FILE), Map.of("answer", kit));
    assertEquals(
        "the kind of route3 declares no kit member answer",
        assertThrows(IllegalArgumentException.class, () -> raw.kit(name)).getMessage());
  }

  private static Element kitElement(Member member, Map<String, Kit> kits) {
    return new ElementValues(
            "fixture.roads",
            new Name("route3"),
            List.of(member),
            Map.of("answer", new JsonString("answer.aekit")),
            bytes(SINGLE_BYTE_PAYLOAD),
            Map.of(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            kits)
        .element(NO_SETTINGS);
  }

  private static Element dataFileElement(Member member, byte[] file, AnswerFilePresence presence) {
    return new ElementValues(
            "fixture.roads",
            new Name("route3"),
            List.of(member),
            presence == AnswerFilePresence.HELD
                ? Map.of("answer", new JsonString("answer.bin"))
                : Map.of(),
            bytes(SINGLE_BYTE_PAYLOAD),
            Map.of("answer", ByteBuffer.wrap(file)),
            Map.of(),
            EditorResult.Presentation.EMPTY)
        .element(NO_SETTINGS);
  }

  @Test
  void numbersAreReducedHoweverTheyAreSpelled() {
    Member grade = member("grade", Member.Type.NUMBER, REQUIRED);

    assertEquals(new Rational(5, 2), Values.number(grade, new JsonString("2.50")));
    assertEquals(new Rational(-1, 6), Values.number(grade, new JsonString("-2/12")));
    assertEquals(new Rational(3, 1), Values.number(grade, new JsonString("3")));
    assertEquals(new Rational(0, 1), Values.number(grade, new JsonString("-0")));
    assertThrows(IllegalArgumentException.class, () -> Values.number(grade, new JsonString("1/0")));
    assertThrows(IllegalArgumentException.class, () -> Values.number(grade, new JsonString("1e3")));
  }

  @Test
  void hasIsForAnOptionalMemberAlone() {
    Element element = element(Map.of("area", VALUES.get("area")), NO_SETTINGS);

    assertFalse(element.has(new Name("lanes")));
    assertTrue(element(VALUES, NO_SETTINGS).has(new Name("lanes")));
    assertThrows(IllegalArgumentException.class, () -> element.has(new Name("area")));
    assertThrows(IllegalArgumentException.class, () -> element.has(new Name("nothing")));
    assertThrows(NullPointerException.class, () -> element.has(null));
  }

  @Test
  void anIntegerListIsReadInOrderWithItsRepeatsAndTheEndsOfALong() {
    var radius = new Name("radius");
    var heights = new Name("heights");
    List<Member> members =
        List.of(
            member("radius", Member.Type.INTEGERS, OPTIONAL),
            member("heights", Member.Type.INTEGERS, REQUIRED),
            member("lanes", Member.Type.INTEGER, OPTIONAL));
    Map<String, JsonValue> values =
        Map.of(
            "radius",
            new JsonArray(
                List.of(
                    new JsonInteger(3),
                    new JsonInteger(Long.MIN_VALUE),
                    new JsonInteger(0),
                    new JsonInteger(Long.MAX_VALUE),
                    new JsonInteger(3))),
            "heights",
            new JsonArray(List.of()));
    Element element = integersElement(members, values);

    assertEquals(List.of(3L, Long.MIN_VALUE, 0L, Long.MAX_VALUE, 3L), element.integers(radius));
    assertEquals(List.of(), element.integers(heights));
    assertTrue(element.has(radius));
    assertThrows(UnsupportedOperationException.class, () -> element.integers(radius).add(1L));
    assertThrows(IllegalArgumentException.class, () -> element.integer(radius));
    assertThrows(IllegalArgumentException.class, () -> element.positions(radius));
    assertThrows(IllegalArgumentException.class, () -> element.integers(new Name("lanes")));
    assertThrows(IllegalArgumentException.class, () -> element.integers(new Name("nothing")));
    assertThrows(NullPointerException.class, () -> element.integers(null));

    Element absent = integersElement(members, Map.of());
    assertFalse(absent.has(radius));
    assertThrows(IllegalStateException.class, () -> absent.integers(radius));
  }

  @Test
  void anIntegerListThatHoldsAnythingButIntegersIsRefusedWhenRead() {
    List<Member> members = List.of(member("radius", Member.Type.INTEGERS, REQUIRED));
    var radius = new Name("radius");

    for (JsonValue value :
        List.<JsonValue>of(
            new JsonInteger(3),
            new JsonArray(List.of(new JsonString("3"))),
            new JsonArray(List.of(new JsonArray(List.of(new JsonInteger(3))))))) {
      Element element = integersElement(members, Map.of("radius", value));
      assertThrows(
          IllegalArgumentException.class, () -> element.integers(radius), value.toString());
    }
  }

  private static Element integersElement(List<Member> members, Map<String, JsonValue> values) {
    return new ElementValues(
            "fixture.earthworks",
            new Name("line1"),
            members,
            values,
            bytes(1),
            Map.of(),
            Map.of(),
            EditorResult.Presentation.EMPTY)
        .element(NO_SETTINGS);
  }

  @Test
  void aSolverReadsALocalNameAsAnIntegerIsRead() {
    var main = new Name("main");
    var guide = new Name("name");
    var members =
        List.of(
            Member.optional(Member.refersToName(main, new Name("guide"))),
            Member.records(
                new Name("guides"),
                Member.optional(Member.definesName(guide, new Name("guide"))),
                new Member(new Name("rise"), Member.Type.INTEGER)));
    var row = new JsonObject(Map.of("name", new JsonString("deck"), "rise", new JsonInteger(0)));
    Element element =
        new ElementValues(
                "fixture.roads",
                new Name("route3"),
                members,
                Map.of("guides", new JsonArray(List.of(row))),
                bytes(1),
                Map.of(),
                Map.of(),
                EditorResult.Presentation.EMPTY)
            .element(NO_SETTINGS);
    RecordValue record = element.record(new Name("guides"), 0);

    assertEquals(new Name("deck"), record.name(guide));
    assertThrows(IllegalArgumentException.class, () -> record.name(new Name("rise")));
    assertThrows(IllegalArgumentException.class, () -> record.element(guide));
    assertThrows(NullPointerException.class, () -> record.name(null));
    assertThrows(IllegalStateException.class, () -> element.name(main));
    assertThrows(IllegalArgumentException.class, () -> element.name(new Name("guides")));
    assertThrows(IllegalArgumentException.class, () -> element.element(main));
    assertThrows(NullPointerException.class, () -> element.name(null));
  }

  @Test
  void theTypeIsCheckedBeforeTheAbsence() {
    Element element = element(Map.of(), NO_SETTINGS);

    assertThrows(IllegalArgumentException.class, () -> element.integer(new Name("area")));
    assertThrows(IllegalStateException.class, () -> element.integer(new Name("lanes")));
    assertThrows(IllegalStateException.class, () -> element.box(new Name("area")));
    assertThrows(IllegalArgumentException.class, () -> element.count(new Name("lanes")));
    assertThrows(IllegalStateException.class, () -> element.count(new Name("stops")));
    assertThrows(IllegalStateException.class, () -> element.record(new Name("piers"), 5));
    assertThrows(IllegalStateException.class, () -> element.element(new Name("stops"), 9));
    assertThrows(IllegalStateException.class, () -> element.dataFile(new Name("solved")));
  }

  @Test
  void anIndexBeyondTheListIsRefused() {
    Element element = element(VALUES, NO_SETTINGS);

    assertThrows(IllegalArgumentException.class, () -> element.element(new Name("stops"), 2));
    assertThrows(IllegalArgumentException.class, () -> element.element(new Name("stops"), -1));
    assertThrows(IllegalArgumentException.class, () -> element.record(PIERS, 2));
    assertThrows(IllegalArgumentException.class, () -> element.digestOf(new Name("stops"), 2));
    assertThrows(
        IllegalArgumentException.class,
        () -> element.record(new Name("piers"), 0).integer(new Name("kind")));
  }

  @Test
  void aDigestIsReadOnlyThroughAMemberWhoseDigestTheKindReads() {
    Element element = element(VALUES, NO_SETTINGS);

    assertThrows(IllegalArgumentException.class, () -> element.digestOf(new Name("bridge"), 0));
    assertThrows(IllegalArgumentException.class, () -> element.digestOf(new Name("stops")));
    assertThrows(IllegalArgumentException.class, () -> element.digestOf(new Name("area")));
    assertThrows(
        IllegalStateException.class,
        () -> element(Map.of(), NO_SETTINGS).digestOf(new Name("bridge")));
  }

  @Test
  void noPlanRunsInTheWorkerSoFeaturesAndFacetsAreNotRead() {
    Element element = element(VALUES, NO_SETTINGS);
    var role = new RoleName("shapes:deck");

    assertThrows(
        IllegalStateException.class, () -> element.feature(new Name("bridge"), new Name("span")));
    assertThrows(
        IllegalStateException.class, () -> element.feature(new Name("stops"), 0, new Name("span")));
    assertThrows(IllegalStateException.class, () -> element.facet(new Name("bridge"), role));
    assertThrows(IllegalStateException.class, () -> element.facet(new Name("stops"), 0, role));
    assertThrows(
        IllegalStateException.class, () -> element.composedFacet(new Name("bridge"), role));
    assertThrows(
        IllegalStateException.class, () -> element.composedFacet(new Name("stops"), 0, role));
  }

  @Test
  void anElementReadsItsOwnComponentsSettingsFromTheSitesBlockWhenTheSiteUsesIt() {
    var transport =
        Optional.of(
            new SettingsDeclaration(
                new Name("transport"),
                List.of(member("max_grade", Member.Type.INTEGER, REQUIRED))));
    var block = Map.of("transport", Map.<String, JsonValue>of("max_grade", new JsonInteger(6)));

    var used =
        new SiteSettings(
            List.of(new SiteSettings.Component("fixture.roads", true, transport)), block);
    assertEquals(6, element(VALUES, used).setting(new Name("max_grade")).integer());
    assertThrows(
        IllegalArgumentException.class, () -> element(VALUES, used).setting(new Name("speed")));

    var unused =
        new SiteSettings(
            List.of(new SiteSettings.Component("fixture.roads", false, transport)), block);
    IllegalStateException absent =
        assertThrows(
            IllegalStateException.class,
            () -> element(VALUES, unused).setting(new Name("max_grade")).integer());
    assertEquals("max_grade in settings transport", absent.getMessage());

    var none =
        new SiteSettings(
            List.of(new SiteSettings.Component("fixture.roads", true, Optional.empty())), block);
    assertThrows(
        IllegalArgumentException.class, () -> element(VALUES, none).setting(new Name("max_grade")));
  }

  @Test
  void aSettingRecordReadsWrittenScalarsButHasNoRegisteredDefaults() {
    var width = Member.required(new Name("width"), Member.Type.INTEGER);
    var offset = Member.optional(new Name("offset"), Member.Type.INTEGER);
    var layouts = Member.records(new Name("layouts"), width, offset);
    var transport = new SettingsDeclaration(new Name("transport"), List.of(layouts));
    var rows = new JsonArray(List.of(new JsonObject(Map.of("width", new JsonInteger(8)))));
    var used =
        new SiteSettings(
            List.of(new SiteSettings.Component("fixture.roads", true, Optional.of(transport))),
            Map.of("transport", Map.of("layouts", rows)));

    var record = element(VALUES, used).setting(layouts.name()).record(0);

    assertEquals(8, record.integerOrDefault(width));
    assertFalse(record.has(offset.name()));
    assertThrows(IllegalArgumentException.class, () -> record.integerOrDefault(offset));
  }

  @Test
  void aValueOfAMemberTheKindDoesNotDeclareIsRefused() {
    assertThrows(
        IllegalArgumentException.class,
        () -> element(Map.of("speed", new JsonInteger(1)), NO_SETTINGS));
  }
}
