package fixture.rule_unknown_kind;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;

final class Pass implements Rule {
  @Override
  public List<String> check(Element element, WorldView view) {
    return List.of();
  }
}
