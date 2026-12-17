package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins what a rule and a report contributor read when the kind declares a digest read: the named
/// digest of an element that has a data file, which covers the file's bytes, and no feature that
/// the kind declares a read for, since the element a rule or a contributor gets waits for no other.
class ExtensionDigestReadsTest {
  private static final String COMPONENT = "fixture.digests";
  private static final String DIRT = "minecraft:dirt";
  private static final Name AFTER = new Name("after");
  private static final Name SOLVED = new Name("solved");
  private static final Name LEVEL = new Name("level");
  private static final StoredSnapshot FLOOR = SupportedFloor.snapshot();

  private static final List<Member> MEMBERS =
      List.of(
          Member.optional(AFTER, Member.Type.ELEMENT),
          Member.optional(SOLVED, Member.Type.DATA_FILE));
  // The kind reads the digest through `after` and a feature through it, as a lowerer may.
  private static final List<Read> READS =
      List.of(new Read.OfDigest(AFTER), new Read.OfFeature(AFTER, LEVEL));

  private static final Map<String, byte[]> DATA =
      Map.of("data/b.bin", "the solved bytes of b".getBytes(StandardCharsets.UTF_8));

  // `a` names `b`, and `b` has a data file.
  private static final Site.Extension A =
      new Site.Extension(
          "a",
          new Place.Position("a.ae", 2, 7),
          COMPONENT,
          "lane",
          Map.of("after", new Site.MemberValue.ElementValue("b")),
          Map.of("after", "  after = \"b\"\n"));
  private static final Site.Extension B =
      new Site.Extension(
          "b",
          new Place.Position("b.ae", 2, 7),
          COMPONENT,
          "lane",
          Map.of("solved", new Site.MemberValue.DataFileValue("data/b.bin")),
          Map.of());

  private static Lowered.Composed element(Site.Extension extension, Position cell) {
    var owner =
        new PlanCell.Owner(extension.name(), new PlanCell.Role("digests:body", "body", false));
    var set = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    set.put(
        cell,
        new Lowered.SetCell(
            DIRT, Map.of(), Optional.of(owner), Lowered.Standing.STRUCTURE, Optional.empty()));

    return PlanData.composed(extension, set, false);
  }

  private static CellPlanner.Planned plan(Rules rules, Reports reports) {
    var lowered =
        List.<Lowered>of(element(A, new Position(2, 1, 5)), element(B, new Position(4, 1, 5)));
    var site =
        new Site(
            "minecraft:overworld", PlanData.BOUNDS, List.of(), List.of(A, B), List.of(), List.of());

    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, lowered),
        new CellPlanner.Stored(FLOOR, PlanData.registry()),
        FamilyDeclarations.NONE,
        new CellPlanner.Declared(Conditions.NONE, rules, reports));
  }

  private static byte[] bytes(ByteBuffer buffer) {
    byte[] out = new byte[buffer.remaining()];
    buffer.get(out);
    return out;
  }

  // The named digest of `b` over the bytes of the plan, which covers the data file.
  private static byte[] named() {
    return TestBlocks.namedDigest(List.of(A, B), DATA, "b");
  }

  @Test
  void aRuleReadsTheNamedDigestOfAnElementWithADataFileOverThePlansBytes() {
    var seen = new ArrayList<byte[]>();
    var refusals = new ArrayList<Class<?>>();
    Rule rule =
        (element, view) -> {
          if (element.has(AFTER)) {
            seen.add(bytes(element.digestOf(AFTER)));
            // The kind declares a feature read through `after`, and a rule is served none.
            refusals.add(
                assertThrows(IllegalArgumentException.class, () -> element.feature(AFTER, LEVEL))
                    .getClass());
          }

          return List.of();
        };

    plan(
        new Rules(
            List.of(
                new Rules.Registered(
                    COMPONENT, "lane", "digest", 1, rule, MEMBERS, READS, List.of())),
            DATA),
        Reports.NONE);

    assertEquals(1, seen.size());
    assertArrayEquals(named(), seen.getFirst());
    assertEquals(List.of(IllegalArgumentException.class), refusals);
    assertFalse(java.util.Arrays.equals(named(), TestBlocks.ownDigest(List.of(A, B), DATA, "b")));
  }

  @Test
  void aContributorReadsTheNamedDigestOfAnElementWithADataFileOverThePlansBytes() {
    var seen = new ArrayList<byte[]>();
    var refusals = new ArrayList<Class<?>>();
    ReportContributor contributor =
        (element, facet) -> {
          if (element.has(AFTER)) {
            seen.add(bytes(element.digestOf(AFTER)));
            refusals.add(
                assertThrows(IllegalArgumentException.class, () -> element.feature(AFTER, LEVEL))
                    .getClass());
          }

          return new Report.Int(1);
        };

    plan(
        Rules.NONE,
        new Reports(
            List.of(
                new Reports.Registered(
                    COMPONENT, "lane", "digest", contributor, MEMBERS, READS, List.of())),
            DATA));

    assertEquals(1, seen.size());
    assertArrayEquals(named(), seen.getFirst());
    assertEquals(List.of(IllegalArgumentException.class), refusals);
  }
}
