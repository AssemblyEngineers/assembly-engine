package fixture.settings;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;

/// The contributor of `reported`: it reads the radius and lets the exception of a read the site
/// wrote no block for leave it.
final class Wanted implements ReportContributor {
  @Override
  public Report contribute(Element element, Facet planned) {
    element.setting(Entry.RADIUS).integer();
    return Report.Bool.TRUE;
  }
}
