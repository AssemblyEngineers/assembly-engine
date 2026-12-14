package fixture.reported;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ReportDeclaration;

/// Declares a report contributor for a kind it never registers, and two contributors of one name
/// for two kinds it does.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name beam = new Name("beam");
    Name arch = new Name("arch");
    Name bom = new Name("bom");
    registry.elementKind(new ElementKind(beam));
    registry.elementKind(new ElementKind(arch));
    registry.report(new ReportDeclaration(new Name("ghost"), new Name("look"), new Empty()));
    registry.report(new ReportDeclaration(beam, bom, new Empty()));
    registry.report(new ReportDeclaration(arch, bom, new Empty()));
  }
}
