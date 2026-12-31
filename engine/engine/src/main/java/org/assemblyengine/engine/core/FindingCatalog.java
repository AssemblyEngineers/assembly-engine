package org.assemblyengine.engine.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// The remedy and explanation the findings catalog gives each code. The build copies the catalog
/// into this package's resources, and this reads that copy, so the editor's guidance for a code is
/// the catalog's own words rather than a second copy of them.
public final class FindingCatalog {
  private static final Pattern WORD = Pattern.compile("\\S+", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Map<String, CatalogEntry> ENTRIES = read();

  private FindingCatalog() {}

  /// Keep the cause-specific instructions alongside the public entry.
  private record CatalogEntry(Entry entry, Map<String, String> steps) {}

  /// What the catalog says about one code.
  ///
  /// @param remedy what to do about a finding of the code
  /// @param explanation why the rule exists and what each cause means
  /// @param fixes the edits the catalog lists for findings of the code
  public record Entry(String remedy, String explanation, List<Fix> fixes) {
    /// Copies the fixes.
    public Entry {
      fixes = List.copyOf(fixes);
    }
  }

  /// One fix the catalog lists for a cause of a code.
  ///
  /// @param cause the cause the fix is for
  /// @param edit the edit, such as `unquote`, that says which text the fix replaces and with what
  /// @param title what the fix does, as an editor lists it
  /// @param mechanical whether applying the fix needs no choice of the author's
  /// @param effect what the design means once the fix is applied
  public record Fix(String cause, String edit, String title, boolean mechanical, String effect) {}

  /// The catalog's entry for a code.
  public static Optional<Entry> entry(Code code) {
    return Optional.ofNullable(ENTRIES.get(code.text())).map(CatalogEntry::entry);
  }

  /// The step for this cause alone, when the catalog supplies one.
  public static Optional<String> step(Code code, Cause cause) {
    return Optional.ofNullable(ENTRIES.get(code.text()))
        .map(entry -> entry.steps().get(cause.text()));
  }

  /// Keep an instruction whole. An absent or oversized instruction points to the full remedy.
  public static String boundedStep(Code code, String instruction) {
    if (instruction.isEmpty() || WORD.matcher(instruction).results().limit(61).count() > 60) {
      return "See ae explain " + code.text() + " for the next step.";
    }
    return instruction;
  }

  /// The fix the catalog lists for a cause of a code, when it lists one.
  public static Optional<Fix> fix(Code code, Cause cause) {
    return entry(code).stream()
        .flatMap(entry -> entry.fixes().stream())
        .filter(fix -> fix.cause().equals(cause.text()))
        .findFirst();
  }

  /// Reads the copied catalog once.
  private static Map<String, CatalogEntry> read() {
    try (InputStream input = FindingCatalog.class.getResourceAsStream("findings.json")) {
      if (input == null) {
        throw new EngineFault("finding-catalog-is-packaged", "findings.json is not a resource");
      }
      if (!(CanonicalJson.readValue(input.readAllBytes()) instanceof ReadResult.Accepted accepted)
          || !(accepted.value() instanceof JsonObject catalog)) {
        throw new EngineFault("finding-catalog-is-packaged", "findings.json is not an object");
      }
      var entries = new TreeMap<String, CatalogEntry>(CodePointOrder.INSTANCE);
      catalog
          .members()
          .forEach((code, value) ->
              entries.put(
                  code,
                  new CatalogEntry(
                      new Entry(text(value, "remedy"), text(value, "explanation"), fixes(value)),
                      steps(value))));
      return entries;
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// The instructions keyed by the cause spelling used in the catalog.
  private static Map<String, String> steps(JsonValue entry) {
    if (!(entry instanceof JsonObject object
        && object.members().get("steps") instanceof JsonObject listed)) {
      return Map.of();
    }
    var steps = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    listed.members().forEach((cause, value) -> steps.put(cause, ((JsonString) value).value()));
    return Map.copyOf(steps);
  }

  /// The fixes of an entry, which are none when it lists none.
  private static List<Fix> fixes(JsonValue entry) {
    if (!(entry instanceof JsonObject object
        && object.members().get("fixes") instanceof JsonArray listed)) {
      return List.of();
    }

    return listed.elements().stream()
        .filter(JsonObject.class::isInstance)
        .map(JsonObject.class::cast)
        .map(fix ->
            new Fix(
                text(fix, "cause"),
                text(fix, "edit"),
                text(fix, "title"),
                fix.members().get("mechanical") == JsonBoolean.TRUE,
                text(fix, "effect")))
        .toList();
  }

  /// One string member of an entry, or empty text when it is absent.
  private static String text(JsonValue entry, String name) {
    return entry instanceof JsonObject object && object.members().get(name) instanceof JsonString s
        ? s.value()
        : "";
  }
}
