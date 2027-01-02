package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.FinishedRuleDeclaration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.ReportDeclaration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SeamCondition;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.SupportCondition;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;

/// The registry a component registers into: what it accepts, and the one refusal each registration
/// it refuses gives.
class RecorderTest {
  private static final Lowerer NONE = _ -> List.of();
  private static final PartLowerer PARTS = _ -> Map.of();
  private static final Rule CHECK = (_, _) -> List.of();
  private static final Rule OTHER = (_, _) -> List.of("text");
  private static final ReportContributor REPORT = (_, _) -> Report.Bool.TRUE;
  private static final Name BEAM = new Name("beam");
  private static final Name ARCH = new Name("arch");
  private static final Name ON_NAME = new Name("on");
  private static final Member ON = new Member(ON_NAME, Member.Type.ELEMENT);
  private static final Member LEVEL = new Member(new Name("level"), Member.Type.INTEGER);
  private static final Member AT = new Member(new Name("at"), Member.Type.BOX);
  private static final Read LEVEL_OF_ON = new Read.OfFeature(ON_NAME, new Name("level"));
  private static final Role FRAME =
      new Role(new RoleName("shapes:frame"), SpatialClass.BODY, Scope.UNSCOPED);

  private static ElementKind kind(Name name, List<Member> members) {
    return new ElementKind(name, members, List.of(), List.of(), NONE);
  }

  private static ElementKind kind(
      Name name, List<Member> members, List<Member> features, List<Read> reads) {
    return new ElementKind(name, members, features, reads, NONE);
  }

  private static Recorder.Refusal refusal(Cause cause, String kind) {
    return new Recorder.Refusal(cause, kind);
  }

  @Test
  void requiresTheDefiningComponentInThePublishersClosure() {
    var marks = new ValueKey("test.spark", new Name("marks"), ValueKey.Type.POSITIONS, 1);
    var result = new Name("result");
    var publication = new ValueDeclarations.Publication(result, marks, 17);
    var values = new ValueDeclarations(List.of(publication), List.of(), List.of());
    var recorder = new Recorder("glow");
    recorder.elementKind(
        kind(new Name("source"), List.of(Member.solvedDataFile(result))).withValues(values));
    var accepted = recorder.accepted().get("source");
    var registration =
        new Registration(
            "source",
            "test.glow",
            accepted.members(),
            accepted.features(),
            accepted.reads(),
            accepted.lowers(),
            new TreeMap<>(),
            accepted.presentation(),
            accepted.place(),
            accepted.referencePlace(),
            List.of(),
            accepted.aspects(),
            accepted.values());
    assertTrue(ComponentRegistry.valueReach(registration, Set.of("test.spark", "test.glow")));
    assertEquals(false, ComponentRegistry.valueReach(registration, Set.of("test.glow")));
  }

  @Test
  void theKernelBlockTypesAreReserved() {
    assertEquals(
        Set.of("site", "cells", "protection", "downgrade", "view", "owns", "settings"),
        Set.copyOf(Recorder.KERNEL));
  }

  @Test
  void aKernelNameAndARepeatedNameAreRefusedOnceEach() {
    var recorder = new Recorder("shapes");
    for (String name : List.of("beam", "beam", "beam", "site", "site", "arch", "owns")) {
      recorder.elementKind(new ElementKind(new Name(name)));
    }

    // Each kind is accepted once, and each refusal is given once.
    assertEquals(List.of("arch", "beam"), List.copyOf(recorder.accepted().keySet()));
    assertEquals(
        Set.of(
            refusal(Cause.DUPLICATE, "beam"),
            refusal(Cause.KERNEL_NAME, "owns"),
            refusal(Cause.KERNEL_NAME, "site")),
        recorder.refused());
  }

  @Test
  void aNullRegistrationThrowsAndRegistersNothing() {
    var recorder = new Recorder("shapes");

    // A null registration is refused as a null.
    assertThrows(NullPointerException.class, () -> recorder.elementKind(null));
    assertThrows(NullPointerException.class, () -> recorder.partKind(null));
    assertThrows(NullPointerException.class, () -> recorder.role(null));

    assertThrows(NullPointerException.class, () -> recorder.seamCondition(null));
    assertThrows(NullPointerException.class, () -> recorder.supportCondition(null));
    assertThrows(NullPointerException.class, () -> recorder.rule(null));
    assertThrows(NullPointerException.class, () -> recorder.report(null));

    assertEquals(Map.of(), recorder.accepted());
    assertEquals(Set.of(), recorder.refused());
  }

  @Test
  void aKindKeepsItsMembersFeaturesReadsAndLowerer() {
    var recorder = new Recorder("shapes");
    var members = List.of(new Member(new Name("span"), Member.Type.INTEGER), AT, ON);
    recorder.elementKind(kind(BEAM, members, List.of(LEVEL), List.of(LEVEL_OF_ON)));

    Recorder.Kind kind = recorder.accepted().get("beam");

    assertEquals(members, kind.members());
    assertEquals(List.of(LEVEL), kind.features());
    assertEquals(List.of(LEVEL_OF_ON), kind.reads());
    assertEquals(new Lowers.Forms(NONE), kind.lowers());
  }

  @Test
  void positionsAreAcceptedAsMembersButRefusedAsFeatures() {
    var recorder = new Recorder("shapes");
    var positions = new Member(new Name("points"), Member.Type.POSITIONS);
    recorder.elementKind(kind(BEAM, List.of(positions)));
    recorder.elementKind(kind(ARCH, List.of(), List.of(positions), List.of()));

    assertEquals(List.of(positions), recorder.accepted().get("beam").members());
    assertEquals(Set.of(refusal(Cause.POSITIONS_FEATURE, "arch")), recorder.refused());
  }

  @Test
  void aKindWhosePartsDisagreeIsRefusedForTheFirstRuleItBreaks() {
    var recorder = new Recorder("shapes");
    var other = new Member(AT.name(), Member.Type.INTEGER);
    var feature = new Member(new Name("ward"), Member.Type.ELEMENT);

    recorder.elementKind(kind(new Name("twin_member"), List.of(AT, other)));
    recorder.elementKind(
        kind(new Name("twin_feature"), List.of(), List.of(LEVEL, LEVEL), List.of()));
    recorder.elementKind(kind(new Name("element_feature"), List.of(), List.of(feature), List.of()));
    recorder.elementKind(
        kind(
            new Name("stray_read"),
            List.of(AT),
            List.of(),
            List.of(new Read.OfFeature(AT.name(), new Name("level")))));
    recorder.elementKind(
        kind(new Name("twin_read"), List.of(ON), List.of(), List.of(LEVEL_OF_ON, LEVEL_OF_ON)));

    // Each adjacent pair of rules, in the order they are written, with one kind that breaks both:
    // a kernel name before a repeated member, a repeated member before a repeated feature, a
    // repeated feature before a feature of type ELEMENT, that before a stray read, and a stray
    // read before a repeated read.
    var strayRead = new Read.OfFeature(AT.name(), new Name("level"));
    recorder.elementKind(kind(new Name("site"), List.of(AT, other)));
    recorder.elementKind(
        kind(new Name("both"), List.of(AT, other), List.of(LEVEL, LEVEL), List.of()));
    recorder.elementKind(
        kind(new Name("twin_ward"), List.of(), List.of(feature, feature), List.of()));
    recorder.elementKind(
        kind(new Name("ward_stray"), List.of(AT), List.of(feature), List.of(strayRead)));
    recorder.elementKind(
        kind(new Name("stray_twin"), List.of(AT), List.of(), List.of(strayRead, strayRead)));

    // None is accepted, and each is refused for the first rule it breaks.
    assertEquals(Map.of(), recorder.accepted());
    assertEquals(
        Set.of(
            refusal(Cause.DUPLICATE_MEMBER, "twin_member"),
            refusal(Cause.DUPLICATE_FEATURE, "twin_feature"),
            refusal(Cause.ELEMENT_FEATURE, "element_feature"),
            refusal(Cause.NOT_ELEMENT_MEMBER, "stray_read"),
            refusal(Cause.DUPLICATE_READ, "twin_read"),
            refusal(Cause.KERNEL_NAME, "site"),
            refusal(Cause.DUPLICATE_MEMBER, "both"),
            refusal(Cause.DUPLICATE_FEATURE, "twin_ward"),
            refusal(Cause.ELEMENT_FEATURE, "ward_stray"),
            refusal(Cause.NOT_ELEMENT_MEMBER, "stray_twin")),
        recorder.refused());
  }

  @Test
  void aNameIsRegisteredByItsFirstRegistrationWhateverItsRefusal() {
    var recorder = new Recorder("shapes");
    recorder.elementKind(kind(BEAM, List.of(AT, AT)));
    recorder.elementKind(kind(BEAM, List.of(AT)));
    recorder.partKind(new PartKind(ARCH, List.of(), PARTS));
    recorder.elementKind(new ElementKind(ARCH));

    // The second `beam` is a duplicate though the first was refused, and an element kind of a part
    // kind's name is a duplicate too.
    assertEquals(List.of("arch"), List.copyOf(recorder.accepted().keySet()));
    assertEquals(
        Set.of(
            refusal(Cause.DUPLICATE, "arch"),
            refusal(Cause.DUPLICATE, "beam"),
            refusal(Cause.DUPLICATE_MEMBER, "beam")),
        recorder.refused());
  }

  @Test
  void aPartKindIsAnElementKindOfPartsWithNoOnOrSlotMember() {
    var recorder = new Recorder("shapes");
    recorder.partKind(new PartKind(new Name("bollard"), List.of(LEVEL), PARTS));
    recorder.partKind(new PartKind(new Name("perch"), List.of(ON), PARTS));
    recorder.partKind(
        new PartKind(
            new Name("notch"), List.of(new Member(new Name("slot"), Member.Type.INTEGER)), PARTS));
    recorder.partKind(new PartKind(new Name("pair"), List.of(LEVEL, LEVEL), PARTS));
    recorder.partKind(new PartKind(new Name("view"), List.of(), PARTS));

    // A kernel name before a repeated member, and a repeated member before a reserved one.
    recorder.partKind(new PartKind(new Name("owns"), List.of(LEVEL, LEVEL), PARTS));
    recorder.partKind(new PartKind(new Name("twin_on"), List.of(ON, ON), PARTS));

    // Only the part kind that breaks no rule is accepted, and each other is refused for the first
    // rule it breaks.
    assertEquals(List.of("bollard"), List.copyOf(recorder.accepted().keySet()));
    assertEquals(new Lowers.Parts(PARTS), recorder.accepted().get("bollard").lowers());
    assertEquals(
        Set.of(
            refusal(Cause.RESERVED_MEMBER, "perch"),
            refusal(Cause.RESERVED_MEMBER, "notch"),
            refusal(Cause.DUPLICATE_MEMBER, "pair"),
            refusal(Cause.KERNEL_NAME, "view"),
            refusal(Cause.KERNEL_NAME, "owns"),
            refusal(Cause.DUPLICATE_MEMBER, "twin_on")),
        recorder.refused());
  }

  @Test
  void rolesAreNamedAfterTheSegmentAndARepeatedNameIsRefusedOnce() {
    var recorder = new Recorder("shapes");
    var frame = new Name("frame");

    Role given = recorder.role(new RoleDeclaration(frame, SpatialClass.BODY, Scope.UNSCOPED));
    Role again = recorder.role(new RoleDeclaration(frame, SpatialClass.EDGE, Scope.SCOPED));
    recorder.role(new RoleDeclaration(frame, SpatialClass.EDGE, Scope.SCOPED));
    Role glaze =
        recorder.role(new RoleDeclaration(new Name("glaze"), SpatialClass.OVERLAY, Scope.SCOPED));

    // A refused role is still given.
    assertEquals(FRAME, given);
    assertEquals(new Role(new RoleName("shapes:frame"), SpatialClass.EDGE, Scope.SCOPED), again);
    assertEquals(new Role(new RoleName("shapes:glaze"), SpatialClass.OVERLAY, Scope.SCOPED), glaze);
    assertEquals(Map.of("frame", FRAME, "glaze", glaze), recorder.roles());
    assertEquals(Set.of("frame"), recorder.repeatedRoles());
  }

  @Test
  void conditionsAreKeptAsGivenAndOneNoCellCouldMeetIsRefused() {
    var recorder = new Recorder("shapes");
    recorder.seamCondition(new SeamCondition(BEAM, List.of(ARCH), List.of()));
    recorder.seamCondition(new SeamCondition(BEAM, List.of(), List.of("minecraft:stone")));
    recorder.seamCondition(new SeamCondition(ARCH, List.of(), List.of()));
    recorder.supportCondition(
        new SupportCondition(
            BEAM, FRAME, Side.NORTH, List.of(), SupportCondition.SturdyFace.MEETS));
    recorder.supportCondition(
        new SupportCondition(
            BEAM,
            FRAME,
            Side.DOWN,
            List.of("minecraft:dirt"),
            SupportCondition.SturdyFace.DOES_NOT_MEET));
    recorder.supportCondition(
        new SupportCondition(
            ARCH, FRAME, Side.UP, List.of(), SupportCondition.SturdyFace.DOES_NOT_MEET));

    // The conditions are kept as given, in the order declared, and the two no cell could meet are
    // refused.
    assertEquals(
        List.of(
            new Recorder.Seam("beam", List.of("arch"), List.of()),
            new Recorder.Seam("beam", List.of(), List.of("minecraft:stone"))),
        recorder.seams());
    assertEquals(
        List.of(
            new Recorder.Support("beam", "shapes:frame", Side.NORTH, List.of(), true),
            new Recorder.Support(
                "beam", "shapes:frame", Side.DOWN, List.of("minecraft:dirt"), false)),
        recorder.supports());
    assertEquals(
        Set.of(refusal(Cause.EMPTY_SEAM, "arch"), refusal(Cause.EMPTY_SUPPORT, "arch")),
        recorder.refused());
  }

  @Test
  void finishedRulesShareNamesAndRegistrationOrderWithOrdinaryRules() {
    var recorder = new Recorder("shapes");
    var name = new Name("clear");
    recorder.finishedRule(new FinishedRuleDeclaration(ARCH, name, 64, CHECK));
    recorder.elementKind(new ElementKind(BEAM));
    recorder.finishedRule(new FinishedRuleDeclaration(BEAM, name, 64, CHECK));
    recorder.rule(new RuleDeclaration(BEAM, name, 1, OTHER));
    assertEquals(
        List.of(new Recorder.Declared("beam", "clear", 64, CHECK, true)), recorder.rules());
    assertEquals(
        Set.of(refusal(Cause.UNKNOWN_KIND, "arch"), refusal(Cause.DUPLICATE_RULE, "beam")),
        recorder.refused());
  }

  @Test
  void aRuleIsKeptByItsKindAndNameInCodePointOrder() {
    var recorder = new Recorder("shapes");
    recorder.elementKind(new ElementKind(BEAM));
    recorder.elementKind(new ElementKind(ARCH));
    recorder.rule(new RuleDeclaration(BEAM, new Name("low"), 1, CHECK));
    recorder.rule(new RuleDeclaration(BEAM, new Name("high"), 16, OTHER));
    recorder.rule(new RuleDeclaration(ARCH, new Name("low"), 8, CHECK));

    // One rule name for two kinds is not refused.
    assertEquals(
        List.of(
            new Recorder.Declared("arch", "low", 8, CHECK),
            new Recorder.Declared("beam", "high", 16, OTHER),
            new Recorder.Declared("beam", "low", 1, CHECK)),
        recorder.rules());
    assertEquals(Set.of(), recorder.refused());
  }

  @Test
  void aRuleForANameNotFirstRegisteredAsAnElementKindOrRepeatedIsRefused() {
    var recorder = new Recorder("shapes");
    recorder.rule(new RuleDeclaration(BEAM, new Name("early"), 1, CHECK));
    recorder.elementKind(new ElementKind(BEAM));
    recorder.partKind(new PartKind(ARCH, List.of(), PARTS));

    recorder.rule(new RuleDeclaration(ARCH, new Name("low"), 1, CHECK));
    recorder.rule(new RuleDeclaration(BEAM, new Name("low"), 1, CHECK));
    recorder.rule(new RuleDeclaration(BEAM, new Name("low"), 2, OTHER));
    recorder.rule(new RuleDeclaration(BEAM, new Name("low"), 3, OTHER));

    // Only the first rule of a kind and name is kept, and each refusal is given once.
    assertEquals(List.of(new Recorder.Declared("beam", "low", 1, CHECK)), recorder.rules());
    assertEquals(
        Set.of(
            refusal(Cause.UNKNOWN_KIND, "arch"),
            refusal(Cause.UNKNOWN_KIND, "beam"),
            refusal(Cause.DUPLICATE_RULE, "beam")),
        recorder.refused());
  }

  @Test
  void aRuleOfAKindWhoseRegistrationWasRefusedIsKept() {
    var recorder = new Recorder("shapes");
    recorder.elementKind(new ElementKind(new Name("site")));
    recorder.rule(new RuleDeclaration(new Name("site"), new Name("low"), 1, CHECK));

    // Only the first registration of the name must be an element kind's.
    assertEquals(Set.of(refusal(Cause.KERNEL_NAME, "site")), recorder.refused());
    assertEquals(1, recorder.rules().size());
  }

  @Test
  void aContributorIsKeptByItsNameAndARepeatedNameIsRefusedWhateverItsKind() {
    var recorder = new Recorder("shapes");
    recorder.report(new ReportDeclaration(BEAM, new Name("early"), REPORT));
    recorder.elementKind(new ElementKind(BEAM));
    recorder.elementKind(new ElementKind(ARCH));
    recorder.report(new ReportDeclaration(BEAM, new Name("zeta"), REPORT));
    recorder.report(new ReportDeclaration(ARCH, new Name("alpha"), REPORT));
    recorder.report(new ReportDeclaration(ARCH, new Name("zeta"), REPORT));

    // Contributors are kept by name in code point order, and a repeated name is refused whatever
    // its kind.
    assertEquals(
        List.of(
            new Recorder.Contributor("arch", "alpha", REPORT),
            new Recorder.Contributor("beam", "zeta", REPORT)),
        recorder.contributors());
    assertEquals(
        Set.of(refusal(Cause.UNKNOWN_KIND, "beam"), refusal(Cause.DUPLICATE_REPORT, "arch")),
        recorder.refused());
  }

  @Test
  void aContributorForAPartKindOrAnUnregisteredNameIsRefused() {
    var recorder = new Recorder("shapes");
    recorder.partKind(new PartKind(ARCH, List.of(), PARTS));
    recorder.report(new ReportDeclaration(ARCH, new Name("low"), REPORT));
    recorder.report(new ReportDeclaration(BEAM, new Name("high"), REPORT));

    // The part kind is registered, but not as an element kind.
    assertEquals(List.of(), recorder.contributors());
    assertEquals(
        Set.of(refusal(Cause.UNKNOWN_KIND, "arch"), refusal(Cause.UNKNOWN_KIND, "beam")),
        recorder.refused());
  }

  @Test
  void aContributorOfAKindWhoseRegistrationWasRefusedIsKept() {
    var recorder = new Recorder("shapes");
    recorder.elementKind(new ElementKind(new Name("site")));
    recorder.report(new ReportDeclaration(new Name("site"), new Name("low"), REPORT));

    // Only the first registration of the name must be an element kind's.
    assertEquals(Set.of(refusal(Cause.KERNEL_NAME, "site")), recorder.refused());
    assertEquals(List.of(new Recorder.Contributor("site", "low", REPORT)), recorder.contributors());
  }

  @Test
  void nothingRegistersOnceRegisterHasReturned() {
    var recorder = new Recorder("shapes");
    recorder.elementKind(new ElementKind(BEAM));
    recorder.close();

    // Refused whatever the argument, a null among them.
    assertThrows(IllegalStateException.class, () -> recorder.elementKind(new ElementKind(ARCH)));
    assertThrows(IllegalStateException.class, () -> recorder.elementKind(null));
    assertThrows(
        IllegalStateException.class, () -> recorder.partKind(new PartKind(ARCH, List.of(), PARTS)));
    assertThrows(
        IllegalStateException.class,
        () -> recorder.role(new RoleDeclaration(ARCH, SpatialClass.BODY, Scope.UNSCOPED)));
    assertThrows(
        IllegalStateException.class,
        () -> recorder.seamCondition(new SeamCondition(BEAM, List.of(ARCH), List.of())));
    assertThrows(
        IllegalStateException.class,
        () ->
            recorder.supportCondition(
                new SupportCondition(
                    BEAM, FRAME, Side.DOWN, List.of(), SupportCondition.SturdyFace.MEETS)));
    assertThrows(
        IllegalStateException.class,
        () -> recorder.rule(new RuleDeclaration(BEAM, new Name("low"), 1, CHECK)));
    assertThrows(
        IllegalStateException.class,
        () -> recorder.report(new ReportDeclaration(BEAM, new Name("bom"), REPORT)));

    assertEquals(List.of("beam"), List.copyOf(recorder.accepted().keySet()));
    assertTrue(recorder.rules().isEmpty());
  }
}
