package org.assemblyengine.engine.registry.isolation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;

/// What the classes of one component's jar reach of the Java platform, held to the allow-list so
/// that code a component runs cannot read a clock, the environment or a file, and held against the
/// ways to a value that differs between runs that this scan can see. Unreadable entries prevent the
/// scan; otherwise it keeps the first example of each broken rule without listing every refused
/// reference.
public final class Reach {
  private static final List<Cause> RULES =
      List.of(
          Cause.UNLISTED_CLASS,
          Cause.UNLISTED_SUPERTYPE,
          Cause.UNLISTED_MEMBER,
          Cause.RUN_DEPENDENT);

  // The identity hash and its text, which differ between runs.
  private static final Set<String> IDENTITY_MEMBERS =
      Set.of("hashCode:()I", "toString:()Ljava/lang/String;");

  // The hash maps of the allow-list call hashCode and equals in an order that differs between
  // runs, and toString is what a map's text calls on each key. The collector runs finalize at a
  // time that differs between runs.
  private static final Set<String> OBSERVING_METHODS =
      Set.of(
          "hashCode:()I",
          "equals:(Ljava/lang/Object;)Z",
          "toString:()Ljava/lang/String;",
          "finalize:()V");

  // The one bootstrap method a class may link, which joins strings.
  private static final String STRING_JOIN =
      "java/lang/invoke/StringConcatFactory.makeConcatWithConstants:"
          + "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
          + "Ljava/lang/invoke/MethodType;Ljava/lang/String;[Ljava/lang/Object;)"
          + "Ljava/lang/invoke/CallSite;";

  // A string join converts a parameter of any other type with its `toString`. The repeat is
  // possessive so that a long descriptor cannot overflow the stack.
  static final Pattern JOINS_ONLY_TEXT =
      Pattern.compile("\\((?:[BCDFIJSZ]|Ljava/lang/String;)*+\\).*");

  private final Map<String, Boolean> found = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<Cause, String> examples = new EnumMap<>(Cause.class);

  private Reach() {}

  /// The first broken class rule and the examples to show in the component finding.
  public record Refusal(Cause cause, String examples) {}

  /// Checks the whole jar before choosing which class rules to report.
  ///
  /// @param classes class bytes by binary name from the jar entry, in code point order
  public static Optional<Refusal> check(SortedMap<String, byte[]> classes) {
    var read = new ArrayList<ClassFile>(classes.size());
    for (var entry : classes.entrySet()) {
      switch (ClassFile.read(entry.getValue())) {
        case Reading.Refused<ClassFile> refused -> {
          Cause cause = refused.refusal().cause();
          return Optional.of(new Refusal(cause, example(cause, entry.getKey(), "")));
        }
        case Reading.Accepted<ClassFile> accepted -> read.add(accepted.value());
      }
    }

    // The same ordered map identifies each parsed file even when its declared name differs.
    var scan = new Reach();
    int index = 0;
    for (String entry : classes.keySet()) {
      scan.inspect(entry, read.get(index++));
    }
    return scan.refusal();
  }

  /// Records examples only until each rule has a witness, since the jar entries are ordered.
  private void inspect(String entry, ClassFile file) {
    if (!examples.containsKey(Cause.UNLISTED_CLASS)) {
      file.classes().stream()
          .filter(name -> platform(name) && !Api.ALLOWED.containsKey(name))
          .findFirst()
          .ifPresent(name -> record(Cause.UNLISTED_CLASS, entry, name));
    }
    if (!examples.containsKey(Cause.UNLISTED_SUPERTYPE)) {
      file.supertypes().stream()
          .filter(name -> platform(name) && !(Api.ALLOWED.get(name) instanceof Api.Every))
          .findFirst()
          .ifPresent(name -> record(Cause.UNLISTED_SUPERTYPE, entry, name));
    }

    if (!examples.containsKey(Cause.UNLISTED_MEMBER)) {
      firstRefusedMember(file.members())
          .ifPresent(member -> record(Cause.UNLISTED_MEMBER, entry, member));
    }
    if (!examples.containsKey(Cause.RUN_DEPENDENT) && reachesRunDependentValue(file)) {
      record(Cause.RUN_DEPENDENT, entry, "");
    }
  }

  /// Finds the first refused owner and member independently of constant pool order.
  private Optional<String> firstRefusedMember(List<ClassFile.Member> members) {
    String owner = "";
    String nameAndDescriptor = "";
    for (ClassFile.Member member : members) {
      int order = CodePointOrder.INSTANCE.compare(member.owner(), owner);
      if ((!owner.isEmpty() && order > 0) || !platform(member.owner())) {
        continue;
      }

      String text = member.text();
      if (!allowed(member.owner(), text)
          && (owner.isEmpty()
              || order < 0
              || CodePointOrder.INSTANCE.compare(text, nameAndDescriptor) < 0)) {
        owner = member.owner();
        nameAndDescriptor = text;
      }
    }
    return owner.isEmpty() ? Optional.empty() : Optional.of(owner + "." + nameAndDescriptor);
  }

  /// Whether the allow-list gives a member, by its name and descriptor.
  private static boolean allowed(String owner, String member) {
    return switch (Api.ALLOWED.get(owner)) {
      case Api.Every every -> !every.except().contains(member);
      case Api.Listed listed -> listed.members().contains(member);
      case null -> false;
    };
  }

  private void record(Cause cause, String entry, String reference) {
    examples.put(cause, example(cause, entry, reference));
  }

  /// Keeps rule precedence independent of the order in which the examples were found.
  private Optional<Refusal> refusal() {
    if (examples.isEmpty()) {
      return Optional.empty();
    }

    Cause first = RULES.stream().filter(examples::containsKey).findFirst().orElseThrow();
    var text = new StringJoiner("; ");
    for (Cause rule : RULES) {
      String example = examples.get(rule);
      if (example != null) {
        text.add(example);
      }
    }
    return Optional.of(new Refusal(first, text.toString()));
  }

  private static String example(Cause cause, String entry, String reference) {
    String source = cause.text() + " in " + quoted(entry);
    return reference.isEmpty() ? source : source + ": " + quoted(reference);
  }

  /// Keeps names from class files on one diagnostic line without terminal controls.
  private static String quoted(String value) {
    var text = new StringBuilder("\"");
    for (int offset = 0; offset < value.length(); ) {
      int point = value.codePointAt(offset);
      offset += Character.charCount(point);
      if (point == '"' || point == '\\') {
        text.append('\\').appendCodePoint(point);
        continue;
      }

      switch (Character.getType(point)) {
        case Character.CONTROL,
            Character.FORMAT,
            Character.SURROGATE,
            Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR ->
            text.append("\\x{").append(Integer.toHexString(point)).append('}');
        default -> text.appendCodePoint(point);
      }
    }
    return text.append('"').toString();
  }

  /// Whether a class could reach a value that differs between runs by one of the ways this refuses.
  /// Which method a call ends in is decided when it runs, so this goes by name and descriptor,
  /// whatever class an entry names.
  private static boolean reachesRunDependentValue(ClassFile file) {
    ClassFile.Unnamed unnamed = file.unnamed();
    boolean calls =
        file.members().stream().anyMatch(member -> IDENTITY_MEMBERS.contains(member.text()))
            || !Collections.disjoint(unnamed.arrayMembers(), IDENTITY_MEMBERS);

    boolean observes = !Collections.disjoint(unnamed.methods(), OBSERVING_METHODS);

    // An error that ends the plan can differ between runs, such as the depth a stack reaches, so
    // no handler may take one.
    boolean catchesErrors = unnamed.caught().contains(ClassFile.THROWABLE);

    boolean linksOtherThanAJoin =
        !unnamed.handles().stream().allMatch(STRING_JOIN::equals)
            || !unnamed.callSites().stream().allMatch(JOINS_ONLY_TEXT.asMatchPredicate());
    return calls || observes || catchesErrors || linksOtherThanAJoin;
  }

  /// Whether the platform class loader finds a class, which loads it without initializing it.
  private boolean platform(String name) {
    return found.computeIfAbsent(name, unfound -> platformClass(unfound).isPresent());
  }

  /// The class of a binary name that the platform class loader finds, if it finds one.
  static Optional<Class<?>> platformClass(String name) {
    try {
      Class<?> found = Class.forName(name, false, ClassLoader.getPlatformClassLoader());
      ClassLoader defining = found.getClassLoader();
      return defining == null || ClassLoader.getPlatformClassLoader().equals(defining)
          ? Optional.of(found)
          : Optional.empty();
    } catch (ClassNotFoundException _) {
      // A class the platform does not hold is one a component's code cannot reach through it.
      return Optional.empty();
    }
  }
}
