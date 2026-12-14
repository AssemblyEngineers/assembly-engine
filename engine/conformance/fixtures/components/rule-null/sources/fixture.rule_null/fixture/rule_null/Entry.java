package fixture.rule_null;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RuleDeclaration;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name beam = new Name("beam");
    registry.elementKind(new ElementKind(beam));
    registry.rule(new RuleDeclaration(beam, null, 1, new Pass()));
  }
}
