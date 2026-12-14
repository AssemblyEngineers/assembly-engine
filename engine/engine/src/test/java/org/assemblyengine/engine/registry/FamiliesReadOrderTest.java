package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Which member of a `families.json` the read refuses first when it breaks the schema in two
/// places. The read ends at the first member that is wrong, so a file with several faults is
/// refused for the one its read order reaches first, and the order of the reads is what these tests
/// pin.
class FamiliesReadOrderTest {
  private static final String BLOCK = "/minecraft:chest";
  private static final String MASK = "{\"fields\": [], \"properties\": [], \"transition\": []}";
  private static final String POST = "{\"lowered\": \"a\", \"property\": \"b\", \"raised\": \"c\"}";
  private static final String CONNECTION =
      "{\"connected\": \"a\", \"direction\": \"north\", \"neighbors\": [{\"sturdy\": \"up\"}],"
          + " \"unconnected\": \"b\"}";

  /// A member of an object under test, with a value that keeps the schema and a value that breaks
  /// it directly at the member.
  private record Member(String name, String valid, String broken) {}

  private static final List<Member> FAMILY =
      List.of(
          new Member("mask", MASK, "5"),
          new Member("default_payload", "\"AAAA\"", "5"),
          new Member("connections", "{}", "5"),
          new Member("physics", "{\"role\": \"falls\"}", "5"),
          new Member("post", POST, "5"),
          new Member("raises_post", "true", "5"),
          new Member("merge", "[]", "5"));

  private static final List<Member> MASK_MEMBERS =
      List.of(
          new Member("properties", "[]", "5"),
          new Member("fields", "[]", "5"),
          new Member("transition", "[]", "5"));

  private static final List<Member> CONNECTION_MEMBERS =
      List.of(
          new Member("direction", "\"north\"", "5"),
          new Member("connected", "\"a\"", "5"),
          new Member("unconnected", "\"b\"", "5"),
          new Member("neighbors", "[{\"sturdy\": \"up\"}]", "5"));

  private static final List<Member> POST_MEMBERS =
      List.of(
          new Member("property", "\"a\"", "5"),
          new Member("raised", "\"b\"", "5"),
          new Member("lowered", "\"c\"", "5"));

  private static final List<Member> BLOCK_NEIGHBOR_MEMBERS =
      List.of(
          new Member("block", "\"minecraft:stone\"", "5"),
          new Member("when", "{\"age\": \"1\"}", "5"));

  private static final List<Member> PHYSICS_MEMBERS =
      List.of(new Member("role", "\"leaf\"", "\"nope\""), new Member("kept", "{}", "{}"));

  @TestFactory
  Stream<DynamicTest> aFamilyIsReadInTheOrderOfItsMembers() {
    return everyPair(FAMILY, BLOCK + "/", body -> "{\"minecraft:chest\": " + body + "}");
  }

  @TestFactory
  Stream<DynamicTest> aMaskIsReadInTheOrderOfItsMembers() {
    return everyPair(MASK_MEMBERS, BLOCK + "/mask/", body -> family("\"mask\": " + body));
  }

  @TestFactory
  Stream<DynamicTest> aConnectionIsReadInTheOrderOfItsMembers() {
    return everyPair(
        CONNECTION_MEMBERS,
        BLOCK + "/connections/power/",
        body -> family("\"mask\": " + MASK + ", \"connections\": {\"power\": " + body + "}"));
  }

  @TestFactory
  Stream<DynamicTest> aPostIsReadInTheOrderOfItsMembers() {
    return everyPair(
        POST_MEMBERS,
        BLOCK + "/post/",
        body -> family("\"mask\": " + MASK + ", \"post\": " + body));
  }

  @TestFactory
  Stream<DynamicTest> aBlockNeighborIsReadInTheOrderOfItsMembers() {
    return everyPair(
        BLOCK_NEIGHBOR_MEMBERS,
        BLOCK + "/connections/power/neighbors/0/",
        body ->
            family(
                "\"mask\": "
                    + MASK
                    + ", \"connections\": {\"power\": "
                    + CONNECTION.replace("{\"sturdy\": \"up\"}", body)
                    + "}"));
  }

  // The role is read before the properties a leaf keeps, which the role decides.
  @TestFactory
  Stream<DynamicTest> aPhysicsIsReadInTheOrderOfItsMembers() {
    return everyPair(
        PHYSICS_MEMBERS,
        BLOCK + "/physics/",
        body -> family("\"mask\": " + MASK + ", \"physics\": " + body));
  }

  @Test
  void keptPropertiesGoOnlyWithALeafBeforeTheyAreCountedOrNamed() {
    String falls =
        family("\"mask\": " + MASK + ", \"physics\": {\"kept\": {}, \"role\": \"falls\"}");
    String empty =
        family("\"mask\": " + MASK + ", \"physics\": {\"kept\": {}, \"role\": \"leaf\"}");
    String named =
        family("\"mask\": " + MASK + ", \"physics\": {\"kept\": {\"Age\": 1}, \"role\": \"leaf\"}");

    assertEquals(BLOCK + "/physics/kept must go only with the role leaf", reason(falls));
    assertEquals(BLOCK + "/physics/kept must have at least one member", reason(empty));
    assertTrue(
        reason(named).startsWith(BLOCK + "/physics/kept/Age must be lowercase letters"),
        reason(named));
  }

  // A neighbor is checked as it is read, so a repeat ends the read before a later entry is.
  @Test
  void neighborsAreCheckedInOrderAndAnEntryBeforeItsRepeat() {
    String neighbors = "[{\"sturdy\": \"up\"}, {\"sturdy\": \"up\"}, {\"sturdy\": 5}]";
    String json = connection(neighbors);

    assertEquals(BLOCK + "/connections/power/neighbors/1 must not repeat an entry", reason(json));
  }

  @Test
  void aNeighborWithASturdyFaceHasNothingElse() {
    String json = connection("[{\"block\": \"minecraft:stone\", \"sturdy\": \"up\"}]");

    assertEquals(
        BLOCK + "/connections/power/neighbors/0/block is not a member of its object", reason(json));
  }

  @Test
  void aNeighborWithoutASturdyFaceNeedsABlock() {
    String json = connection("[{\"when\": {\"age\": \"1\"}}]");

    assertEquals(BLOCK + "/connections/power/neighbors/0 must have the member block", reason(json));
  }

  @Test
  void aDirectionIsOneOfTheSixFaces() {
    String json = connection("[{\"sturdy\": \"above\"}]");

    assertEquals(BLOCK + "/connections/power/neighbors/0/sturdy must be a direction", reason(json));
  }

  // The reads of a mask come before the mask is built, which refuses what the arrays hold.
  @Test
  void aMaskReadsAllItsArraysBeforeItIsBuilt() {
    String json =
        family("\"mask\": {\"fields\": 5, \"properties\": [\"Bad\"], \"transition\": []}");

    assertEquals(BLOCK + "/mask/fields must be an array", reason(json));
  }

  @Test
  void aMaskIsBuiltBeforeTheMembersAfterItAreRead() {
    String json =
        family(
            "\"mask\": {\"fields\": [], \"properties\": [\"Bad\"], \"transition\": []},"
                + " \"default_payload\": 5");

    assertTrue(reason(json).startsWith(BLOCK + "/mask is not accepted"), reason(json));
  }

  @Test
  void aDefaultPayloadIsBuiltBeforeTheMembersAfterItAreRead() {
    String json =
        family("\"mask\": " + MASK + ", \"default_payload\": \"!!!!\", \"connections\": 5");

    assertTrue(reason(json).startsWith(BLOCK + "/default_payload is not accepted"), reason(json));
  }

  @Test
  void aDefaultPayloadIsAStringBeforeItIsBuilt() {
    assertEquals(
        BLOCK + "/default_payload must be a string",
        reason(family("\"mask\": " + MASK + ", \"default_payload\": 5")));
  }

  @Test
  void raisesPostIsTrueWhenItIsPresent() {
    assertEquals(
        BLOCK + "/raises_post must be true",
        reason(family("\"mask\": " + MASK + ", \"raises_post\": false")));
  }

  // The members of the object are checked before any of them is read.
  @Test
  void aMemberOutsideTheFamilyIsRefusedBeforeAnyMemberIsRead() {
    String json = family("\"mask\": 5, \"extra\": 1");

    assertEquals(BLOCK + "/extra is not a member of its object", reason(json));
  }

  @Test
  void aFamilyWithoutAMaskIsRefusedBeforeAnyMemberIsRead() {
    assertEquals(BLOCK + " must have the member mask", reason(family("\"merge\": 5")));
  }

  // Every key is checked before any family is read.
  @Test
  void everyKeyIsCheckedBeforeTheFirstFamilyIsRead() {
    String json = "{\"minecraft:chest\": {\"mask\": 5}, \"Bad\": {}}";

    assertTrue(reason(json).startsWith("/Bad must be a resource location"), reason(json));
  }

  @Test
  void familiesAreReadInTheOrderOfTheirBlocks() {
    String json = "{\"minecraft:barrel\": {\"mask\": 5}, \"minecraft:chest\": {\"mask\": 5}}";

    assertEquals("/minecraft:barrel/mask must be an object", reason(json));
  }

  @Test
  void aFileThatIsNoObjectIsRefusedAsAWhole() {
    assertEquals("the file must be an object", reason("[]"));
  }

  /// The tests, one for every two members of the object, that give a value that breaks the schema
  /// to both and expect the refusal to name the one the read reaches first.
  private static Stream<DynamicTest> everyPair(
      List<Member> members, String pointer, UnaryOperator<String> around) {
    var tests = new ArrayList<DynamicTest>();
    for (int first = 0; first < members.size(); first++) {
      for (int second = first + 1; second < members.size(); second++) {
        Member earlier = members.get(first);
        Member later = members.get(second);
        String json = around.apply(object(members, first, second));
        String name = earlier.name() + " before " + later.name();
        tests.add(
            dynamicTest(
                name,
                () -> {
                  String reason = reason(json);
                  assertTrue(
                      reason.startsWith(pointer + earlier.name() + " "),
                      name + " was refused as " + reason + " for " + json);
                }));
      }
    }
    return tests.stream();
  }

  /// The members of an object, in their order, with the broken value at the two positions.
  private static String object(List<Member> members, int first, int second) {
    var parts = new ArrayList<String>();
    for (int i = 0; i < members.size(); i++) {
      Member member = members.get(i);
      boolean broken = i == first || i == second;
      parts.add("\"" + member.name() + "\": " + (broken ? member.broken() : member.valid()));
    }
    return "{" + String.join(", ", parts) + "}";
  }

  /// The file of one block whose family has the members.
  private static String family(String members) {
    return "{\"minecraft:chest\": {" + members + "}}";
  }

  /// A file whose one connection rule, `power`, lists the neighbors.
  private static String connection(String neighbors) {
    String rule =
        "{\"connected\": \"a\", \"direction\": \"north\", \"neighbors\": "
            + neighbors
            + ", \"unconnected\": \"b\"}";

    return family("\"mask\": " + MASK + ", \"connections\": {\"power\": " + rule + "}");
  }

  /// Why the schema refuses the file.
  private static String reason(String json) {
    var read = assertInstanceOf(ReadResult.Accepted.class, readJson(json));

    var abort =
        assertThrows(
            Abort.class,
            () -> BlockPacks.families(Tree.of(read.value(), Cause.INVALID_MEMBERS, "")));
    return abort.refusal().reason().stripLeading();
  }

  private static ReadResult readJson(String json) {
    return CanonicalJson.readValue(json.getBytes(StandardCharsets.UTF_8));
  }
}
