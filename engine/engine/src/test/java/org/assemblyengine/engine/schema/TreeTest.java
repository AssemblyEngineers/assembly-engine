package org.assemblyengine.engine.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.junit.jupiter.api.Test;

/// Pins the accessors of [Tree] that a reader uses to read a member the schema leaves optional.
class TreeTest {
  private static Tree parse(String json) {
    var read = CanonicalJson.read(json.getBytes(StandardCharsets.UTF_8));
    JsonValue value = ((ReadResult.Accepted) read).value();
    return Tree.of(value, Cause.UNKNOWN, "");
  }

  @Test
  void givesAMemberThatIsPresentWithItsPointer() {
    Tree root = parse("{\"margin\":7}");

    Optional<Tree> margin = root.optional("margin");

    assertEquals(7, margin.orElseThrow().integer());
    var abort = assertThrows(Abort.class, () -> margin.orElseThrow().string());
    assertEquals("/margin must be a string", abort.refusal().reason());
  }

  @Test
  void givesNothingForAMemberThatIsAbsent() {
    Tree root = parse("{\"margin\":7}");

    assertEquals(Optional.empty(), root.optional("range"));
  }

  @Test
  void givesAMemberThatIsNullAsPresent() {
    Tree root = parse("{\"margin\":null}");

    assertTrue(root.optional("margin").isPresent());
  }

  @Test
  void refusesToLookInAValueThatIsNoObject() {
    Tree root = parse("[1]");

    var abort = assertThrows(Abort.class, () -> root.optional("margin"));
    assertEquals("the file must be an object", abort.refusal().reason());
  }

  @Test
  void escapesPointerTokensInChildren() {
    Tree root = parse("{\"a~/b\":[1]}");

    var abort = assertThrows(Abort.class, () -> root.member("a~/b").array().getFirst().string());

    assertEquals("/a~0~1b/0 must be a string", abort.refusal().reason());
  }

  @Test
  void retainsTheModelFailureAsTheCause() {
    Tree member = parse("{\"value\":1}").member("value");
    var cause = new IllegalArgumentException("invalid value");

    var abort =
        assertThrows(
            Abort.class,
            () ->
                member.build(() -> {
                  throw cause;
                }));

    assertEquals("/value is not accepted: invalid value", abort.refusal().reason());
    assertSame(cause, abort.getCause());
  }

  @Test
  void contextualChildrenCarryTheReaderCauseAndFile() {
    Tree root = Tree.of(parse("{\"a~/b\":[1]}").value(), Cause.INVALID_MEMBERS, "cells.json");

    var abort = assertThrows(Abort.class, () -> root.member("a~/b").array().getFirst().string());

    assertEquals(Cause.INVALID_MEMBERS, abort.refusal().cause());
    assertEquals("cells.json /a~0~1b/0 must be a string", abort.refusal().reason());
  }

  @Test
  void anEmptyContextFilePreservesTheReasonWithoutAPrefix() {
    Tree root = Tree.of(parse("{\"value\":1}").value(), Cause.INVALID_MEMBERS, "");

    var rootAbort = assertThrows(Abort.class, root::string);
    var childAbort = assertThrows(Abort.class, () -> root.member("value").string());

    assertEquals("the file must be a string", rootAbort.refusal().reason());
    assertEquals("/value must be a string", childAbort.refusal().reason());
    assertEquals(Optional.empty(), childAbort.refusal().file());
  }

  @Test
  void contextualChildrenCarryThePath() {
    Tree root =
        Tree.of(
            parse("{\"value\":[1]}").value(),
            Cause.INVALID_MEMBERS,
            "the manifest",
            "index/manifest.json");

    var abort = assertThrows(Abort.class, () -> root.member("value").array().getFirst().string());

    assertEquals(Cause.INVALID_MEMBERS, abort.refusal().cause());
    assertEquals("the manifest /value/0 must be a string", abort.refusal().reason());
    assertEquals(Optional.of("index/manifest.json"), abort.refusal().file());
  }

  @Test
  void contextualModelFailureRetainsItsCause() {
    Tree member =
        Tree.of(parse("{\"value\":1}").value(), Cause.INVALID_MEMBERS, "manifest.json")
            .member("value");
    var cause = new IllegalArgumentException("invalid value");

    var abort =
        assertThrows(
            Abort.class,
            () ->
                member.build(() -> {
                  throw cause;
                }));

    assertEquals("manifest.json /value is not accepted: invalid value", abort.refusal().reason());
    assertSame(cause, abort.getCause());
  }

  @Test
  void acceptsTextsInStrictlyAscendingCodePointOrder() {
    var elements = parse("[\"a\",\"b\",\"｡\",\"😀\"]").array();
    var order = new Tree.Ascending();

    for (Tree element : elements) {
      order.accept(element, element.string(), "must come after the one before it");
    }
  }

  @Test
  void refusesTheElementWhoseTextRepeatsTheOneBeforeIt() {
    var elements = parse("[\"a\",\"b\",\"b\"]").array();
    var order = new Tree.Ascending();
    order.accept(elements.get(0), "a", "must come after the one before it");
    order.accept(elements.get(1), "b", "must come after the one before it");

    var abort =
        assertThrows(
            Abort.class,
            () -> order.accept(elements.get(2), "b", "must come after the one before it"));

    assertEquals("/2 must come after the one before it", abort.refusal().reason());
  }

  @Test
  void refusesTheElementWhoseTextComesBeforeTheOneBeforeIt() {
    var elements = parse("[\"b\",\"a\"]").array();
    var order = new Tree.Ascending();
    order.accept(elements.get(0), "b", "must come after the one before it");

    var abort =
        assertThrows(
            Abort.class,
            () -> order.accept(elements.get(1), "a", "must come after the one before it"));

    assertEquals("/1 must come after the one before it", abort.refusal().reason());
  }

  @Test
  void ordersByCodePointAndNotByCodeUnit() {
    var elements = parse("[\"😀\",\"｡\"]").array();
    var order = new Tree.Ascending();
    order.accept(elements.get(0), elements.get(0).string(), "must come after the one before it");

    var abort =
        assertThrows(
            Abort.class,
            () ->
                order.accept(
                    elements.get(1),
                    elements.get(1).string(),
                    "must come after the one before it"));

    assertEquals("/1 must come after the one before it", abort.refusal().reason());
  }
}
