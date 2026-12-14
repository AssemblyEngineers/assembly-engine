package fixture.rules_declared;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RuleDeclaration;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name beam = new Name("beam");
    Name arch = new Name("arch");
    Name low = new Name("low");
    registry.elementKind(new ElementKind(beam));
    registry.elementKind(new ElementKind(arch));
    registry.rule(new RuleDeclaration(beam, low, 1, new Pass()));
    registry.rule(new RuleDeclaration(beam, new Name("high"), 16, new Pass()));
    registry.rule(new RuleDeclaration(arch, low, 8, new Pass()));
  }
}
