package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.junit.jupiter.api.Test;

/// A kind declared data-only is registered as any other kind with no feature and no read is: it
/// keeps its members, it is refused for the same causes, and it takes a name no other kind has.
/// Only what lowers its elements differs.
class RecorderDataOnlyTest {
  private static final Lowerer NONE = _ -> List.of();
  private static final Name BEAM = new Name("beam");
  private static final Member AT = new Member(new Name("at"), Member.Type.BOX);
  private static final Member PEER = new Member(new Name("peer"), Member.Type.ELEMENT);

  private static ElementKind kind(boolean dataOnly, Name name, List<Member> members) {
    return dataOnly
        ? ElementKind.dataOnly(name, members)
        : new ElementKind(name, members, List.of(), List.of(), NONE);
  }

  private static Set<Recorder.Refusal> refused(boolean dataOnly, Name name, List<Member> members) {
    var recorder = new Recorder("shapes");
    recorder.elementKind(kind(dataOnly, name, members));
    return recorder.refused();
  }

  @Test
  void aDataOnlyKindKeepsItsMembersAndHasNoLowerer() {
    var recorder = new Recorder("shapes");
    recorder.elementKind(ElementKind.dataOnly(BEAM, List.of(AT, PEER)));

    Recorder.Kind kind = recorder.accepted().get("beam");

    assertEquals(List.of(AT, PEER), kind.members());
    assertEquals(List.of(), kind.features());
    assertEquals(List.of(), kind.reads());
    assertEquals(new Lowers.DataOnly(), kind.lowers());
    assertEquals(Set.of(), recorder.refused());
  }

  @Test
  void anotherKindKeepsItsLowerer() {
    var recorder = new Recorder("shapes");
    recorder.elementKind(kind(false, BEAM, List.of()));

    assertEquals(new Lowers.Forms(NONE), recorder.accepted().get("beam").lowers());
  }

  @Test
  void aDataOnlyKindIsRefusedForTheCausesOfAnyKind() {
    var cases =
        List.of(
            new Scenario(new Name("site"), List.of(), Cause.KERNEL_NAME),
            new Scenario(BEAM, List.of(AT, AT), Cause.DUPLICATE_MEMBER));

    for (Scenario each : cases) {
      var expected = Set.of(new Recorder.Refusal(each.cause(), each.name().text()));

      assertEquals(expected, refused(true, each.name(), each.members()), each.cause().text());
      assertEquals(expected, refused(false, each.name(), each.members()), each.cause().text());
    }
  }

  @Test
  void aKindThatIsAcceptedIsAcceptedWhetherOrNotItIsDataOnly() {
    assertEquals(Set.of(), refused(true, BEAM, List.of(AT, PEER)));
    assertEquals(Set.of(), refused(false, BEAM, List.of(AT, PEER)));
  }

  @Test
  void aDataOnlyKindAndAnotherKindCannotShareAName() {
    for (boolean first : List.of(true, false)) {
      var recorder = new Recorder("shapes");
      recorder.elementKind(kind(first, BEAM, List.of()));
      recorder.elementKind(kind(!first, BEAM, List.of()));

      assertEquals(Set.of(new Recorder.Refusal(Cause.DUPLICATE, "beam")), recorder.refused());
      assertEquals(List.of("beam"), List.copyOf(recorder.accepted().keySet()));
    }
  }

  /// A kind a registration refuses, with the cause of the refusal.
  private record Scenario(Name name, List<Member> members, Cause cause) {}
}
