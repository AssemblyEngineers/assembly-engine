package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.Language;
import org.junit.jupiter.api.Test;

/// Asks for the explanation of every finding that a locked library's design or kit can have. Each
/// sends the reader to the library's author, and each step before that is one the site can take
/// without changing the library's file.
class LibraryFindingsTest {
  private static final String LIBRARY = ".ae/libraries/locked";
  private static final String DESIGN = LIBRARY + "/halls.ae";
  private static final String KIT = LIBRARY + "/data/kits/plain.aekit";
  private static final String AUTHOR =
      "Tell the library's author, or lock another version of the library, or of the component that"
          + " carries it. Do not edit the file here: a change to a locked library's file breaks its"
          + " fingerprint.";
  private static final String COMPONENT =
      "Report it to the author of the component that registers the element's kind.";
  // A verb that opens a sentence and tells the reader to edit something.
  private static final Pattern ORDER =
      Pattern.compile("(^|\\. )(Add|Change|Delete|Fix|Move|Remove|Rename|Set|Write) ");

  private static final Set<Code> IN_A_DESIGN =
      EnumSet.of(
          Code.SYNTAX,
          Code.NUMBER_SYNTAX,
          Code.BLOCK_TYPE,
          Code.MEMBER,
          Code.VALUE,
          Code.DUPLICATE_ELEMENT,
          Code.OWNS,
          Code.DATA_FILE,
          Code.WRITTEN_SOLVED_MEMBER,
          Code.MEMBER_DEFAULT,
          Code.DOWNGRADE,
          Code.VIEW,
          Code.PROTECTION,
          Code.CHOICE,
          Code.SETTINGS_BLOCK,
          Code.LOCAL_NAME,
          Code.ELEMENT_REFERENCE,
          Code.OPEN_NAME,
          Code.TEMPLATE_INPUT,
          Code.TEMPLATE_TYPE,
          Code.TEMPLATE_CYCLE,
          Code.TEMPLATE_CALL,
          Code.TEMPLATE_ARGUMENT,
          Code.TEMPLATE_VALUE,
          Code.TEMPLATE_OVERRIDE,
          Code.TEMPLATE_ROW,
          Code.TEMPLATE_LIMIT,
          Code.TEMPLATE_EACH,
          Code.OUTSIDE_BOUNDS,
          Code.VIEW_OUTSIDE_BOUNDS,
          Code.OVERLAPPING_PROTECTIONS,
          Code.LOWERING,
          Code.CONFLICT,
          Code.SOLVED_DATA,
          Code.TAKEN_FROM_SOLVED,
          Code.SETTING,
          Code.PHYSICAL_COMPONENT,
          Code.PHYSICAL_FLOATING_BUILD,
          Code.PHYSICAL_FALLING,
          Code.PHYSICAL_LEAF,
          Code.ORIGINAL_GRAVITY_ORDER,
          Code.PHYSICAL_SEAM,
          Code.PHYSICAL_SUPPORT,
          Code.PHYSICAL_MISSING_SEAM,
          Code.PHYSICAL_UNCARRIED_SPAN,
          Code.PHYSICAL_EMPTY_SPAN,
          Code.PHYSICAL_SHARED_STRETCH,
          Code.RULE_EXTENSION,
          Code.RULE_FINISHED,
          Code.PLAN_CELLS,
          Code.PLAN_SUPPORT,
          Code.PLAN_UNCHANGED,
          Code.PLAN_FILL_SKIPPED,
          Code.PLAN_POST,
          Code.PLAN_UNDESCRIBED,
          Code.PLAN_DOWNGRADE);

  private static final Set<Code> IN_A_KIT =
      EnumSet.of(
          Code.SYNTAX,
          Code.NUMBER_SYNTAX,
          Code.MEMBER,
          Code.VALUE,
          Code.KIT_ENTRY,
          Code.KIT_BLOCK,
          Code.KIT_NAME,
          Code.KIT_SECTION,
          Code.KIT_PART,
          Code.KIT_SURFACE);

  // Placed at `site.ae`, and about a locked library's file when the path they name is in one.
  private static final Set<Code> ABOUT_A_SOLVED_DIRECTORY =
      EnumSet.of(Code.ORPHAN_SOLVED_FILE, Code.RESERVED_PATH_SPELLING);

  // Findings of headers, the command line, a plan, a server or the world store.
  private static final Set<Code> IN_NEITHER =
      EnumSet.of(
          Code.NOT_CANONICAL,
          Code.COMMAND_LINE,
          Code.SITE_FILE,
          Code.USES,
          Code.HEADER,
          Code.SHARED_EVIDENCE,
          Code.PLAN_APPLY,
          Code.INDEX,
          Code.INDEX_DRIFT,
          Code.PLAN_UNREADABLE,
          Code.PLAN_STILL_BUILT,
          Code.PLAN_STAGE,
          Code.PLAN_MERGE,
          Code.SYNC_REFUSED,
          Code.SYNC_ANSWER,
          Code.APPLY_SERVER,
          Code.APPLY_SETTING,
          Code.APPLY_ANSWER,
          Code.APPLY_REFUSED,
          Code.APPLY_FAILED,
          Code.APPLY_NOT_PUT_BACK,
          Code.APPLY_RECEIPTS,
          Code.ROLLBACK_RECEIPT,
          Code.CHECK_BUILD,
          Code.APPLY_GATE,
          Code.APPLY_PROTECTIONS,
          Code.APPLY_FIDELITY,
          Code.APPLY_RECONCILE,
          Code.APPLY_LIVE,
          Code.ROLLBACK_GATE,
          Code.ROLLBACK_WATER,
          Code.ROLLBACK_FALLBACK,
          Code.ROLLBACK_SOIL,
          Code.SYNC_STREAM,
          Code.SYNC_PROTOCOL,
          Code.RENDER_VIEW,
          Code.RENDER_PLAN,
          Code.RENDER_ASSETS,
          Code.INSPECTION_NOTE,
          Code.SCENE_REQUEST,
          Code.SCENE_PRUNE,
          Code.ASSETS_BUILD,
          Code.SERVERS_FILE,
          Code.UNKNOWN_SERVER,
          Code.STORED_FILE,
          Code.FAMILY,
          Code.LOCK_FILE,
          Code.LOCK_COMPONENT,
          Code.LOCK_LIBRARY,
          Code.REGISTRATION,
          Code.CONFIRM,
          Code.BLOCK_PACK_FILE,
          Code.BLOCK_PACK_FAMILY,
          Code.ROLE,
          Code.UNKNOWN_CODE,
          Code.MEMBER_SHAPE,
          Code.NUMBER_REGISTRATION,
          Code.SETTINGS_REGISTRATION,
          Code.MANIFEST,
          Code.ENVIRONMENT_UNREADABLE,
          Code.DISTRIBUTION_INDEX,
          Code.DISTRIBUTION_COMPONENT,
          Code.LOCK_PART,
          Code.AUTHORING_PART,
          Code.ENVIRONMENT_BUSY,
          Code.QUERY_SIZE,
          Code.SNAPSHOT_PRUNE,
          Code.SOLVE,
          Code.MISPLACED_SOLVER_STORE,
          Code.ORPHAN_SOLVER_STORE,
          Code.STALE_SOLVE,
          Code.COMPONENT_REMOVAL,
          Code.TOOL_UPDATE,
          Code.UNKNOWN_KIND);

  @Test
  void everyCodeIsSaidToBeOrNotToBeInALibrarysFile() {
    var listed = EnumSet.copyOf(IN_A_DESIGN);
    listed.addAll(IN_A_KIT);
    listed.addAll(ABOUT_A_SOLVED_DIRECTORY);
    assertEquals(Set.of(), intersection(listed, IN_NEITHER));

    listed.addAll(IN_NEITHER);
    assertEquals(EnumSet.allOf(Code.class), listed);
  }

  @Test
  void theOnlyStepsBesideTheAuthorsAreOnesThatLeaveTheLibrarysFile() {
    var others = new LinkedHashMap<String, List<String>>();
    for (Code code : Code.values()) {
      for (Cause cause : code.causes()) {
        if (IN_A_DESIGN.contains(code)) check(others, code, cause, DESIGN);
        if (IN_A_KIT.contains(code)) check(others, code, cause, KIT);
      }
    }

    assertEquals(siteSteps(), others);
  }

  @Test
  void noSummaryOrdersAnEditOfALibrarysFile() {
    var summaries = new LinkedHashMap<String, String>();
    var explainer = new Explainer(result());
    for (Code code : Code.values()) {
      for (Cause cause : code.causes()) {
        var findings = new ArrayList<Finding>();
        if (IN_A_DESIGN.contains(code)) findings.add(finding(code, cause, DESIGN));
        if (IN_A_KIT.contains(code)) findings.add(finding(code, cause, KIT));
        if (ABOUT_A_SOLVED_DIRECTORY.contains(code)) {
          findings.add(solvedDirectory(code, LIBRARY + "/data/solved/porch.path.json"));
        }
        for (Finding finding : findings) {
          if (!ORDER.matcher(finding.message()).find()) continue;
          summaries.put(code.text(), explainer.explain(finding).summary());
        }
      }
    }

    // These are the findings whose catalog message orders an edit.
    assertEquals(
        Map.of(
            "AE2341",
            "`porch` is a solved member, read from its solved file, and the library's design writes"
                + " it."),
        summaries);
  }

  @Test
  void aSolvedDirectoryFindingAboutALibraryIsTheAuthorsAlone() {
    var explainer = new Explainer(result());
    for (Code code : ABOUT_A_SOLVED_DIRECTORY) {
      Explanation theirs =
          explainer.explain(solvedDirectory(code, LIBRARY + "/data/solved/porch.path.json"));
      assertEquals(List.of(AUTHOR), texts(theirs), code.text());
      assertEquals(Explanation.Category.ENVIRONMENT, theirs.category(), code.text());
      if (code == Code.ORPHAN_SOLVED_FILE) {
        assertEquals(
            "`"
                + LIBRARY
                + "/data/solved/porch.path.json` is a solved file of a locked library, and no"
                + " element of the library declares it.",
            theirs.summary());
      }

      Finding own = solvedDirectory(code, "data/solved/porch.path.json");
      Explanation ours = explainer.explain(own);
      assertEquals(own.message(), ours.summary(), code.text());
      assertEquals(
          List.of(FindingCatalog.entry(code).orElseThrow().remedy()), texts(ours), code.text());
    }
  }

  @Test
  void boundsAdvicePointsToTheAssemblyHeaderOutsideTheLockedLibrary() {
    String library = ".ae-world/libraries/" + "c".repeat(64);
    String design = library + "/halls.ae";
    var finding = finding(Code.OUTSIDE_BOUNDS, Cause.OUTSIDE_BOUNDS, design);
    var metadata = new EditorResult.Metadata(List.of(), Map.of(library, List.of()), List.of());
    var unselected = new EditorResult.Stored.Unselected();
    var result =
        new EditorResult(
            List.of(),
            Map.of(
                "world.ae",
                source("world hall { format = 2 language = 1 }"),
                "bay/assembly.ae",
                source(
                    "assembly bay { dimension = \"minecraft:overworld\" "
                        + "bounds = { min = [0,0,0] max = [15,15,15] } }"),
                design,
                source("lamp porch {}")),
            List.of(),
            Optional.empty(),
            Optional.of(metadata),
            Optional.empty(),
            new EditorResult.Status(unselected, unselected, List.of()));

    assertEquals(
        List.of("Widen `bounds` in `bay/assembly.ae` if the assembly really is larger.", AUTHOR),
        texts(new Explainer(result).explain(finding)));
  }

  @Test
  void onlyTheSitesSideOfTheSameClashIsOffered() {
    var theirs = named(Code.DOWNGRADE, Cause.DUPLICATE_CODE, DESIGN, "porch");
    var findings =
        List.of(
            theirs,
            named(Code.DOWNGRADE, Cause.DUPLICATE_CODE, "own.ae", "porch"),
            named(Code.DOWNGRADE, Cause.DUPLICATE_CODE, "other.ae", "shed"),
            named(Code.DOWNGRADE, Cause.BLANK_REASON, "blank.ae", "porch"));

    assertEquals(
        List.of("Remove the repeated code from your own `downgrade` block in `own.ae`.", AUTHOR),
        texts(new Explainer(result(Map.of(), findings)).explain(theirs)));
  }

  @Test
  void onlyACellsElementsPayloadComesFromTheBlockPack() {
    var finding = named(Code.PLAN_CELLS, Cause.NO_BLOCK_ENTITY, DESIGN, "porch");

    assertEquals(
        List.of("Lock the block pack that matches the registry dump.", AUTHOR),
        texts(new Explainer(result(Map.of(DESIGN, "cells porch {}"), List.of())).explain(finding)));
    assertEquals(List.of(COMPONENT, AUTHOR), texts(new Explainer(result()).explain(finding)));
  }

  @Test
  void anOwnsBlockOfTheSiteIsWhereItsSeamsCanHaveGone() {
    var finding = named(Code.PHYSICAL_MISSING_SEAM, Cause.NO_SEAM, DESIGN, "porch");
    String owns = "owns porch { roles = [\"core:base\"] }";

    assertEquals(
        List.of(
            "If your `owns` block of `porch` in `own.ae` leaves out a role the element's seams"
                + " stand on, list that role in it.",
            AUTHOR),
        texts(new Explainer(result(Map.of("own.ae", owns), List.of())).explain(finding)));
    var theirs = Map.of(DESIGN, "lamp porch {}\n" + owns, "own.ae", "owns shed { roles = [] }");
    assertEquals(
        List.of(COMPONENT, AUTHOR),
        texts(new Explainer(result(theirs, List.of())).explain(finding)));
  }

  private static List<String> texts(Explanation explanation) {
    return explanation.steps().stream().map(Explanation.Step::text).toList();
  }

  private static Finding named(Code code, Cause cause, String path, String name) {
    return new Finding.Named(code, cause, new Place.Position(path, 1, 1), name);
  }

  private static Finding solvedDirectory(Code code, String path) {
    String name =
        code == Code.RESERVED_PATH_SPELLING ? path + " must be spelled data/solved" : path;
    return new Finding.Named(
        code, Cause.NOT_ACCEPTED, new Place.WholeFile(Language.SITE_FILE), name);
  }

  private static <T> Set<T> intersection(Set<T> first, Set<T> second) {
    return first.stream()
        .filter(second::contains)
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
  }

  /// Explains one finding in a library's file, and keeps the steps that come before the author's.
  private static void check(Map<String, List<String>> others, Code code, Cause cause, String path) {
    String key = code.text() + " " + cause.text() + (path.equals(KIT) ? " in a kit" : "");
    Explanation explanation = new Explainer(result()).explain(finding(code, cause, path));
    var steps = new ArrayList<>(texts(explanation));

    assertEquals(AUTHOR, steps.removeLast(), key);
    assertEquals(List.of(), explanation.fixes(), key);
    if (steps.isEmpty()) {
      assertEquals(Explanation.Category.ENVIRONMENT, explanation.category(), key);
      return;
    }
    others.put(key, Collections.unmodifiableList(steps));
  }

  private static Finding finding(Code code, Cause cause, String path) {
    var place = new Place.Position(path, 1, 1);
    String template = code.template();
    boolean named =
        template.contains("{member}") || template.contains("{type}") || template.contains("{name}");
    // A missing setting is named as the lowerer asked for it.
    String name = code == Code.SETTING ? "width in settings halls" : "porch";
    return named
        ? new Finding.Named(code, cause, place, name)
        : new Finding.Plain(code, cause, place);
  }

  private static EditorResult result() {
    return result(Map.of(), List.of());
  }

  /// One compile with `designs` added to or in place of its two files, and `findings` reported.
  private static EditorResult result(Map<String, String> designs, List<Finding> findings) {
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    sources.put("site.ae", source("site test {}"));
    sources.put(DESIGN, source("lamp porch {}"));
    designs.forEach((path, text) -> sources.put(path, source(text)));
    var diagnostics =
        findings.stream()
            .map(finding -> new EditorResult.Diagnostic(finding, Finding.Standing.ERROR))
            .toList();
    var metadata =
        new EditorResult.Metadata(
            List.of(),
            Map.of(LIBRARY, List.of("example.halls")),
            List.of(),
            List.of(),
            EditorResult.BlockStates.NONE,
            Map.of("fixture.halls", LIBRARY));
    return new EditorResult(
        diagnostics,
        sources,
        List.of(),
        Optional.of(List.of()),
        Optional.of(metadata),
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()),
        Map.of(KIT, source("kit plain {}")));
  }

  private static EditorResult.Source source(String text) {
    return new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8));
  }

  /// What the site can do about a finding in a library's file, for the findings it can do anything
  /// about without changing that file.
  private static Map<String, List<String>> siteSteps() {
    var steps = new LinkedHashMap<String, List<String>>();
    String engine = "Use an engine that reads the version it was written for.";
    steps.put("AE2600 unsupported_version in a kit", List.of(engine));
    steps.put(
        "AE2601 undescribed_state in a kit",
        List.of("Lock a block pack that describes the block."));
    steps.put(
        "AE2601 unlisted_block in a kit",
        List.of("Select the dump of the server that has this block, if one does."));
    String widen = "Widen `bounds` in `site.ae` if the assembly really is larger.";
    add(steps, widen, "AE3001 outside_bounds", "AE3480 outside_bounds", "AE5001 outside_bounds");
    add(
        steps,
        "If an element of your own changes the cells of the element this one reads, move it.",
        "AE3003 composed_unsettled",
        "AE3003 unsettled_facet");
    add(
        steps,
        "If an element of your own changes a cell the ground read reaches, move it.",
        "AE3003 unseen_ground");
    add(
        steps,
        "Fetch a snapshot that covers the column.",
        "AE3003 no_ground",
        "AE3003 unknown_ground");
    add(
        steps,
        COMPONENT,
        "AE3003 invalid_payload",
        "AE3003 malformed_property",
        "AE3003 malformed_resource_id",
        "AE3003 malformed_tag",
        "AE3003 malformed_report",
        "AE4172 no_seam",
        "AE4174 no_cells",
        "AE5001 field_type",
        // The synthetic element is an extension's.
        "AE5001 no_block_entity",
        "AE5001 undeclared_field");
    add(
        steps,
        "Write `settings halls { ... }` in a design file of the assembly, with `width` and the other"
            + " required settings of the group. If the component that declares the group is not in"
            + " `uses` in `world.ae`, add it first.",
        "AE3510 missing_setting");
    physicalSteps(steps);
    planningSteps(steps);
    return steps;
  }

  private static void physicalSteps(Map<String, List<String>> steps) {
    add(
        steps,
        "Add elements of your own that support what is unsupported, or join it to ground.",
        "AE4090 newly_floating");
    add(steps, "Nothing needs fixing when the element is meant to float.", "AE4091 built_in_air");
    add(
        steps,
        "Add an element of your own that sets a block that does not fall under the falling block.",
        "AE4160 falling");
    add(
        steps,
        "Add an element of your own that sets a log fewer than 7 steps from the leaf through"
            + " leaves.",
        "AE4161 decaying");
    add(
        steps,
        "Add an element of your own at the seam cell: one of a kind the component's seam"
            + " condition lists, or one that sets a block the condition lists.",
        "AE4170 open_seam");
    add(
        steps,
        "Add an element of your own that sets the neighbor to a block the role's support condition"
            + " accepts.",
        "AE4171 unmet_support");
    add(steps, "Add an element of your own that carries the span.", "AE4173 uncarried");
    add(
        steps,
        "If the other element is your own, delete it, or shorten it so that each element carries its"
            + " own part.",
        "AE4175 shared_stretch");
  }

  private static void planningSteps(Map<String, List<String>> steps) {
    add(
        steps,
        "Lock a block pack whose `families.json` declares the block with a `default_payload`.",
        "AE5001 block_entity");
    add(steps, "Roll back the apply that recorded the claim.", "AE5001 claimed");
    add(
        steps,
        "If the protection is your own, move or remove it, or name the element in its `allows`.",
        "AE5001 protected");
    add(steps, "Fetch a snapshot that covers the element's cells.", "AE5001 unknown_content");
    add(
        steps,
        "If the block comes from a mod, select a registry dump fetched from a server with that"
            + " mod.",
        "AE5001 unlisted_block");
    add(
        steps,
        "Add a `cells` element of your own that sets air where the block that leans on this element"
            + " stands.",
        "AE5004 unwritten_dependent");
    add(
        steps,
        "Nothing needs fixing when the element is meant to stay as it is.",
        "AE5007 nothing_written",
        "AE5007 sets_no_cells");
    add(steps, "Review the skipped area against the current snapshot.", "AE5008 block_not_listed");
    add(
        steps,
        "Fetch a snapshot that reads each cell beside and above the element's walls.",
        "AE5270 unknown_neighbor");
    add(
        steps,
        "If the block above the wall is your own, move it, or change it to one whose bottom face"
            + " is full.",
        "AE5270 unknown_shape");
    add(
        steps,
        "Add a `cells` element of your own that sets the neighbor (the wall above, or the block"
            + " beside the wall, such as a stair or a slab) to the state it has.",
        "AE5270 unsettled_neighbor");
    add(
        steps,
        "Lock a block pack that describes how the block follows its neighbors.",
        "AE5271 undescribed_state");
  }

  private static void add(Map<String, List<String>> steps, String step, String... findings) {
    for (String finding : findings) {
      steps.put(finding, List.of(step));
    }
  }
}
