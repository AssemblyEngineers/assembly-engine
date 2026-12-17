package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Loads the components of the fixtures that read digests and lowers their elements through the
/// proxy a component is given: one built against an older level that reads a feature, one whose
/// lowerer holds a digest to the shape the API fixes, and one that compares the digest of its
/// element with the file it was solved into.
class DigestComponentTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "components");
  // The digest of a route whose only member that is no data file is `width = 4`.
  private static final String WIDTH_FOUR =
      "fe7518db2721c740deca06e73f2d3b4073ce259b09672ba55280f19d438905bd";

  // An element that names another, one that names a list of two and one that names neither.
  private static final String DESIGN =
      """
      route r1 { width = 4 }
      route r2 { width = 6 after = r1 }
      route r3 { width = 7 arms = [r2, r1] }
      """;
  private static final List<Read> DIGEST_READS =
      List.of(new Read.OfDigest(new Name("after")), new Read.OfDigest(new Name("arms")));

  private static Loaded load(String directory) throws Exception {
    var load = ComponentRegistry.load(FIXTURES.resolve(directory));
    return (Loaded) assertInstanceOf(Outcome.Done.class, load, load.toString()).value();
  }

  private static Site site(
      Loaded loaded, String component, String design, Map<String, byte[]> data) {
    String site =
        "site test { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\""
            + component
            + "\"] }";
    var files = new HashMap<>(data);
    files.put("site.ae", site.getBytes(StandardCharsets.UTF_8));
    files.put("design.ae", design.getBytes(StandardCharsets.UTF_8));

    var compiled = TestSites.compile(files, loaded.kinds());
    return (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
  }

  private static List<?> lower(Loaded loaded, Site site, String element, Map<String, byte[]> data)
      throws Exception {
    Registration registration = loaded.registrations().getFirst();
    Site.Extension extension =
        site.extensions().stream().filter(e -> e.name().equals(element)).findFirst().orElseThrow();
    var digests = new Digests(site.extensions(), data);
    return registration.lower(
        ElementBlock.ofRule(
            extension, registration.members(), registration.reads(), digests, data));
  }

  @Test
  void aComponentBuiltAgainstAnOlderLevelRegistersAReadOfAFeatureAndLoads() throws Exception {
    Loaded loaded = load("digest-legacy-feature-read");

    Registration route =
        loaded.registrations().stream()
            .filter(registration -> registration.name().equals("route"))
            .findFirst()
            .orElseThrow();

    assertEquals(List.of(new Read.OfFeature(new Name("on"), new Name("level"))), route.reads());
  }

  @Test
  void aLowererHoldsADigestToTheShapeTheApiFixesForAnElementThatHasAnAfterAndOneThatHasNot()
      throws Exception {
    Loaded loaded = load("digest-reads");
    Site site = site(loaded, "fixture.digested", DESIGN, Map.of());

    assertEquals(DIGEST_READS, loaded.registrations().getFirst().reads());
    assertEquals(List.of(), lower(loaded, site, "r1", Map.of()));
    assertEquals(List.of(), lower(loaded, site, "r2", Map.of()));
    assertEquals(List.of(), lower(loaded, site, "r3", Map.of()));
  }

  @Test
  void theRuleAndTheContributorOfAKindAreGivenItsDigestReadsAndHoldThemToTheSameShape()
      throws Exception {
    Loaded loaded = load("digest-reads");
    Site site = site(loaded, "fixture.digested", DESIGN, Map.of());
    var after = DIGEST_READS;
    Rules.Registered rule = loaded.rules().getFirst();
    Reports.Registered contributor = loaded.reports().getFirst();
    var digests = new Digests(site.extensions(), Map.of());

    // The component's rule and contributor throw when a digest is not what a lowerer is given.
    assertEquals(after, rule.reads());
    assertEquals(after, contributor.reads());
    for (Site.Extension extension : site.extensions()) {
      var asRule = ElementBlock.ofRule(extension, rule.members(), rule.reads(), digests, Map.of());
      var asContributor =
          ElementBlock.ofRule(
              extension, contributor.members(), contributor.reads(), digests, Map.of());

      assertEquals(List.of(), rule.rule().check(asRule, (x, y, z) -> "minecraft:air"));
      assertEquals(
          Report.Bool.TRUE, contributor.contributor().contribute(asContributor, new NoCells()));
    }
  }

  /// A facet of no cell, which the contributor of the fixture does not read.
  private static final class NoCells implements Facet {
    @Override
    public boolean sets(Position at) {
      return false;
    }

    @Override
    public BlockState content(Position at) {
      throw new AssertionError("content");
    }

    @Override
    public boolean isEmpty() {
      return true;
    }

    @Override
    public Box bounds() {
      throw new AssertionError("bounds");
    }
  }

  @Test
  void aLowererThatComparesItsDigestWithItsFileIsRefusedExactlyWhenTheMembersChange()
      throws Exception {
    Loaded loaded = load("digest-solved-file");
    Map<String, byte[]> data = Map.of("data/r.bin", HexFormat.of().parseHex(WIDTH_FOUR + "00ff"));
    String design = "route r { width = %d solved = \"r.bin\" }\n";

    Site solved = site(loaded, "fixture.solved", design.formatted(4), data);
    Site changed = site(loaded, "fixture.solved", design.formatted(5), data);

    assertEquals(List.of(), lower(loaded, solved, "r", data));
    var refusal = assertThrows(LoweringRefusal.class, () -> lower(loaded, changed, "r", data));
    assertEquals("the file was solved for other members", refusal.getMessage());
  }

  @Test
  void aFileTooShortForADigestRefusesTheElement() throws Exception {
    Loaded loaded = load("digest-solved-file");
    Map<String, byte[]> data = Map.of("data/r.bin", new byte[31]);
    Site site = site(loaded, "fixture.solved", "route r { width = 4 solved = \"r.bin\" }\n", data);

    var refusal = assertThrows(LoweringRefusal.class, () -> lower(loaded, site, "r", data));

    assertEquals("the file holds no digest", refusal.getMessage());
  }

  @Test
  void aFileOfAnotherPathWithTheSameBytesIsStillTheDigestOfTheMembers() throws Exception {
    Loaded loaded = load("digest-solved-file");
    Map<String, byte[]> data = Map.of("data/moved/r.bin", HexFormat.of().parseHex(WIDTH_FOUR));
    Site site =
        site(loaded, "fixture.solved", "route r { width = 4 solved = \"moved/r.bin\" }\n", data);

    assertEquals(List.of(), lower(loaded, site, "r", data));
  }
}
