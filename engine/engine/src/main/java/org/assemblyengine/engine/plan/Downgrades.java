package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.plan.directory.PlanPaths;

/// What a site's `downgrade` blocks make of a plan's findings: which are downgraded, which blocks
/// downgrade nothing, whether the plan blocks, and what `downgrades.json` holds.
///
/// @param findings the plan's findings with an `AE5470` for each block that downgrades nothing, by
///   path, line, column, code, cause and member name, and then by message
/// @param downgraded the findings changed to warnings
/// @param blocking whether a finding that is not downgraded has a code of the severity `error`
/// @param file the value of `downgrades.json`, for a plan with a downgraded finding
record Downgrades(
    List<Finding> findings, Set<Finding> downgraded, boolean blocking, Optional<JsonValue> file) {
  /// The member of `downgrades.json` that lists the entries.
  static final String ENTRIES = PlanPaths.DOWNGRADE_ENTRIES;

  /// Applies the site's downgrades to `raised`, every finding the plan raises.
  static Downgrades of(Site site, List<Finding> raised) {
    return of(site, raised, UnaryOperator.identity());
  }

  /// Match the local compiler findings before projecting typed names to their published spelling.
  static Downgrades of(Site site, List<Finding> raised, UnaryOperator<String> element) {
    var findings = new ArrayList<>(raised);
    var downgraded = new ArrayList<Finding>();
    // The site's downgrades are in order of element and then code, which is the order the entries
    // of `downgrades.json` keep.
    var entries = new ArrayList<JsonValue>();

    for (Site.Downgrade downgrade : site.downgrades()) {
      List<Finding> of = raised.stream().filter(finding -> downgrades(downgrade, finding)).toList();

      if (of.isEmpty()) {
        findings.add(
            new Finding.Named(
                Code.PLAN_DOWNGRADE, Cause.NOT_RAISED, downgrade.place(), downgrade.element()));
      }

      // They are all of the block's code and differ in no member of an entry, so the element and
      // code get one entry however many findings there are.
      if (!of.isEmpty() && of.getFirst().code().downgradable()) {
        downgraded.addAll(of);
        entries.add(entry(of.getFirst(), downgrade, element.apply(downgrade.element())));
      }
    }

    boolean blocking =
        raised.stream()
            .anyMatch(finding -> !finding.code().warning() && !downgraded.contains(finding));

    Optional<JsonValue> file = entries.isEmpty() ? Optional.empty() : Optional.of(file(entries));

    return new Downgrades(
        SiteCheck.orderedByMessage(findings.stream().map(f -> qualify(f, element)).toList()),
        Set.copyOf(downgraded.stream().map(f -> qualify(f, element)).toList()),
        blocking,
        file);
  }

  /// Names in extension messages, block IDs and report text have no element scope.
  static Finding qualify(Finding finding, UnaryOperator<String> element) {
    if (!(finding instanceof Finding.Named named)) return finding;
    if (!ELEMENT_FINDINGS.contains(named.code())) return finding;
    return new Finding.Named(
        named.code(),
        named.cause(),
        named.place(),
        element.apply(named.name()),
        named.cells(),
        named.reason(),
        named.propagation());
  }

  private static final Set<Code> ELEMENT_FINDINGS =
      EnumSet.of(
          Code.LOWERING,
          Code.CONFLICT,
          Code.SOLVED_DATA,
          Code.TAKEN_FROM_SOLVED,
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
          Code.PLAN_CELLS,
          Code.PLAN_SUPPORT,
          Code.PLAN_UNCHANGED,
          Code.PLAN_FILL_SKIPPED,
          Code.PLAN_STILL_BUILT,
          Code.PLAN_POST,
          Code.PLAN_DOWNGRADE);

  /// Whether a finding is of the block's code and names the block's element. When its code is
  /// downgradable the block downgrades it, and either way the block names a code the plan raises
  /// for the element.
  private static boolean downgrades(Site.Downgrade downgrade, Finding finding) {
    return finding.code().text().equals(downgrade.code())
        && finding instanceof Finding.Named named
        && finding.code().template().contains("{name}")
        && named.name().equals(downgrade.element());
  }

  /// The entry of an element's downgraded findings of a code: their cause and the code, the element
  /// and the block's reason.
  private static JsonValue entry(Finding finding, Site.Downgrade downgrade, String element) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("cause", new JsonString(finding.cause().text()));
    members.put("code", new JsonString(finding.code().text()));
    members.put("element", new JsonString(element));
    members.put("reason", new JsonString(downgrade.reason()));

    return new JsonObject(members);
  }

  /// Builds the JSON file that records the downgraded finding entries.
  private static JsonValue file(List<JsonValue> entries) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put(ENTRIES, new JsonArray(entries));

    return new JsonObject(members);
  }
}
