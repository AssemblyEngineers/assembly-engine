package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Compiles a site with a locked library whose design and kits are wrong in many ways, and asks for
/// the explanation of each finding placed in the library's files.
class LibraryFindingsCompileTest {
  private static final String LAMPS = "fixture.kits";
  private static final String TWINS = "fixture.twin";
  // A component the library does not list in its `uses`.
  private static final String SPARE = "fixture.spare";
  private static final String LIBRARY = ".ae/libraries/" + "c".repeat(64);
  private static final String AUTHOR =
      "Tell the library's author, or lock another version of the library, or of the component that"
          + " carries it. Do not edit the file here: a change to a locked library's file breaks its"
          + " fingerprint.";
  private static final String SITE =
      """
      site yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, -8, 0] max = [47, 15, 15] }
        uses = ["fixture.kits"]
      }
      """;

  private static final String BASE = "lowering/base/site";

  @TempDir Path site;

  private String snapshot = BASE;
  private String snapshotPrefix = "bda5";
  private String registry = BASE;
  private String registryPrefix = "9e13";

  /// The findings of the library's files by code and cause, each with the steps its explanation
  /// gives before the author's.
  private Map<String, Set<String>> explained() throws Exception {
    var compiling = compiling();
    var directories = List.of(LIBRARY);
    var designs = SiteDirectory.captureWithDisk(site, directories, Map.of());
    var data = SiteDirectory.captureData(site, directories);
    var planner = new Planner(site, Fingerprint.of(new byte[0]).text());
    EditorResult result = EditorProjection.of(planner.compile(compiling, designs, data));

    var found = new TreeMap<String, Set<String>>();
    var explainer = new Explainer(result);
    for (EditorResult.Diagnostic diagnostic : result.diagnostics()) {
      var finding = diagnostic.finding();
      if (!(finding.place() instanceof Place.Position at) || !at.path().startsWith(LIBRARY + "/")) {
        continue;
      }
      String key = finding.code().text() + " " + finding.cause().text();
      Explanation explanation = explainer.explain(finding);
      var steps = explanation.steps().stream().map(Explanation.Step::text).toList();

      assertEquals(AUTHOR, steps.getLast(), key + " in " + at);
      assertTrue(
          explanation.fixes().stream()
              .flatMap(fix -> fix.edits().stream())
              .noneMatch(edit -> edit.range().path().startsWith(LIBRARY)),
          key);
      found.computeIfAbsent(key, _ -> new TreeSet<>()).addAll(steps.subList(0, steps.size() - 1));
    }
    return found;
  }

  private static Map<String, Set<String>> nothingForTheSite(String... findings) {
    var expected = new TreeMap<String, Set<String>>();
    for (String finding : findings) {
      expected.put(finding, Set.of());
    }
    return expected;
  }

  @Test
  void filesThatCannotBeRead() throws Exception {
    write("site.ae", SITE);
    write(LIBRARY + "/large.ae", "lamp large { count = 99999999999999999999 }\n");
    write(LIBRARY + "/stray.ae", "lamp stray { count = $ }\n");
    write(LIBRARY + "/open.ae", "lamp open {\n");
    write(LIBRARY + "/zero.ae", "lamp zero { count = 1/0 }\n");
    write(LIBRARY + "/huge.ae", "lamp huge { count = 99999999999999999999/3 }\n");
    Files.write(site.resolve(LIBRARY + "/bytes.ae"), new byte[] {(byte) 0xff});

    assertEquals(
        nothingForTheSite(
            "AE1001 integer_out_of_range",
            "AE1001 invalid_encoding",
            "AE1001 unexpected_character",
            "AE1001 unexpected_end",
            "AE1004 number_out_of_range",
            "AE1004 zero_denominator"),
        explained());
  }

  // A design with one of each thing that binding refuses.
  private static final String UNBOUND =
      """
      unknown thing {}
      post shared {}
      tally short {}
      lamp members {
        shade = 1
        box = { min = [0, 0, 0] max = [0, 0, 0] }
        box = { min = [0, 0, 0] max = [0, 0, 0] }
      }
      lamp values {
        box = { min = [1, 0, 0] max = [0, 0, 0] }
        block = "nope"
        tone = "warm"
        count = "one"
        target = 7
      }
      lamp choice { tone = green }
      lamp written { solved = "a.json" }
      lamp files { look = "Beams.TXT" }
      lamp kitless { sheet = "notakit.txt" }
      lamp unlocked { look = "fixture.bridges:beams.txt" }
      lamp bays { bays = [{ name = west }, { name = west }, { name = east of = north }] }
      lamp absent { look = "absent.txt" }
      lamp twice {}
      lamp twice {}
      cells shape {
        box = { min = [0, 0, 0] max = [0, 0, 0] }
        block = "minecraft:stone"
        adopt = elsewhere
      }
      view iso { look = side box = { min = [0, 0, 0] max = [0, 0, 0] } }
      owns nothing { roles = ["core:base"] }
      owns twice { roles = [] }
      owns twice { roles = ["core:base", "core:base", "no:role"] }
      downgrade ghost { code = "AE4090" reason = "none" }
      downgrade twice { code = "AE1001" reason = " " }
      downgrade twice { code = "AE4090" reason = "a" }
      downgrade twice { code = "AE4090" reason = "b" }
      protection guard { box = { min = [0, 0, 0] max = [0, 0, 0] } allows = [] }
      protection gate {
        box = { min = [0, 0, 0] max = [0, 0, 0] }
        allows = [ghost, twice, twice]
      }
      settings lighting { reach = 1 }
      """;

  @Test
  void blocksThatDoNotBind() throws Exception {
    write("site.ae", SITE);
    write(LIBRARY + "/binding.ae", UNBOUND);

    var expected =
        nothingForTheSite(
            "AE2002 ambiguous",
            "AE2002 not_accepted",
            "AE2003 duplicate",
            "AE2003 missing",
            "AE2003 unknown",
            "AE2004 inverted_box",
            "AE2004 malformed_resource_id",
            "AE2004 quoted_word",
            "AE2004 unsupported_adoption",
            "AE2004 unsupported_look",
            "AE2004 wrong_type",
            "AE2005 duplicate_name",
            "AE2320 duplicate_role",
            "AE2320 no_roles",
            "AE2320 several",
            "AE2320 unknown_element",
            "AE2320 unknown_role",
            "AE2340 malformed_path",
            "AE2340 missing",
            "AE2340 not_a_kit",
            "AE2341 not_accepted",
            "AE2470 blank_reason",
            "AE2470 duplicate_code",
            "AE2470 not_downgradable",
            "AE2470 unknown_element",
            "AE2480 kernel_name",
            "AE2490 duplicate_name",
            "AE2490 no_names",
            "AE2490 unknown_element",
            "AE2500 unsupported_choice",
            "AE2510 in_library",
            "AE2520 duplicate_name",
            "AE2520 undefined_name");
    expected.put(
        "AE2340 unlocked_library", Set.of("Add `fixture.bridges` under `libraries` in `ae.lock`."));
    assertEquals(expected, explained());
  }

  @Test
  void theSummaryOfABlockTypeSpeaksOfTheLibrarysUses() throws Exception {
    write("site.ae", SITE);
    write(LIBRARY + "/types.ae", "post shared {}\ngizmo spare {}\n");

    var compiling = compiling();
    var designs = SiteDirectory.captureWithDisk(site, List.of(LIBRARY), Map.of());
    var data = SiteDirectory.captureData(site, List.of(LIBRARY));
    var planner = new Planner(site, Fingerprint.of(new byte[0]).text());
    EditorResult result = EditorProjection.of(planner.compile(compiling, designs, data));

    assertEquals(
        List.of(
            "`post` is registered by `fixture.kits` and `fixture.twin`, which the library uses"
                + " together, so no single kind can be chosen for it.",
            "`gizmo` is a kind of `fixture.spare`, which is not in the `uses` of this file's"
                + " library, so this file cannot use it."),
        new Explainer(result).explainAll().stream().map(Explanation::summary).toList());
  }

  @Test
  void defaultsTheSiteDoesNotHave() throws Exception {
    write("site.ae", SITE);
    write(LIBRARY + "/sconces.ae", "sconce hall {}\n");
    write(LIBRARY + "/data/kits/broken.aekit", "kit plain { version = 1 }\n");

    var found = explained();

    assertEquals(
        Set.of("Add `fixture.other` under `libraries` in `ae.lock`."),
        found.get("AE2344 unlocked_library"));
    assertEquals(
        Set.of("Lock a version of `fixture.halls` that has the file."),
        found.get("AE2344 missing"));
    // A kind's default element comes from the library its component is named for.
    assertEquals(
        Set.of(
            "Add the library `fixture.kits` under `libraries` in `ae.lock`, for `keeper` to come"
                + " from it."),
        found.get("AE2344 unknown_element"));
  }

  @Test
  void kitsOfTheLibrary() throws Exception {
    write("site.ae", SITE);
    var design = new StringBuilder();
    int element = 0;
    for (String fixture :
        List.of(
            "across-keys",
            "blocks-malformed",
            "blocks-refused",
            "entries",
            "grids",
            "keys",
            "names",
            "no-kit",
            "numbers",
            "parts",
            "several-kits",
            "syntax",
            "values",
            "version")) {
      Path kit = Path.of(System.getProperty("assembly.fixtureRoot"), "kits", fixture, "kit.aekit");
      // A data path holds no hyphen.
      String name = fixture.replace('-', '_');
      write(LIBRARY + "/data/kits/" + name + ".aekit", Files.readString(kit));
      design.append("lamp k").append(element++).append(" { sheet = \"kits/").append(name);
      design.append(".aekit\" }\n");
    }
    write(LIBRARY + "/data/kits/open.aekit", "kit plain {\n");
    write(LIBRARY + "/data/kits/bytes.aekit", "");
    Files.write(site.resolve(LIBRARY + "/data/kits/bytes.aekit"), new byte[] {(byte) 0xff});
    design.append("lamp open { sheet = \"kits/open.aekit\" }\n");
    design.append("lamp bytes { sheet = \"kits/bytes.aekit\" }\n");
    write(LIBRARY + "/kits.ae", design.toString());

    var expected =
        nothingForTheSite(
            "AE1001 integer_out_of_range",
            "AE1001 invalid_encoding",
            "AE1001 unexpected_character",
            "AE1001 unexpected_end",
            "AE1004 number_out_of_range",
            "AE1004 zero_denominator",
            "AE2003 duplicate",
            "AE2003 missing",
            "AE2003 unknown",
            "AE2004 quoted_word",
            "AE2004 wrong_type",
            "AE2340 unreadable_kit",
            "AE2600 duplicate_name",
            "AE2600 no_kit",
            "AE2600 several",
            "AE2600 unknown_entry",
            "AE2601 invalid_state",
            "AE2601 malformed_block",
            "AE2602 undeclared_letter",
            "AE2602 undeclared_part",
            "AE2602 undeclared_role",
            "AE2603 empty_grid",
            "AE2603 invalid_bay",
            "AE2603 outside_grid",
            "AE2603 row_length",
            "AE2604 duplicate_cell",
            "AE2604 else_loop");
    expected.put(
        "AE2600 unsupported_version",
        Set.of("Use an engine that reads the version it was written for."));
    expected.put(
        "AE2601 unlisted_block",
        Set.of("Select the dump of the server that has this block, if one does."));
    assertEquals(expected, explained());
  }

  @Test
  void elementsThatCannotBeLowered() throws Exception {
    write("site.ae", SITE);
    write("own.ae", "mirror pane { on = echo }\nlamp dull {}\nrefuser mine {}\n");
    write(
        LIBRARY + "/reads.ae",
        """
        mirror echo { on = pane }
        mirror blind { on = dull }
        mirror waits { on = stuck }
        mirror leans { on = mine }
        mirror asks { on = dim }
        refuser stuck {}
        needy dim {}
        shaft bent {}
        """);

    var expected = nothingForTheSite("AE3003 refused");
    expected.put(
        "AE3003 cycle",
        Set.of(
            "Break the loop by changing an element member of `pane` so it names an element outside"
                + " it."));
    // Only a prerequisite in the site's own files, or one a setting of the site's mends, is the
    // site's to mend.
    expected.put(
        "AE3003 dependency",
        Set.of("Fix the finding on `dim` first.", "Fix the finding on `mine` first."));
    expected.put(
        "AE3003 terminal_outside",
        Set.of(
            "Report it to the author of `fixture.kits` with this finding's code and cause, the kind"
                + " `shaft` and the element's members. Until it is fixed, other elements still"
                + " plan; only this one sets no cells."));
    expected.put(
        "AE3003 unknown_read",
        Set.of(
            "If you did mean `dull`, it has to be an extension element whose kind publishes the"
                + " feature `level`. Change its block type to such a kind."));
    expected.put(
        "AE3510 missing_setting",
        Set.of(
            "Write `settings lighting { ... }` in a design file of the site, with `reach` and the"
                + " other required settings of the group. If the component that declares the group"
                + " is not in `uses` in `site.ae`, add it first."));
    assertEquals(expected, explained());
  }

  @Test
  void theSummaryOfADependencyOrdersNothingOfTheLibrarysElements() throws Exception {
    write("site.ae", SITE);
    write("own.ae", "mirror pane { on = stuck }\nrefuser mine {}\n");
    write(
        LIBRARY + "/reads.ae",
        "mirror leans { on = mine }\nrefuser stuck {}\nmirror waits { on = stuck }\n");

    var compiling = compiling();
    var designs = SiteDirectory.captureWithDisk(site, List.of(LIBRARY), Map.of());
    var data = SiteDirectory.captureData(site, List.of(LIBRARY));
    var planner = new Planner(site, Fingerprint.of(new byte[0]).text());
    EditorResult result = EditorProjection.of(planner.compile(compiling, designs, data));
    var summaries =
        new Explainer(result)
            .explainAll().stream()
                .map(Explanation::summary)
                .filter(summary -> summary.contains("This is a consequence"))
                .collect(Collectors.toUnmodifiableSet());

    String reads = "` cannot be lowered because it reads `";
    String refused = "`, which cannot be lowered itself (refused). This is a consequence";
    String locked =
        " of the finding on `stuck`, an element of a locked library, and clears when that one does.";
    assertEquals(
        Set.of(
            "`leans" + reads + "mine" + refused + ": fix `mine` and this finding clears with it.",
            "`pane" + reads + "stuck" + refused + locked,
            "`waits" + reads + "stuck" + refused + locked),
        summaries);
  }

  @Test
  void anOrphanSolvedFileOfALibraryIsNotTheSitesToDelete() throws Exception {
    write("site.ae", SITE);
    write("data/solved/mine.path.json", "{}");
    write(LIBRARY + "/data/solved/theirs.path.json", "{}");

    assertEquals(
        Map.of(
            "data/solved/mine.path.json",
            List.of(
                "If the element may have been built, restore its original declaration and all its"
                    + " files. Keep its private store. To remove it, use the kind's take-out if"
                    + " available (often remove = yes, but the component sets the member and"
                    + " value). Solve, plan, apply and verify removal before deleting the element"
                    + " and its records. If there is no take-out, keep the files and ask the"
                    + " component author for help. Only if it was never built may you rename it"
                    + " back or delete the orphan file directly."),
            LIBRARY + "/data/solved/theirs.path.json",
            List.of(AUTHOR)),
        stepsByName("AE2342"));
  }

  @Test
  void anOrphanOfAKindWithoutATakeOutDoesNotPrescribeARemovalMember() throws Exception {
    write("site.ae", SITE);
    Files.createDirectories(site.resolve(LIBRARY));
    write("data/solved/item.solved", "{}");
    // The lamp kind declares this solved member but its component declares no take-out.
    String advice = stepsByName("AE2342").get("data/solved/item.solved").getFirst();
    assertTrue(advice.contains("if available"), advice);
    assertTrue(advice.contains("the component sets the member and value"), advice);
    assertTrue(advice.contains("If there is no take-out, keep the files"), advice);
  }

  @Test
  void aReservedSpellingOfALibraryIsNotTheSitesToRename() throws Exception {
    write("site.ae", SITE);
    write(LIBRARY + "/data/Solved/theirs.path.json", "{}");

    assertEquals(
        Map.of(
            LIBRARY + "/data/Solved must be spelled " + LIBRARY + "/data/solved", List.of(AUTHOR)),
        stepsByName("AE2343"));
  }

  /// The steps of each finding of a code, by the name it gives.
  private Map<String, List<String>> stepsByName(String code) throws Exception {
    var compiling = compiling();
    var designs = SiteDirectory.captureWithDisk(site, List.of(LIBRARY), Map.of());
    var data = SiteDirectory.captureData(site, List.of(LIBRARY));
    var planner = new Planner(site, Fingerprint.of(new byte[0]).text());
    EditorResult result = EditorProjection.of(planner.compile(compiling, designs, data));

    var found = new TreeMap<String, List<String>>();
    for (Explanation explanation : new Explainer(result).explainAll()) {
      if (explanation.finding().code().text().equals(code)
          && explanation.finding() instanceof Finding.Named named) {
        found.put(named.name(), explanation.steps().stream().map(Explanation.Step::text).toList());
      }
    }
    return found;
  }

  @Test
  void cellsThatCannotBePlanned() throws Exception {
    write("site.ae", SITE);
    write(
        LIBRARY + "/cells.ae",
        """
        cells past {
          box = { min = [-1, 0, 0] max = [0, 0, 0] }
          block = "minecraft:stone"
        }
        view wide { look = top box = { min = [-1, 0, 0] max = [0, 0, 0] } }
        """);

    var expected = new TreeMap<String, Set<String>>();
    var widen = Set.of("Widen `bounds` in `site.ae` if the site really is larger.");
    expected.put("AE3001 outside_bounds", widen);
    expected.put("AE3480 outside_bounds", widen);
    assertEquals(expected, explained());
  }

  @Test
  void aKitDefaultWithFindingsAndAKitBlockNoPackDescribes() throws Exception {
    write("site.ae", SITE);
    write(
        LIBRARY + "/sconces.ae",
        "sconce hall { keeper = hall lost = \"a.txt\" far = \"a.txt\" }\n");
    write(LIBRARY + "/data/a.txt", "a");
    write(
        LIBRARY + "/data/kits/broken.aekit",
        "kit plain { version = 1 roles = { deck = \"minecraft:oak_fence\" } legend = {} }\n");
    // Only this dump lists a block with sides.
    registry = "snapshot-store/registry-vanilla-stairs";
    registryPrefix = "2798";
    snapshot = "snapshot-store/snapshot-walls";
    snapshotPrefix = "2e53";

    var expected = new TreeMap<String, Set<String>>();
    expected.put(
        "AE2344 unreadable_kit",
        Set.of("Lock a version of `fixture.halls` whose kit has no findings."));
    expected.put("AE2601 undescribed_state", Set.of("Lock a block pack that describes the block."));
    assertEquals(expected, explained());
  }

  @Test
  void aConflictOfTwoOfTheLibrarysFilesIsTheAuthorsAlone() throws Exception {
    write("site.ae", SITE);
    write(LIBRARY + "/first.ae", cells("first", "minecraft:stone"));
    write(LIBRARY + "/second.ae", cells("second", "minecraft:dirt"));

    assertEquals(nothingForTheSite("AE3004 structure"), explained());
  }

  @Test
  void aConflictWithAnElementOfTheSiteIsAlsoTheSitesToResolve() throws Exception {
    write("site.ae", SITE);
    write("own.ae", cells("mine", "minecraft:stone"));
    write(LIBRARY + "/halls.ae", cells("theirs", "minecraft:dirt"));

    assertEquals(
        Map.of(
            "AE3004 structure",
            Set.of(
                "If an element of yours in `own.ae` sets cells this one also sets, move or shrink"
                    + " it, or change what it sets there.")),
        explained());
  }

  @Test
  void anOverlapOfProtectionsOffersTheSitesOwnWhenItHasOne() throws Exception {
    write("site.ae", SITE);
    write(LIBRARY + "/halls.ae", "protection theirs { box = " + box(8, 10) + " }\n");
    write(LIBRARY + "/yards.ae", "protection other { box = " + box(10, 11) + " }\n");

    assertEquals(nothingForTheSite("AE3002 overlap"), explained());

    Files.delete(site.resolve(LIBRARY + "/yards.ae"));
    write("own.ae", "protection mine { box = " + box(10, 11) + " }\n");

    assertEquals(
        Map.of(
            "AE3002 overlap",
            Set.of(
                "If your protection in `own.ae` is the one that overlaps this one, shrink or"
                    + " move it.")),
        explained());
  }

  private static String box(int west, int east) {
    return "{ min = [" + west + ", 0, 2] max = [" + east + ", 0, 2] }";
  }

  private static String cells(String name, String block) {
    return "cells " + name + " { box = " + box(2, 2) + " block = \"" + block + "\" }\n";
  }

  @Test
  void cellsThatArePlanned() throws Exception {
    write("site.ae", SITE);
    write(
        LIBRARY + "/cells.ae",
        """
        cells floating {
          box = { min = [5, 12, 5] max = [5, 12, 5] }
          block = "minecraft:stone"
        }
        cells mystery {
          box = { min = [7, 12, 5] max = [7, 12, 5] }
          block = "fixture:unlisted"
        }
        cells empty {
          box = { min = [9, 12, 5] max = [9, 12, 5] }
          block = "minecraft:air"
        }
        downgrade empty { code = "AE4170" reason = "none is raised" }
        """);

    var expected = nothingForTheSite("AE5470 not_raised");
    expected.put(
        "AE4091 built_in_air", Set.of("Nothing needs fixing when the element is meant to float."));
    expected.put(
        "AE5001 unlisted_block",
        Set.of(
            "If the block comes from a mod, select a registry dump fetched from a server with that"
                + " mod."));
    expected.put(
        "AE5007 nothing_written",
        Set.of("Nothing needs fixing when the element is meant to stay as it is."));
    assertEquals(expected, explained());
  }

  @Test
  void elementsOfTheSiteThatClashWithTheLibrarysAreTheSitesToChange() throws Exception {
    write("site.ae", SITE);
    write(
        "own.ae",
        """
        lamp porch {}
        owns porch { roles = ["core:base"] }
        downgrade porch { code = "AE4090" reason = "site" }
        """);
    write(
        LIBRARY + "/halls.ae",
        """
        lamp porch {}
        owns porch { roles = ["core:base"] }
        downgrade porch { code = "AE4090" reason = "library" }
        """);

    var found = explained();

    assertEquals(
        Set.of(
            "Rename your own block of that name in `own.ae`, and update any member of yours that"
                + " names it."),
        found.get("AE2005 duplicate_name"));
    assertEquals(
        Set.of("Remove your own `owns` block of that element from `own.ae`."),
        found.get("AE2320 several"));
    assertEquals(
        Set.of("Remove the repeated code from your own `downgrade` block in `own.ae`."),
        found.get("AE2470 duplicate_code"));
  }

  @Test
  void aDataFileALibraryDoesNotShipIsLookedForInThatLibraryAlone() throws Exception {
    write("site.ae", SITE);
    write(LIBRARY + "/halls.ae", "lamp near { look = \"bean.txt\" }\n");
    write(LIBRARY + "/data/beams.txt", "beams");
    write(LIBRARY + "/far.ae", "lamp far { look = \"hall.txt\" }\n");
    // The site's files are no use to the library's design, however near their names.
    write("data/bean.tx", "site");
    write("data/hall.txt", "site");

    var compiling = compiling();
    var designs = SiteDirectory.captureWithDisk(site, List.of(LIBRARY), Map.of());
    var data = SiteDirectory.captureData(site, List.of(LIBRARY));
    var planner = new Planner(site, Fingerprint.of(new byte[0]).text());
    EditorResult result = EditorProjection.of(planner.compile(compiling, designs, data));
    var explanations = new Explainer(result).explainAll();

    assertEquals(
        List.of(
            "`hall.txt` names `data/hall.txt` of this file's library, which does not exist.",
            "`data/bean.txt` of this file's library does not exist. Did you mean `beams.txt`, which"
                + " does?"),
        explanations.stream().map(Explanation::summary).toList());
    for (Explanation explanation : explanations) {
      assertEquals(Explanation.Category.ENVIRONMENT, explanation.category());
      assertEquals(
          List.of(AUTHOR), explanation.steps().stream().map(Explanation.Step::text).toList());
      assertEquals(List.of(), explanation.fixes());
      assertTrue(
          explanation.facts().contains(new Explanation.Fact("data_files", "beams.txt")),
          explanation.facts().toString());
    }
  }

  private void write(String path, String text) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private static Member optional(String name, Member.Type type) {
    return Member.optional(new Name(name), type);
  }

  private static Registration kind(
      String name, String component, List<Member> members, Lowers lowers) {
    return new Registration(
        name, component, members, List.of(), List.of(), lowers, new TreeMap<>());
  }

  private static List<Registration> registrations() {
    var none = new Lowers.Forms(_ -> List.of());
    var lamp =
        kind(
            "lamp",
            LAMPS,
            List.of(
                optional("look", Member.Type.DATA_FILE),
                Member.optional(Member.kitFile(new Name("sheet"))),
                Member.solvedDataFile(new Name("solved")),
                optional("box", Member.Type.BOX),
                optional("block", Member.Type.RESOURCE_ID),
                optional("count", Member.Type.INTEGER),
                optional("target", Member.Type.ELEMENT),
                Member.optional(Member.choice(new Name("tone"), "warm", "cold")),
                Member.optional(
                    Member.records(
                        new Name("bays"),
                        Member.definesName(new Name("name"), new Name("bay")),
                        Member.optional(Member.refersToName(new Name("of"), new Name("bay")))))),
            none);
    var tally =
        kind(
            "tally", LAMPS, List.of(Member.required(new Name("count"), Member.Type.INTEGER)), none);
    var needy =
        new Registration(
            "needy",
            LAMPS,
            List.of(),
            List.of(Member.required(new Name("level"), Member.Type.INTEGER)),
            List.of(),
            new Lowers.Forms(element -> {
              element.setting(new Name("reach")).integer();
              return List.of();
            }),
            new TreeMap<>());
    var refuser =
        new Registration(
            "refuser",
            LAMPS,
            List.of(),
            List.of(Member.required(new Name("level"), Member.Type.INTEGER)),
            List.of(),
            new Lowers.Forms(_ -> {
              throw new LoweringRefusal("never");
            }),
            new TreeMap<>());
    var shaft =
        kind(
            "shaft",
            LAMPS,
            List.of(),
            new Lowers.Forms(_ -> List.of(new Form.Terminal(new Position(99, 0, 0), Side.EAST))));
    var mirror =
        new Registration(
            "mirror",
            LAMPS,
            List.of(optional("on", Member.Type.ELEMENT)),
            List.of(Member.required(new Name("level"), Member.Type.INTEGER)),
            List.of(new Read.OfFeature(new Name("on"), new Name("level"))),
            new Lowers.Forms(
                element -> List.of(new Form.Feature(new Name("level"), new Value.OfInteger(1)))),
            new TreeMap<>());
    return List.of(
        lamp,
        tally,
        needy,
        refuser,
        shaft,
        mirror,
        sconce(),
        kind("post", LAMPS, List.of(), none),
        kind("post", TWINS, List.of(), none),
        kind("gizmo", SPARE, List.of(), none));
  }

  /// A kind whose members stand for things the site does not have when a block leaves them out.
  private static Registration sconce() {
    var keeper = optional("keeper", Member.Type.ELEMENT);
    var lost = optional("lost", Member.Type.DATA_FILE);
    var far = optional("far", Member.Type.DATA_FILE);
    Member sheet = Member.optional(Member.kitFile(new Name("sheet")));
    var facts =
        List.of(
            declaration(keeper, MemberPresentation.builder().defaultElement(new Name("keeper"))),
            declaration(
                lost, MemberPresentation.builder().defaultDataFile("fixture.halls:nothing.txt")),
            declaration(far, MemberPresentation.builder().defaultDataFile("fixture.other:x.txt")),
            declaration(
                sheet,
                MemberPresentation.builder().defaultDataFile("fixture.halls:kits/broken.aekit")));
    return new Registration(
        "sconce",
        LAMPS,
        List.of(keeper, lost, far, sheet),
        List.of(),
        List.of(),
        new Lowers.Forms(_ -> List.of()),
        new TreeMap<>(),
        new MemberPresentation.Kind(facts, List.of()));
  }

  private static MemberPresentation.Declaration declaration(
      Member member, MemberPresentation.Builder facts) {
    return new MemberPresentation.Declaration(member, facts.build(), List.of());
  }

  private Planner.Compiling compiling() throws IOException {
    copyStoredFiles(snapshot, "snapshots");
    copyStoredFiles(registry, "registry");
    var stored =
        ((Outcome.Done<StoredInputs.Loaded>)
                StoredInputs.load(
                    new SnapshotStore(site),
                    new DigestPrefix(snapshotPrefix),
                    new DigestPrefix(registryPrefix)))
            .value();
    var lock =
        "{\"components\": {}, \"libraries\": {\"fixture.halls\": \"sha256:"
            + "c".repeat(64)
            + "\"}}";
    var lighting =
        new SettingsDeclaration(
            new Name("lighting"),
            List.of(Member.required(new Name("reach"), Member.Type.INTEGER)),
            new MemberPresentation.Kind(List.of(), List.of()));
    var components =
        new Loaded(
            registrations(),
            List.of(LAMPS, TWINS, SPARE),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(LAMPS, lighting),
            Map.of(LIBRARY, List.of(LAMPS, TWINS)),
            Optional.of(lock.getBytes(StandardCharsets.UTF_8)),
            Map.of());
    return new Planner.Compiling(
        new DigestPrefix(snapshotPrefix),
        stored,
        components,
        OptionalInt.empty(),
        Map.of(),
        Planner.CompileMode.EDITOR,
        List.of());
  }

  /// Uses the same stored bytes as a fixture site.
  private void copyStoredFiles(String fixture, String kind) throws IOException {
    Path source = Path.of(System.getProperty("assembly.fixtureRoot"), fixture, ".ae", kind);
    Path destination = Files.createDirectories(site.resolve(".ae").resolve(kind));
    try (var files = Files.list(source)) {
      for (Path file : files.toList()) {
        Path target = destination.resolve(file.getFileName());
        if (Files.notExists(target)) Files.copy(file, target);
      }
    }
  }
}
