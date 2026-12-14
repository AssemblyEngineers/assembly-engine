package fixture.reported;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import java.util.Map;

/// The report contributor of the component, which the load refuses before it plans anything.
final class Empty implements ReportContributor {
  @Override
  public Report contribute(Element element, Facet planned) {
    return new Report.Obj(Map.of());
  }
}
