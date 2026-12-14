package fixture.settings;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;

/// The rule of `ruled`: it reads the radius and lets the exception of a read the site wrote no
/// block for leave it.
final class Needs implements Rule {
  @Override
  public List<String> check(Element element, WorldView view) {
    element.setting(Entry.RADIUS).integer();
    return List.of();
  }
}
