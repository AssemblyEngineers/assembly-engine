package fixture.stable;

import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// What the rules against a run-dependent value leave a component: methods of the two names with
/// another descriptor, `Object.equals`, a hash map whose keys run no code of its own, and a string
/// join of a string and an integer and one of a value of each primitive type. It compares a thrown
/// class with the class literals of what the API throws, inside a handler of `Exception`.
public final class Entry implements Component {
  private static final Class<?> IAE = IllegalArgumentException.class;
  private static final Class<?> NPE = NullPointerException.class;

  @Override
  public void register(Registry registry) {
    Entry other = new Entry();
    Object sameMap = Map.of("a", "b", "c", "d");
    String equal = sameMap.equals(Map.of("c", "d", "a", "b")) ? "equal" : "unequal";
    String overload = other.equals(this) ? "overload" : "plain";
    String text = other.toString(1) + other.hashCode(2);

    Object self = this;
    String same = self.equals(other) ? "same" : "other";

    registry.elementKind(
        new ElementKind(new Name(equal + "_" + overload + "_" + text + "_" + same)));
    registry.elementKind(new ElementKind(new Name("iae_" + thrown("not a name", IAE))));
    registry.elementKind(new ElementKind(new Name("npe_" + thrown(null, NPE))));
    registry.elementKind(new ElementKind(new Name("primitives_" + joined())));
  }

  // Whether a string join of a value of each primitive type gives the text of each in turn.
  private static String joined() {
    byte b = 1;
    char c = 'c';
    double d = 2;
    float f = 3;
    int i = 4;
    long l = 5;
    short s = 6;
    boolean z = true;
    Object joined = "" + b + c + d + f + i + l + s + z;
    return joined.equals("1c2.03.0456true") ? "joined" : "other";
  }

  // Whether a `Name` throws exactly a class for a text.
  private static String thrown(String text, Class<?> expected) {
    try {
      new Name(text);
      return "nothing";
    } catch (Exception caught) {
      Object type = ((Object) caught).getClass();
      return type == expected ? "expected" : "other";
    }
  }

  public boolean equals(Entry other) {
    return other != null;
  }

  public int hashCode(int seed) {
    return seed;
  }

  public String toString(int seed) {
    return "text" + seed;
  }
}
