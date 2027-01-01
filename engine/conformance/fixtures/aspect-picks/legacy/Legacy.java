import java.util.List;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// The binary links the four-argument constructor and every record accessor.
public final class Legacy implements Tool {
  private final Session session;

  public Legacy(Session session) {
    this.session = session;
  }

  @Override
  public Session begin(Element element) {
    return scratch(new Name("drum"), element.name());
  }

  @Override
  public Session scratch(Name kind, Name element) {
    Pick p = new Pick(element, List.of(kind), 1, 2);
    if (!p.name().equals(element)
        || !p.kinds().equals(List.of(kind))
        || p.min() != 1
        || p.max() != 2) {
      throw new AssertionError(p);
    }
    if (!p.equals(new Pick(element, List.of(kind), 1, 2))
        || p.hashCode() != 1959281280
        || !p.toString()
            .equals("Pick[name=Name[text=one], kinds=[Name[text=drum]], min=1, max=2]")) {
      throw new AssertionError(p);
    }
    return session;
  }
}
