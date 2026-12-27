package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.TakeOutDeclaration;
import org.junit.jupiter.api.Test;

/// What the registry makes of a take-out: it keeps one, checks it when registration ends, so it may
/// come before what it names, and refuses a second call and each rule it breaks.
class RecorderTakeOutTest {
  private static final Name REMOVE = new Name("remove");

  private final Recorder recorder = new Recorder("transport");

  private Role role(String name) {
    return recorder.role(new RoleDeclaration(new Name(name), SpatialClass.SURFACE, Scope.UNSCOPED));
  }

  private void span() {
    recorder.elementKind(
        new ElementKind(
            new Name("span"),
            List.of(Member.choice(REMOVE, "no", "yes")),
            List.of(),
            List.of(),
            _ -> List.of()));
  }

  private Set<Recorder.Refusal> closed() {
    recorder.close();
    return recorder.refused();
  }

  private static Set<Recorder.Refusal> refusal(Cause cause, String member) {
    return Set.of(new Recorder.Refusal(Code.REGISTRATION, cause, member));
  }

  @Test
  void aKindWithAPlaceCanSupplyTheTakeOutChoice() {
    var takeOut = new TakeOutDeclaration(REMOVE, "yes", List.of(role("deck")));
    recorder.takeOut(takeOut);
    var at = new Name("at");
    var place = new PeerPlace(List.of(at), 0, 0, 0, List.of(), List.of(), List.of());
    recorder.elementKind(
        ElementKind.dataOnly(
            new Name("span"),
            List.of(new Member(at, Member.Type.BOX), Member.choice(REMOVE, "no", "yes"))),
        place);
    assertEquals(Set.of(), closed());
    assertEquals(Optional.of(takeOut), recorder.declaredTakeOut());
    assertEquals(Optional.of(place), recorder.accepted().get("span").place());
  }

  @Test
  void aRefusedPlaceStillDeclaresTheTakeOutChoice() {
    recorder.takeOut(new TakeOutDeclaration(REMOVE, "yes", List.of(role("deck"))));
    var place = new PeerPlace(List.of(REMOVE), 0, 0, 0, List.of(), List.of(), List.of());
    recorder.elementKind(
        ElementKind.dataOnly(new Name("span"), List.of(Member.choice(REMOVE, "no", "yes"))), place);
    assertEquals(Set.of(new Recorder.Refusal(Cause.INVALID_PEER_PLACE, "span")), closed());
  }

  @Test
  void aTakeOutMayNameWhatIsDeclaredAfterIt() {
    var declared = new TakeOutDeclaration(REMOVE, "yes", List.of(role("deck")));

    recorder.takeOut(declared);
    span();

    assertEquals(Set.of(), closed());
    assertEquals(Optional.of(declared), recorder.declaredTakeOut());
  }

  @Test
  void aMemberOfAPartKindMayBeNamed() {
    Role deck = role("deck");
    recorder.partKind(
        new PartKind(new Name("post"), List.of(Member.choice(REMOVE, "no", "yes")), _ -> Map.of()));

    recorder.takeOut(new TakeOutDeclaration(REMOVE, "yes", List.of(deck)));

    assertEquals(Set.of(), closed());
  }

  @Test
  void aComponentThatDeclaresNoTakeOutHasNone() {
    span();

    assertEquals(Set.of(), closed());
    assertEquals(Optional.empty(), recorder.declaredTakeOut());
  }

  @Test
  void aSecondCallIsRefused() {
    var declared = new TakeOutDeclaration(REMOVE, "yes", List.of(role("deck")));
    span();

    recorder.takeOut(declared);
    recorder.takeOut(declared);

    assertEquals(refusal(Cause.DUPLICATE_TAKE_OUT, "remove"), closed());
  }

  @Test
  void aTakeOutThatListsNoRoleIsRefused() {
    span();

    recorder.takeOut(new TakeOutDeclaration(REMOVE, "yes", List.of()));

    assertEquals(refusal(Cause.EMPTY_TAKE_OUT, "remove"), closed());
  }

  @Test
  void aRoleListedTwiceIsRefused() {
    Role deck = role("deck");
    span();

    recorder.takeOut(new TakeOutDeclaration(REMOVE, "yes", List.of(deck, deck)));

    assertEquals(refusal(Cause.DUPLICATE_TAKE_OUT_ROLE, "remove"), closed());
  }

  @Test
  void aRoleTheComponentDidNotRegisterIsRefused() {
    Role other =
        new Recorder("building")
            .role(new RoleDeclaration(new Name("wall"), SpatialClass.SURFACE, Scope.UNSCOPED));
    role("deck");
    span();

    recorder.takeOut(new TakeOutDeclaration(REMOVE, "yes", List.of(other)));

    assertEquals(refusal(Cause.UNKNOWN_TAKE_OUT_ROLE, "remove"), closed());
  }

  @Test
  void aMemberNoKindDeclaresWithThatValueIsRefused() {
    Role deck = role("deck");
    span();

    recorder.takeOut(new TakeOutDeclaration(REMOVE, "maybe", List.of(deck)));

    assertEquals(refusal(Cause.UNKNOWN_TAKE_OUT_MEMBER, "remove"), closed());
  }

  @Test
  void aTakeOutIsNullCheckedAndRefusedAfterRegistration() {
    var declared = new TakeOutDeclaration(REMOVE, "yes", List.of(role("deck")));

    assertThrows(NullPointerException.class, () -> recorder.takeOut(null));
    recorder.close();
    assertThrows(IllegalStateException.class, () -> recorder.takeOut(declared));
  }
}
