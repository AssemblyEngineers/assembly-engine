package fixture.reports;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.space.Box;
import java.util.List;
import java.util.Map;

/// The report contributors of the component, by mode. The allow-list gives a component no member of
/// `String` and no map that keeps an order, so a report is built from `Map.ofEntries`, whose order
/// changes from one run to the next, and the plan has to sort its keys.
final class Contribution implements ReportContributor {
  /// The element's name, the bounds and the first block of its planned cells, and values of every
  /// kind of report.
  static final int SUMMARY = 0;

  /// The corner of the planned cells with the lowest coordinates, as an array.
  static final int OUTLINE = 1;

  /// An object with ten keys, written out of order, and one inside it that has three.
  static final int JUMBLE = 2;

  /// Always throws.
  static final int BOMB = 3;

  /// A string of 2 MiB.
  static final int FAT = 4;

  private final int mode;

  Contribution(int mode) {
    this.mode = mode;
  }

  @Override
  public Report contribute(Element element, Facet planned) {
    if (mode == BOMB) {
      throw new IllegalStateException("the report bomb failed");
    }
    if (mode == FAT) {
      String text = "0123456789abcdef";
      for (int i = 0; i < 17; i++) {
        text = text + text;
      }
      return new Report.Str(text);
    }
    if (mode == JUMBLE) {
      return new Report.Obj(
          Map.ofEntries(
              Map.entry("b", new Report.Int(2)),
              Map.entry("a", new Report.Int(1)),
              Map.entry("B", new Report.Int(3)),
              Map.entry("_", new Report.Int(4)),
              Map.entry("10", new Report.Int(5)),
              Map.entry("9", new Report.Int(6)),
              Map.entry("z", new Report.Int(7)),
              Map.entry("Z", new Report.Int(8)),
              Map.entry("aa", new Report.Int(9)),
              Map.entry(
                  "a1",
                  new Report.Obj(
                      Map.ofEntries(
                          Map.entry("y", Report.Bool.TRUE),
                          Map.entry("x", new Report.Arr(List.of(new Report.Int(-1)))),
                          Map.entry("w", new Report.Str("")))))));
    }
    Box bounds = planned.bounds();
    if (mode == OUTLINE) {
      return new Report.Arr(
          List.of(
              new Report.Int(bounds.min().x()),
              new Report.Int(bounds.min().y()),
              new Report.Int(bounds.min().z())));
    }
    return new Report.Obj(
        Map.ofEntries(
            Map.entry("name", new Report.Str(element.name().text())),
            Map.entry("empty", planned.isEmpty() ? Report.Bool.TRUE : Report.Bool.FALSE),
            Map.entry("min_x", new Report.Int(bounds.min().x())),
            Map.entry("min_y", new Report.Int(bounds.min().y())),
            Map.entry("min_z", new Report.Int(bounds.min().z())),
            Map.entry("max_x", new Report.Int(bounds.max().x())),
            Map.entry("max_y", new Report.Int(bounds.max().y())),
            Map.entry("max_z", new Report.Int(bounds.max().z())),
            Map.entry("block", new Report.Str(planned.content(bounds.min()).block())),
            Map.entry("offset", new Report.Int(-5)),
            Map.entry("note", new Report.Str("tab\t\"quote\" é\n")),
            Map.entry("tags", new Report.Arr(List.of(new Report.Str("b"), new Report.Str("a"))))));
  }
}
