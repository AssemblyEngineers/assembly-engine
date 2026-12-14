package fixture.rule_duplicate;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RuleDeclaration;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name beam = new Name("beam");
    Name low = new Name("low");
    registry.elementKind(new ElementKind(beam));
    registry.rule(new RuleDeclaration(beam, low, 1, new Pass()));
    registry.rule(new RuleDeclaration(beam, low, 2, new Pass()));
    registry.rule(new RuleDeclaration(beam, low, 3, new Pass()));
  }
}
