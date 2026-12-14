package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/// Holds the API to no mutable static state. Every load of the components shares the API's classes,
/// so a static field that changes would carry what one load did into the next.
class StaticStateTest {
  /// A class with a static field that is not final.
  static final class NotFinal {
    static int count;
  }

  /// A class whose static field is final but holds a collection that can change.
  static final class Collecting {
    static final List<String> ITEMS = new ArrayList<>();
  }

  /// A class whose static field is final but holds an array, whose elements can change.
  static final class Arrayed {
    static final int[] CELLS = {1, 2};
  }

  /// A class that declares no field itself and inherits one that can change.
  static class Base {
    int count;
  }

  /// A class with no field of its own, whose parent has one.
  static final class Counter extends Base {}

  /// A class whose static field is final but holds an object that inherits a field.
  static final class Inheriting {
    static final Base COUNT = new Counter();
  }

  /// A class whose static fields all hold a value that never changes.
  static final class Constant {
    static final int NUMBER = 1;
    static final String TEXT = "text";
    static final Pattern PATTERN = Pattern.compile("a");
    static final Runnable NOTHING = () -> {};
  }

  /// An enum, whose constants are static fields that never change though `Enum` declares instance
  /// fields.
  enum Colors {
    RED
  }

  /// A class that keeps its mutable static state in an anonymous class, which the nested classes of
  /// a class do not list.
  static final class Anonymous {
    static int next() {
      return new Object() {
        static int kept;

        int bump() {
          return kept++;
        }
      }.bump();
    }
  }

  @Test
  void noClassOfTheApiKeepsMutableStaticState() throws IOException, ClassNotFoundException {
    List<Class<?>> classes = classesOf(Name.class, "");

    assertTrue(classes.contains(Name.class), "the scan reads the API's own classes");
    assertTrue(classes.size() > 20, "the scan reads the API's classes, not a few");
    assertEquals(List.of(), violations(classes));
  }

  @Test
  void aStaticFieldThatIsNotFinalOrHoldsAChangeableValueIsFound() {
    assertEquals(
        List.of(
            NotFinal.class.getName() + ".count is not final",
            Collecting.class.getName() + ".ITEMS holds a changeable " + ArrayList.class.getName(),
            Arrayed.class.getName() + ".CELLS holds a changeable [I",
            Inheriting.class.getName() + ".COUNT holds a changeable " + Counter.class.getName()),
        violations(List.of(NotFinal.class, Collecting.class, Arrayed.class, Inheriting.class)));
  }

  @Test
  void aFinalStaticFieldOfAnUnchangingValueAndAnEnumConstantAreAccepted() {
    assertEquals(List.of(), violations(List.of(Constant.class, Colors.class)));
  }

  @Test
  void aStaticFieldOfAnAnonymousClassIsFound() throws IOException, ClassNotFoundException {
    List<Class<?>> classes = classesOf(StaticStateTest.class, Anonymous.class.getName());

    assertEquals(List.of(Anonymous.class.getName() + "$1.kept is not final"), violations(classes));
  }

  /// The classes of the compiled class files beside `anchor`'s, whose binary names start with
  /// `prefix`, with the anonymous and local classes a class's nested classes leave out.
  private static List<Class<?>> classesOf(Class<?> anchor, String prefix)
      throws IOException, ClassNotFoundException {
    Path root = classRoot(anchor);
    var classes = new ArrayList<Class<?>>();

    try (Stream<Path> files = Files.walk(root)) {
      for (Path file : files.filter(path -> path.toString().endsWith(".class")).sorted().toList()) {
        String name = root.relativize(file).toString().replace('/', '.');
        name = name.substring(0, name.length() - ".class".length());
        if (name.startsWith(prefix) && !name.endsWith("module-info")) {
          classes.add(Class.forName(name, false, anchor.getClassLoader()));
        }
      }
    }
    return classes;
  }

  /// The directory of class files that holds `anchor`.
  private static Path classRoot(Class<?> anchor) {
    try {
      Path root = Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
      assertTrue(Files.isDirectory(root), "the classes are read from a directory: " + root);
      return root;
    } catch (URISyntaxException e) {
      throw new IllegalStateException(anchor + " has no location", e);
    }
  }

  /// A line for each static field of the classes that is not final, or holds a value that can
  /// change. A string, a compiled pattern, an enum constant and an object that declares no instance
  /// field, nor does any class it extends, such as a lambda that captures nothing, never change.
  private static List<String> violations(List<Class<?>> classes) {
    var found = new ArrayList<String>();
    for (Class<?> type : classes) {
      for (Field field : type.getDeclaredFields()) {
        if (!Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
          continue;
        }

        String name = type.getName() + "." + field.getName();
        if (!Modifier.isFinal(field.getModifiers())) {
          found.add(name + " is not final");
        } else if (!unchanging(field)) {
          found.add(name + " holds a changeable " + valueOf(field).getClass().getName());
        }
      }
    }
    return found;
  }

  private static boolean unchanging(Field field) {
    if (field.getType().isPrimitive() || field.isEnumConstant()) {
      return true;
    }

    Object value = valueOf(field);
    return value instanceof String || value instanceof Pattern || hasNoInstanceField(value);
  }

  /// Whether neither the value's class nor a class it extends declares an instance field, which an
  /// array does not though its elements can change.
  private static boolean hasNoInstanceField(Object value) {
    if (value.getClass().isArray()) {
      return false;
    }

    for (Class<?> type = value.getClass(); type != null; type = type.getSuperclass()) {
      for (Field declared : type.getDeclaredFields()) {
        if (!Modifier.isStatic(declared.getModifiers())) {
          return false;
        }
      }
    }
    return true;
  }

  private static Object valueOf(Field field) {
    try {
      field.setAccessible(true);
      return field.get(null);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(field + " cannot be read", e);
    }
  }
}
