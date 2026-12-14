package fixture.rule_unknown_kind;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RuleDeclaration;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name beam = new Name("beam");
    registry.rule(new RuleDeclaration(beam, new Name("low"), 1, new Pass()));
    registry.elementKind(new ElementKind(beam));
  }
}
