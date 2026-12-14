package fixture.settings;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;

/// The rule of `route`: a radius over 12 is too wide.
final class Wide implements Rule {
  @Override
  public List<String> check(Element element, WorldView view) {
    if (element.setting(Entry.RADIUS).integer() > 12) {
      return List.of("the radius is too wide");
    }

    return List.of();
  }
}
