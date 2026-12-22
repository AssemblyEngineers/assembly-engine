package fixture.piers;

import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The report contributor of a `pier`: an object whose `water` counts the cells of water the plan
/// replaces for the element.
final class Water implements ReportContributor {
  @Override
  public Report contribute(Element element, Facet planned) {
    // The plan calls the method of three arguments, so this one is never reached.
    throw new IllegalStateException("the plan gave no replaced cells");
  }

  @Override
  public Report contribute(Element element, Facet planned, Facet replaced) {
    Box bounds = replaced.bounds();
    long water = 0;

    for (long y = bounds.min().y(); y <= bounds.max().y(); y++) {
      for (long z = bounds.min().z(); z <= bounds.max().z(); z++) {
        for (long x = bounds.min().x(); x <= bounds.max().x(); x++) {
          Position at = new Position(x, y, z);

          if (replaced.sets(at) && replaced.content(at).block().equals("minecraft:water")) {
            water++;
          }
        }
      }
    }

    return new Report.Obj(Map.of("water", new Report.Int(water)));
  }
}
