package org.assemblyengine.engine.solve;

import java.util.Collections;
import java.util.Objects;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;

/// An authoring part's data read as a jar by the rules a component's jar is read by before its
/// `component.json`: the classes it holds, or the cause of the first rule it breaks.
public sealed interface PartClasses {
  /// The part reads as a jar. A class rather than a record, since the bytes are arrays that a
  /// record should not hold.
  final class Read implements PartClasses {
    private final SortedMap<String, byte[]> classes;

    /// Copies the bytes of each class, by binary name.
    public Read(SortedMap<String, byte[]> classes) {
      var copied = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
      classes.forEach((name, bytes) -> copied.put(name, bytes.clone()));
      this.classes = copied;
    }

    /// The binary names of the classes, in code point order.
    public SortedSet<String> names() {
      var names = new TreeSet<String>(CodePointOrder.INSTANCE);
      names.addAll(classes.keySet());
      return Collections.unmodifiableSortedSet(names);
    }

    /// The bytes of a class, a copy each time.
    ///
    /// @throws IllegalArgumentException when the part holds no class of that name
    public byte[] bytes(String name) {
      byte[] bytes = classes.get(name);
      if (bytes == null) {
        throw new IllegalArgumentException("the part holds no class " + name);
      }
      return bytes.clone();
    }
  }

  /// The part breaks a rule of a jar.
  ///
  /// @param cause the cause the rule gives, as a component's jar that breaks it gets
  record Refused(Cause cause) implements PartClasses {
    /// Checks the cause.
    public Refused {
      Objects.requireNonNull(cause, "a refused part needs its cause");
    }
  }
}
