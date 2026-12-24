package org.assemblyengine.engine.plan.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;

/// The report contributors the components of a load registered for their element kinds, and the
/// bytes of the data files the site names, which an element hands a contributor as it hands them to
/// a lowerer. The cell planner calls them once every element is planned, and the files they write
/// are the plan's `reports/`. It is in the shared plan package for the reason [Rules] is.
///
/// @param registered the contributors, in code point order of the component ids, then of the
///   contributor names
/// @param data the bytes of each data file the site's members name, by path relative to the site
/// @param settings the settings an element hands a contributor, which it reads as its lowerer does
public record Reports(List<Registered> registered, ElementData data, GroupSettings settings) {
  /// No contributor.
  public static final Reports NONE = new Reports(List.of(), Map.of());

  /// Contributors of components that declared no group of settings.
  public Reports(List<Registered> registered, Map<String, byte[]> data) {
    this(registered, ElementData.raw(data), GroupSettings.NONE);
  }

  /// The most bytes a report file may hold.
  static final int MAX_BYTES = 1 << 20;

  /// The directory of a plan that holds the report files.
  public static final String DIRECTORY = "reports/";

  /// Copies the contributor registrations.
  public Reports {
    registered = List.copyOf(registered);
  }

  /// A contributor of the elements of an element kind of a component.
  ///
  /// @param component the id of the component that registered it
  /// @param kind the element kind's name
  /// @param name the contributor's name among the contributors of the component
  /// @param contributor what reports on each element of the kind
  /// @param members the members the kind declares, which an element hands the contributor
  /// @param reads the reads the kind declares, of which an element answers the digest reads
  /// @param presentation the kind's registered member and field presentation
  public record Registered(
      String component,
      String kind,
      String name,
      ReportContributor contributor,
      List<Member> members,
      List<Read> reads,
      List<MemberPresentation.Declaration> presentation) {
    /// Copies the members and the reads.
    public Registered {
      members = List.copyOf(members);
      reads = List.copyOf(reads);
    }

    /// The path of the contributor's file in the plan: `reports/` and the last segment of the
    /// component's id, a `.`, the contributor's name and `.json`.
    public String path() {
      return DIRECTORY + component.substring(component.lastIndexOf('.') + 1) + "." + name + ".json";
    }
  }

  /// Whether UTF-8 can write every key and string of a report. It walks a list of its own, since
  /// only [#json] bounds how deep a report nests.
  public static boolean isWhole(Report report) {
    var pending = new ArrayDeque<Report>();
    pending.add(report);
    while (!pending.isEmpty()) {
      switch (pending.remove()) {
        case Report.Obj(Map<String, Report> members) -> {
          if (!members.keySet().stream().allMatch(ScalarText::isWhole)) {
            return false;
          }
          pending.addAll(members.values());
        }
        case Report.Arr(List<Report> elements) -> pending.addAll(elements);
        case Report.Str(String text) -> {
          if (!ScalarText.isWhole(text)) {
            return false;
          }
        }
        case Report.Int _, Report.Bool _ -> {}
      }
    }

    return true;
  }

  /// A report as the JSON value it is written as. The file nests the report in an object, so a
  /// report's own arrays and objects may nest to a depth one less than the limit.
  ///
  /// @throws IllegalArgumentException when a string holds a lone surrogate or the nesting is deeper
  ///   than 512
  public static JsonValue json(Report report) {
    return json(report, 1);
  }

  /// A report inside `enclosing` containers, the file's object among them.
  private static JsonValue json(Report report, int enclosing) {
    return switch (report) {
      case Report.Obj(Map<String, Report> members) -> {
        int depth = deeper(enclosing);

        var converted = new LinkedHashMap<String, JsonValue>();
        members.forEach((key, member) -> converted.put(key, json(member, depth)));
        yield new JsonObject(converted);
      }
      case Report.Arr(List<Report> elements) -> {
        int depth = deeper(enclosing);

        var converted = new ArrayList<JsonValue>();
        elements.forEach(element -> converted.add(json(element, depth)));
        yield new JsonArray(converted);
      }
      case Report.Str(String text) -> new JsonString(text);
      case Report.Int(long integer) -> new JsonInteger(integer);
      case Report.Bool.TRUE -> JsonBoolean.TRUE;
      case Report.Bool.FALSE -> JsonBoolean.FALSE;
    };
  }

  /// The number of containers a value inside one more container is nested in, refusing one past the
  /// limit of canonical JSON before any deeper value is converted.
  private static int deeper(int enclosing) {
    if (enclosing >= JsonValue.MAX_DEPTH) {
      throw new IllegalArgumentException(
          "a report is nested deeper than " + JsonValue.MAX_DEPTH + " in its file");
    }

    return enclosing + 1;
  }

  /// The bytes of a report file that holds the reports of the elements whose call returned, by the
  /// elements' names. A call that ended has no member, so the file of a contributor all of whose
  /// calls ended holds none.
  ///
  /// @throws IllegalArgumentException when the file is larger than 1 MiB
  public static byte[] file(String path, SortedMap<String, JsonValue> reports) {
    var members = new LinkedHashMap<String, JsonValue>(reports);

    byte[] bytes = CanonicalJson.write(new JsonObject(members));

    if (bytes.length > MAX_BYTES) {
      throw new IllegalArgumentException(
          path + " is " + bytes.length + " bytes, more than " + MAX_BYTES);
    }

    return bytes;
  }
}
