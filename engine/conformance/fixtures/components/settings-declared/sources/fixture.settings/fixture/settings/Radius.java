package fixture.settings;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;

/// The contributor of `route`: it reports the radius setting.
final class Radius implements ReportContributor {
  @Override
  public Report contribute(Element element, Facet planned) {
    return new Report.Int(element.setting(Entry.RADIUS).integer());
  }
}
