package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;

/// Pins the reader of an inspection record: it accepts the bytes of a record of the plan and the
/// snapshot it is asked for, and gives empty for every other input. The reader folds each way a
/// record can be wrong into the one empty answer, so neither the member that is at fault nor the
/// order the members are read in shows; what shows is that each rule of the schema, of the order of
/// the renders and of the plan and snapshot the record is for still refuses on its own.
class InspectionRecordTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String OTHER_PLAN = "p-fedcba9876543210";
  private static final String SNAPSHOT = Fingerprint.of(new byte[] {1}).text();
  private static final String HASH = Fingerprint.of(new byte[] {2}).text();
  private static final String ISO = ".ae/plans/" + PLAN + "/renders/iso.change.png";
  private static final String ISO_AFTER = ".ae/plans/" + PLAN + "/renders/iso.after.png";
  private static final String TOP = ".ae/plans/" + PLAN + "/renders/top.after.png";

  private static String entry(String file, String hash) {
    return "{\"file\":\"" + file + "\",\"hash\":\"" + hash + "\"}";
  }

  private static String record(String by, String planId, String renders, String snapshot) {
    return "{\"by\":"
        + by
        + ",\"plan_id\":"
        + planId
        + ",\"renders\":"
        + renders
        + ",\"snapshot\":"
        + snapshot
        + "}";
  }

  private static String quoted(String text) {
    return "\"" + text + "\"";
  }

  // A record of the plan and the snapshot, with the renders given as the text of a JSON array.
  private static String recordOf(String renders) {
    return record(quoted("maintainer"), quoted(PLAN), renders, quoted(SNAPSHOT));
  }

  private static Optional<InspectionRecord> read(String json) {
    return read(json.getBytes(StandardCharsets.UTF_8), PLAN, SNAPSHOT);
  }

  private static Optional<InspectionRecord> read(byte[] bytes, String planId, String snapshot) {
    return switch (InspectionRecord.read(bytes, planId, snapshot)) {
      case Reading.Accepted<InspectionRecord> accepted -> Optional.of(accepted.value());
      case Reading.Refused<InspectionRecord> _ -> Optional.empty();
    };
  }

  private static void assertRefused(String why, String json) {
    assertEquals(Optional.empty(), read(json), why);
  }

  @Test
  void readsARecordItWroteAndGivesItsRendersInCodePointOrder() {
    var record =
        new InspectionRecord(
            "maintainer",
            PLAN,
            SNAPSHOT,
            List.of(
                new InspectionRecord.Render(TOP, HASH), new InspectionRecord.Render(ISO, HASH)));

    Optional<InspectionRecord> read = read(record.toBytes(), PLAN, SNAPSHOT);

    assertEquals(Optional.of(record), read);
    assertEquals(
        List.of(ISO, TOP),
        read.get().renders().stream().map(InspectionRecord.Render::file).toList());
  }

  @Test
  void readsARecordOfOneRenderAndOfSeveralInAscendingOrder() {
    assertTrue(read(recordOf("[" + entry(ISO, HASH) + "]")).isPresent());
    assertTrue(read(recordOf("[" + entry(ISO, HASH) + "," + entry(TOP, HASH) + "]")).isPresent());
  }

  @Test
  void refusesBytesThatAreNotCanonicalJsonOfAnObject() {
    String canonical = recordOf("[" + entry(ISO, HASH) + "]");

    assertRefused("a trailing newline", canonical + "\n");
    assertRefused("spaces between members", canonical.replace(",\"plan_id\"", ", \"plan_id\""));
    assertRefused(
        "members out of order", canonical.replace("{\"by\"", "{\"snapshot\":\"x\",\"by\""));
    assertRefused("not JSON", "by maintainer");
    assertRefused("an array", "[]");
    assertRefused("a string", "\"maintainer\"");
    assertRefused("empty bytes", "");
  }

  @Test
  void refusesARecordThatLacksAMemberOrHasAnotherOne() {
    String renders = "[" + entry(ISO, HASH) + "]";

    assertRefused(
        "no by",
        "{\"plan_id\":"
            + quoted(PLAN)
            + ",\"renders\":"
            + renders
            + ",\"snapshot\":"
            + quoted(SNAPSHOT)
            + "}");
    assertRefused(
        "no plan_id",
        "{\"by\":\"maintainer\",\"renders\":"
            + renders
            + ",\"snapshot\":"
            + quoted(SNAPSHOT)
            + "}");
    assertRefused(
        "no renders",
        "{\"by\":\"maintainer\",\"plan_id\":"
            + quoted(PLAN)
            + ",\"snapshot\":"
            + quoted(SNAPSHOT)
            + "}");
    assertRefused(
        "no snapshot",
        "{\"by\":\"maintainer\",\"plan_id\":" + quoted(PLAN) + ",\"renders\":" + renders + "}");
    assertRefused(
        "another member",
        "{\"by\":\"maintainer\",\"extra\":1,\"plan_id\":"
            + quoted(PLAN)
            + ",\"renders\":"
            + renders
            + ",\"snapshot\":"
            + quoted(SNAPSHOT)
            + "}");
  }

  @Test
  void refusesAMemberOfTheWrongKindOrForm() {
    String renders = "[" + entry(ISO, HASH) + "]";

    for (String by :
        List.of(
            "1",
            "null",
            quoted(""),
            quoted("Maintainer"),
            quoted("1maintainer"),
            quoted("main tainer"),
            quoted("a".repeat(65)))) {
      assertRefused("by " + by, record(by, quoted(PLAN), renders, quoted(SNAPSHOT)));
    }

    for (String planId :
        List.of("1", quoted(""), quoted("p-0123456789abcde"), quoted("p-0123456789ABCDEF"))) {
      assertRefused(
          "plan_id " + planId, record(quoted("maintainer"), planId, renders, quoted(SNAPSHOT)));
    }

    for (String snapshot :
        List.of("1", quoted(""), quoted("sha256:" + "0".repeat(63)), quoted("0".repeat(64)))) {
      assertRefused(
          "snapshot " + snapshot, record(quoted("maintainer"), quoted(PLAN), renders, snapshot));
    }

    for (String listed : List.of("1", "{}", "null", "\"" + ISO + "\"")) {
      assertRefused("renders " + listed, recordOf(listed));
    }
  }

  @Test
  void acceptsTheLongestNameAndRefusesNoRenders() {
    String longest = "a" + "-".repeat(63);

    assertTrue(
        read(record(quoted(longest), quoted(PLAN), "[" + entry(ISO, HASH) + "]", quoted(SNAPSHOT)))
            .isPresent());
    assertRefused("no renders", recordOf("[]"));
  }

  @Test
  void refusesAnEntryThatBreaksTheSchemaOfARender() {
    assertRefused("not an object", recordOf("[\"" + ISO + "\"]"));
    assertRefused("no file", recordOf("[{\"hash\":" + quoted(HASH) + "}]"));
    assertRefused("no hash", recordOf("[{\"file\":" + quoted(ISO) + "}]"));
    assertRefused(
        "another member",
        recordOf("[{\"extra\":1,\"file\":" + quoted(ISO) + ",\"hash\":" + quoted(HASH) + "}]"));
    assertRefused(
        "a file that is not a string", recordOf("[{\"file\":1,\"hash\":" + quoted(HASH) + "}]"));
    assertRefused("a hash that is not a fingerprint", recordOf("[" + entry(ISO, "sha256:0") + "]"));
    assertRefused(
        "a hash of uppercase digits", recordOf("[" + entry(ISO, "sha256:" + "A".repeat(64)) + "]"));
  }

  @Test
  void refusesAFileThatIsNotTheRenderOfAPlan() {
    for (String file :
        List.of(
            ".ae/plans/" + PLAN + "/renders/iso.change.jpg",
            ".ae/plans/" + PLAN + "/renders/side.change.png",
            ".ae/plans/" + PLAN + "/renders/iso.both.png",
            ".ae/plans/" + PLAN + "/iso.change.png",
            "/.ae/plans/" + PLAN + "/renders/iso.change.png",
            "plans/" + PLAN + "/renders/iso.change.png",
            ".ae/plans/" + PLAN + "/renders/iso.change.png/")) {
      assertRefused("file " + file, recordOf("[" + entry(file, HASH) + "]"));
    }
  }

  @Test
  void refusesRendersThatAreNotInStrictlyAscendingOrder() {
    assertRefused("descending", recordOf("[" + entry(TOP, HASH) + "," + entry(ISO, HASH) + "]"));
    assertRefused("repeated", recordOf("[" + entry(ISO, HASH) + "," + entry(ISO, HASH) + "]"));
    assertRefused(
        "a later pair out of order",
        recordOf("[" + entry(ISO, HASH) + "," + entry(TOP, HASH) + "," + entry(ISO, HASH) + "]"));
    // The third entry sorts after the first but before the second, so only a comparison with the
    // entry just before it refuses the record.
    assertRefused(
        "a third entry that sorts between the first two",
        recordOf(
            "[" + entry(ISO_AFTER, HASH) + "," + entry(TOP, HASH) + "," + entry(ISO, HASH) + "]"));
  }

  @Test
  void refusesARecordOfAnotherPlanOrAnotherSnapshot() {
    String renders = "[" + entry(ISO, HASH) + "]";
    byte[] bytes = recordOf(renders).getBytes(StandardCharsets.UTF_8);

    assertEquals(Optional.empty(), read(bytes, OTHER_PLAN, SNAPSHOT));
    assertEquals(Optional.empty(), read(bytes, PLAN, Fingerprint.of(new byte[] {3}).text()));

    // A record that is well formed for another plan is refused for the plan asked for.
    String otherRender = ".ae/plans/" + OTHER_PLAN + "/renders/iso.change.png";

    assertRefused("a render of another plan", recordOf("[" + entry(otherRender, HASH) + "]"));
    assertRefused(
        "a render of another plan among the plan's",
        recordOf("[" + entry(ISO, HASH) + "," + entry(otherRender, HASH) + "]"));
    assertEquals(
        Optional.empty(),
        read(
            record(quoted("maintainer"), quoted(OTHER_PLAN), renders, quoted(SNAPSHOT))
                .getBytes(StandardCharsets.UTF_8),
            PLAN,
            SNAPSHOT));
  }

  @Test
  void keepsRecordsInTheReviewsDirectory() {
    assertEquals(".ae/reviews/" + PLAN + ".json", InspectionRecord.path(PLAN));
  }
}
