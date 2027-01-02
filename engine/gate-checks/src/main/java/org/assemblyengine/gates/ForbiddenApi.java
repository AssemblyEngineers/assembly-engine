package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;
import static com.google.errorprone.matchers.Matchers.constructor;
import static com.google.errorprone.matchers.Matchers.instanceMethod;
import static com.google.errorprone.matchers.Matchers.staticMethod;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.MemberReferenceTreeMatcher;
import com.google.errorprone.bugpatterns.BugChecker.MethodInvocationTreeMatcher;
import com.google.errorprone.bugpatterns.BugChecker.NewClassTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.matchers.Matcher;
import com.google.errorprone.suppliers.Supplier;
import com.google.errorprone.suppliers.Suppliers;
import com.google.errorprone.util.ASTHelpers;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.tools.javac.code.Symbol.MethodSymbol;
import com.sun.tools.javac.code.Type;
import java.util.ArrayList;
import java.util.List;

/// The determinism list as a forbidden-API gate: wall clock, unseeded randomness, hash iteration
/// order, locale-sensitive text, default charsets and `String.compareTo` ordering. Each rule names
/// the item it enforces and the replacement. The clock alone may be read, and only in the methods
/// that [#CLOCK_PLACES] names.
///
/// Hash order is enforced by a proxy: the hash-based collections cannot be constructed, so a
/// `LinkedHashMap`, `TreeMap` or an immutable `Map.of` takes their place. Iteration over `Set.of`
/// and `Map.of` results is not detected.
@BugPattern(
    summary = "This call makes output depend on something outside the declared inputs",
    severity = ERROR)
public final class ForbiddenApi extends BugChecker
    implements MethodInvocationTreeMatcher, NewClassTreeMatcher, MemberReferenceTreeMatcher {
  private record Rule(Matcher<ExpressionTree> matcher, String message) {}

  /// A method without parameters that may read the clock.
  ///
  /// @param type the full name of the class that declares the method
  /// @param reason why the time is needed there, and what it must never reach
  private record ClockPlace(String type, String method, String reason) {
    boolean isMethod(MethodSymbol symbol) {
      return symbol.owner.getQualifiedName().contentEquals(type)
          && symbol.name.contentEquals(method)
          && symbol.params().isEmpty();
    }
  }

  /// The only places that read the clock. Each has a test that the time reaches no plan, receipt,
  /// finding or other result.
  private static final List<ClockPlace> CLOCK_PLACES =
      List.of(
          new ClockPlace(
              "org.assemblyengine.cli.RunLog",
              "systemClock",
              "each line of the log file says when it was written; no command is given the time"),
          new ClockPlace(
              "org.assemblyengine.cli.UpdateNotice",
              "today",
              "the notice of a newer version is due once a day; the command is over by then"));

  private static final String CLOCK_ADVICE = "wall clock: take the time as an input instead";
  private static final String STRING = "java.lang.String";
  private static final String VARARGS = "java.lang.Object[]";
  private static final String CHARSET_ADVICE = "default charset: pass StandardCharsets.UTF_8";
  private static final List<Rule> RULES = rules();

  @Override
  public Description matchMethodInvocation(MethodInvocationTree tree, VisitorState state) {
    return scan(tree, state);
  }

  @Override
  public Description matchNewClass(NewClassTree tree, VisitorState state) {
    return scan(tree, state);
  }

  @Override
  public Description matchMemberReference(MemberReferenceTree tree, VisitorState state) {
    return scan(tree, state);
  }

  private Description scan(ExpressionTree tree, VisitorState state) {
    for (Rule rule : RULES) {
      if (rule.matcher().matches(tree, state)) {
        if (rule.message().equals(CLOCK_ADVICE) && inClockPlace(state)) continue;
        return buildDescription(tree).setMessage(rule.message()).build();
      }
    }
    return Description.NO_MATCH;
  }

  /// Whether the code is directly in one of the clock places. A class inside such a method is
  /// another place.
  private static boolean inClockPlace(VisitorState state) {
    return state.findEnclosing(MethodTree.class, ClassTree.class) instanceof MethodTree method
        && CLOCK_PLACES.stream().anyMatch(place -> place.isMethod(ASTHelpers.getSymbol(method)));
  }

  private static List<Rule> rules() {
    var rules = new ArrayList<Rule>();
    clock(rules);
    randomness(rules);
    hashOrder(rules);
    locale(rules);
    charset(rules);
    ordering(rules);

    return List.copyOf(rules);
  }

  /// Resolves parameter type names, where `T[]` is an array of `T` and primitives are spelled out.
  private static List<Supplier<Type>> parameters(String... names) {
    var types = new ArrayList<Supplier<Type>>();

    for (String name : names) {
      types.add(parameter(name));
    }

    return types;
  }

  private static Supplier<Type> parameter(String name) {
    if (name.endsWith("[]")) {
      return Suppliers.arrayOf(parameter(name.substring(0, name.length() - 2)));
    }
    return switch (name) {
      case "int" -> Suppliers.INT_TYPE;
      case "boolean" -> Suppliers.BOOLEAN_TYPE;
      case "byte" -> Suppliers.BYTE_TYPE;
      default -> Suppliers.typeFromString(name);
    };
  }

  private static void clock(List<Rule> rules) {
    String advice = CLOCK_ADVICE;
    rules.add(
        new Rule(
            staticMethod().onClass("java.lang.System").namedAnyOf("currentTimeMillis", "nanoTime"),
            advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClassAny(
                    "java.time.Instant",
                    "java.time.LocalDate",
                    "java.time.LocalDateTime",
                    "java.time.LocalTime",
                    "java.time.OffsetDateTime",
                    "java.time.OffsetTime",
                    "java.time.ZonedDateTime",
                    "java.time.Year",
                    "java.time.YearMonth",
                    "java.time.MonthDay",
                    "java.time.chrono.HijrahDate",
                    "java.time.chrono.JapaneseDate",
                    "java.time.chrono.MinguoDate",
                    "java.time.chrono.ThaiBuddhistDate")
                .named("now"),
            advice));
    rules.add(
        new Rule(
            instanceMethod().onDescendantOf("java.time.chrono.Chronology").named("dateNow"),
            advice));
    rules.add(
        new Rule(
            staticMethod()
                .onDescendantOf("java.time.Clock")
                .namedAnyOf(
                    "systemUTC",
                    "systemDefaultZone",
                    "system",
                    "tickMillis",
                    "tickSeconds",
                    "tickMinutes"),
            advice));
    rules.add(new Rule(staticMethod().onClass("java.time.InstantSource").named("system"), advice));
    rules.add(new Rule(constructor().forClass("java.util.Date").withNoParameters(), advice));
    rules.add(new Rule(staticMethod().onClass("java.util.Calendar").named("getInstance"), advice));
  }

  private static void randomness(List<Rule> rules) {
    String advice = "unseeded randomness: derive the seed from the design";
    rules.add(new Rule(constructor().forClass("java.util.Random").withNoParameters(), advice));
    rules.add(
        new Rule(constructor().forClass("java.util.SplittableRandom").withNoParameters(), advice));
    rules.add(new Rule(constructor().forClass("java.security.SecureRandom"), advice));
    rules.add(new Rule(staticMethod().onClass("java.lang.Math").named("random"), advice));
    rules.add(new Rule(staticMethod().onClass("java.util.concurrent.ThreadLocalRandom"), advice));
    rules.add(new Rule(staticMethod().onClass("java.util.UUID").named("randomUUID"), advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass("java.util.Collections")
                .named("shuffle")
                .withParametersOfType(parameters("java.util.List")),
            advice));
  }

  private static void hashOrder(List<Rule> rules) {
    String advice = "hash iteration order: use LinkedHashMap, LinkedHashSet, TreeMap or TreeSet";
    for (String type :
        List.of(
            "java.util.HashMap",
            "java.util.HashSet",
            "java.util.Hashtable",
            "java.util.IdentityHashMap",
            "java.util.WeakHashMap")) {
      rules.add(new Rule(constructor().forClass(type), advice));
    }
    String fn = "java.util.function.Function";
    String collectors = "java.util.stream.Collectors";
    rules.add(
        new Rule(
            staticMethod().onClass(collectors).namedAnyOf("toSet", "toUnmodifiableSet"), advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass(collectors)
                .named("toMap")
                .withParametersOfType(parameters(fn, fn)),
            advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass(collectors)
                .named("toMap")
                .withParametersOfType(parameters(fn, fn, "java.util.function.BinaryOperator")),
            advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass(collectors)
                .named("groupingBy")
                .withParametersOfType(parameters(fn)),
            advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass(collectors)
                .named("groupingBy")
                .withParametersOfType(parameters(fn, "java.util.stream.Collector")),
            advice));
    rules.add(
        new Rule(
            staticMethod().onClass("java.lang.System").named("identityHashCode"),
            "identity hash code: never persist or compare it"));
  }

  private static void locale(List<Rule> rules) {
    String advice = "default locale: pass Locale.ROOT";
    rules.add(
        new Rule(
            instanceMethod()
                .onExactClass(STRING)
                .namedAnyOf("toLowerCase", "toUpperCase")
                .withNoParameters(),
            advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass(STRING)
                .named("format")
                .withParametersOfType(parameters(STRING, VARARGS)),
            advice));
    rules.add(new Rule(instanceMethod().onExactClass(STRING).named("formatted"), advice));
    rules.add(
        new Rule(
            instanceMethod()
                .onDescendantOf("java.io.PrintStream")
                .named("printf")
                .withParametersOfType(parameters(STRING, VARARGS)),
            advice));
  }

  private static Rule defaultCharset(String type, String... signature) {
    return new Rule(
        constructor().forClass(type).withParametersOfType(parameters(signature)), CHARSET_ADVICE);
  }

  private static void charset(List<Rule> rules) {
    rules.add(defaultCharset("java.io.FileReader", STRING));
    rules.add(defaultCharset("java.io.FileReader", "java.io.File"));
    rules.add(defaultCharset("java.io.FileWriter", STRING));
    rules.add(defaultCharset("java.io.FileWriter", "java.io.File"));
    rules.add(defaultCharset("java.io.FileWriter", STRING, "boolean"));
    rules.add(defaultCharset("java.io.FileWriter", "java.io.File", "boolean"));
    rules.add(defaultCharset("java.io.InputStreamReader", "java.io.InputStream"));
    rules.add(defaultCharset("java.io.OutputStreamWriter", "java.io.OutputStream"));
    rules.add(defaultCharset(STRING, "byte[]"));
    rules.add(defaultCharset(STRING, "byte[]", "int", "int"));
    String advice = CHARSET_ADVICE;
    rules.add(
        new Rule(
            instanceMethod().onExactClass(STRING).named("getBytes").withNoParameters(), advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass("java.nio.file.Files")
                .namedAnyOf("readString", "readAllLines", "lines", "newBufferedReader")
                .withParametersOfType(parameters("java.nio.file.Path")),
            advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass("java.nio.file.Files")
                .named("newBufferedWriter")
                .withParametersOfType(
                    parameters("java.nio.file.Path", "java.nio.file.OpenOption[]")),
            advice));
    rules.add(
        new Rule(
            staticMethod()
                .onClass("java.nio.file.Files")
                .named("writeString")
                .withParametersOfType(
                    parameters(
                        "java.nio.file.Path",
                        "java.lang.CharSequence",
                        "java.nio.file.OpenOption[]")),
            advice));
  }

  private static void ordering(List<Rule> rules) {
    rules.add(
        new Rule(
            instanceMethod().onExactClass(STRING).namedAnyOf("compareTo", "compareToIgnoreCase"),
            "String.compareTo orders by UTF-16 code unit: use the code point comparator in canonical-json"));
  }
}
