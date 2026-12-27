package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.schema.ReferencePlaceShape;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;

/// Checks registration against the kind's members, including incompatible roles and omissions.
class PeerPlaceRegistrationConformanceTest {
  private static final Name PATH = new Name("path");
  private static final Name PAD = new Name("pad");
  private static final Name POINT = new Name("point");
  private static final Name SPAN = new Name("span");
  private static final Name LIST = new Name("list");
  private static final Name ANCHOR = new Name("anchor");
  private static final Name SUPPORTS = new Name("supports");
  private static final Name MISSING = new Name("missing");
  private static final Name SCALE = new Name("scale");
  private static final List<Member> MEMBERS =
      List.of(
          new Member(PATH, Member.Type.POSITIONS),
          new Member(PAD, Member.Type.BOX),
          Member.optional(POINT, Member.Type.INTEGERS),
          Member.optional(LIST, Member.Type.INTEGERS),
          Member.optional(SPAN, Member.Type.INTEGER),
          Member.number(SCALE),
          Member.optional(ANCHOR, Member.Type.ELEMENT),
          Member.optional(SUPPORTS, Member.Type.ELEMENTS));
  private static final ElementKind KIND =
      new ElementKind(
          new Name("trace"),
          MEMBERS,
          List.of(),
          List.of(new Read.OfDigest(ANCHOR)),
          _ -> List.of());
  private static final PeerPlace PLACE =
      new PeerPlace(
          List.of(PATH, PAD, POINT),
          1,
          2,
          3,
          List.of(SPAN, LIST),
          List.of(LIST),
          List.of(ANCHOR, SUPPORTS));

  @Test
  void referencePathsShareTheKindNamespaceAndAllowForwardDeclarations() {
    var recorder = new Recorder("near");
    var place =
        new ReferencePlace(
            "outline_1",
            List.of(
                ReferencePlace.Path.reference(
                    "anchor",
                    Member.Type.ELEMENT,
                    "fixture.near",
                    "style",
                    List.of(ReferencePlace.Path.value("pad", Member.Type.INTEGER)))),
            _ -> Optional.empty());
    assertThrows(
        NullPointerException.class, () -> recorder.elementKindWithReferencePlace(KIND, null));
    recorder.elementKindWithReferencePlace(KIND, place);
    recorder.elementKind(
        ElementKind.dataOnly(new Name("style"), List.of(new Member(PAD, Member.Type.INTEGER))));
    recorder.close();
    assertTrue(recorder.refused().isEmpty());
    assertEquals(Optional.of(place), recorder.accepted().get("trace").referencePlace());
    assertTrue(recorder.accepted().get("trace").place().isEmpty());
    var duplicate = new Recorder("near");
    duplicate.elementKindWithReferencePlace(KIND, place);
    duplicate.elementKind(KIND, PLACE);
    duplicate.close();
    assertFalse(duplicate.refused().isEmpty());
  }

  @Test
  void theCompleteTreeMustFitTheKindsAndScope() {
    var pad = ReferencePlace.Path.value("pad", Member.Type.INTEGER);
    var path =
        ReferencePlace.Path.reference(
            "anchor", Member.Type.ELEMENT, "fixture.style", "style", List.of(pad));
    assertTrue(fits(List.of(path), Set.of("fixture.style")));
    assertFalse(fits(List.of(path), Set.of()));
    assertFalse(fits(List.of(path, path), Set.of("fixture.style")));
    assertFalse(
        fits(
            List.of(
                ReferencePlace.Path.reference(
                    "anchor", Member.Type.ELEMENT, "fixture.style", "style", List.of(pad, pad))),
            Set.of("fixture.style")));
    assertFalse(
        fits(
            List.of(
                ReferencePlace.Path.reference(
                    "anchor",
                    Member.Type.ELEMENT,
                    "fixture.style",
                    "style",
                    List.of(ReferencePlace.Path.value("pad", Member.Type.BOX)))),
            Set.of("fixture.style")));
    assertFalse(fits(List.of(ReferencePlace.Path.value("anchor", Member.Type.ELEMENT)), Set.of()));
    assertFalse(fits(List.of(path.allowEmpty()), Set.of("fixture.style")));
  }

  /// Only a style with an integer pad is available outside the root component.
  private static boolean fits(List<ReferencePlace.Path> paths, Set<String> reach) {
    var root = new ReferencePlaceShape.Field("anchor", "ELEMENT", true, List.of());
    var pad = new ReferencePlaceShape.Field("pad", "INTEGER", false, List.of());
    return ReferencePlaceShape.fits(
        "fixture.near",
        "outline_1",
        paths,
        reach,
        List.of(root),
        target ->
            target.equals(new ReferencePlace.Target("fixture.style", "style"))
                ? Optional.of(List.of(pad))
                : Optional.empty(),
        _ -> List.of());
  }

  @Test
  void aBoundPreservesReadsAndTheLowerer() {
    var recorder = new Recorder("near");
    recorder.elementKind(KIND, PLACE);
    recorder.close();
    assertTrue(recorder.refused().isEmpty());
    var registered = recorder.accepted().get("trace");
    assertEquals(Optional.of(PLACE), registered.place());
    assertEquals(KIND.reads(), registered.reads());
    assertEquals(new Lowers.Forms(KIND.lowerer()), registered.lowers());
  }

  @Test
  void ordinaryAndDataOnlyDeclarationsRetainTheirExistingBehavior() {
    var recorder = new Recorder("near");
    recorder.elementKind(KIND);
    recorder.elementKind(ElementKind.dataOnly(new Name("mark"), MEMBERS), PLACE);
    recorder.close();
    assertTrue(recorder.refused().isEmpty());
    assertTrue(recorder.accepted().get("trace").place().isEmpty());
    var data = recorder.accepted().get("mark");
    assertEquals(Optional.of(PLACE), data.place());
    assertEquals(new Lowers.DataOnly(), data.lowers());
  }

  @Test
  void missingOrWrongMembersAndIneligibleZeroRulesAreRefused() throws IOException {
    var path = List.of(PATH);
    var empty = List.<Name>of();
    for (var invalid :
        List.of(
            new PeerPlace(List.of(MISSING), 0, 0, 0, empty, empty, empty),
            new PeerPlace(List.of(SPAN), 0, 0, 0, empty, empty, empty),
            new PeerPlace(path, 0, 0, 0, List.of(MISSING), empty, empty),
            new PeerPlace(path, 0, 0, 0, List.of(SCALE), empty, empty),
            new PeerPlace(path, 0, 0, 0, List.of(SPAN), List.of(SPAN), empty),
            new PeerPlace(path, 0, 0, 0, empty, empty, List.of(MISSING)),
            new PeerPlace(path, 0, 0, 0, empty, empty, List.of(PAD)))) {
      checkRefusal(KIND, invalid);
    }
    var required =
        ElementKind.dataOnly(
            KIND.name(), List.of(new Member(PATH, Member.Type.POSITIONS), Member.integers(LIST)));
    checkRefusal(required, new PeerPlace(path, 0, 0, 0, List.of(LIST), List.of(LIST), empty));
  }

  /// A refusal applies to the kind as a whole, rather than accepting an unbounded declaration.
  private static void checkRefusal(ElementKind kind, PeerPlace place) throws IOException {
    var recorder = new Recorder("near");
    recorder.elementKind(kind, place);
    recorder.close();
    assertTrue(recorder.accepted().isEmpty());
    var findings =
        recorder.refused().stream()
            .map(r -> r.code().text() + " " + r.cause().text() + " " + r.kind())
            .toList();
    var expected =
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "solver-peers-near",
            "registration",
            "findings.txt");
    assertEquals(Files.readAllLines(expected, StandardCharsets.UTF_8), findings);
  }

  @Test
  void theUsualRegistryChecksComeFirst() {
    var recorder = new Recorder("near");
    var duplicate =
        ElementKind.dataOnly(KIND.name(), List.of(MEMBERS.getFirst(), MEMBERS.getFirst()));
    recorder.elementKind(duplicate, PLACE);
    recorder.close();
    assertEquals(Set.of(new Recorder.Refusal(Cause.DUPLICATE_MEMBER, "trace")), recorder.refused());
    assertThrows(IllegalStateException.class, () -> recorder.elementKind(KIND, PLACE));
  }

  @Test
  void aNullArgumentDoesNotClaimTheKindName() {
    var recorder = new Recorder("near");
    assertThrows(NullPointerException.class, () -> recorder.elementKind(null, PLACE));
    assertThrows(NullPointerException.class, () -> recorder.elementKind(KIND, null));
    recorder.elementKind(KIND, PLACE);
    recorder.close();
    assertFalse(recorder.accepted().isEmpty());
    assertTrue(recorder.refused().isEmpty());
  }
}
