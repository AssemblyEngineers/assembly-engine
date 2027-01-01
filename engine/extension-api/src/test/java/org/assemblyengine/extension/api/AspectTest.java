package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The declaration is a value shared across component loaders, with no mutable inputs.
class AspectTest {
  private static final Name PITCH = new Name("pitch");
  private static final Aspect.Id TUNABLE = new Aspect.Id("sample.music", new Name("tunable"));
  private static final Aspect.Need NEED = new Aspect.Need(PITCH, Member.Type.INTEGER);

  @Test
  void copiesTheNeedsAndClaimsAndRejectsNulls() {
    var supplied = new ArrayList<>(List.of(NEED));
    var aspect = new Aspect(TUNABLE, supplied);
    supplied.clear();
    assertEquals(List.of(NEED), aspect.needs());
    assertThrows(UnsupportedOperationException.class, () -> aspect.needs().clear());
    assertThrows(NullPointerException.class, () -> new Aspect(null, List.of(NEED)));
    assertThrows(NullPointerException.class, () -> new Aspect(TUNABLE, null));
    assertThrows(NullPointerException.class, () -> new Aspect.Need(null, Member.Type.INTEGER));
    assertThrows(NullPointerException.class, () -> new Aspect.Need(PITCH, null));
    assertThrows(NullPointerException.class, () -> new Aspect.Id(null, PITCH));
    assertThrows(NullPointerException.class, () -> new Aspect.Id("sample", null));
    for (String invalid : List.of("", ".sample", "sample.", "sample..music", "sample.Music", "2")) {
      assertThrows(IllegalArgumentException.class, () -> new Aspect.Id(invalid, PITCH));
    }
    var ids = new Aspect.Id[] {TUNABLE};
    var kind = new ElementKind(new Name("bell")).withAspects(ids);
    ids[0] = null;
    assertEquals(List.of(TUNABLE), kind.aspects());
    assertThrows(UnsupportedOperationException.class, () -> kind.aspects().clear());
    assertThrows(NullPointerException.class, () -> kind.withAspects(ids));
    assertThrows(NullPointerException.class, () -> kind.withAspects((Aspect.Id[]) null));
    assertEquals(List.of(), kind.withAspects().aspects());
  }

  @Test
  void keepsClaimsAndLoweringPromisesWhenCopiedOrReconstructed() {
    var members = List.of(Member.required(PITCH, Member.Type.INTEGER));
    var name = new Name("bell");
    var data = ElementKind.dataOnly(name, members).withAspects(TUNABLE);
    var check =
        ElementKind.noCells(name, members, List.of(), ignored -> List.of()).withAspects(TUNABLE);
    assertTrue(data.dataOnly());
    assertTrue(check.requiresEmptyForms());
    for (var kind : List.of(data, check)) {
      var copy = kind.withPresentation(new MemberPresentation.Kind(List.of(), List.of()));
      var rebuilt =
          new ElementKind(
              copy.name(),
              copy.members(),
              copy.features(),
              copy.reads(),
              copy.lowerer(),
              copy.presentation(),
              copy.aspects());
      assertEquals(kind, rebuilt);
      assertEquals(List.of(TUNABLE), rebuilt.aspects());
    }
  }
}
