package org.assemblyengine.engine.registry.isolation;

import java.util.Collections;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;

/// The engine's API level, API packages and allow-list, which the component checks of a load hold
/// each component's jar to. A test holds the packages to what the API's module exports, since the
/// engine also runs on the class path, where no module descriptor says what the API exports.
public final class Api {
  /// The major of the API level.
  static final long MAJOR = 0;

  /// The minor of the API level.
  static final long MINOR = 5;

  /// The patch of the API level.
  static final long PATCH = 38;

  /// The packages of the API, which every component's class loader takes from the class loader that
  /// defines the engine's own API, and which no component's jar may hold a class of.
  public static final Set<String> PACKAGES =
      Set.of(
          "org.assemblyengine.extension.api",
          "org.assemblyengine.extension.api.kit",
          "org.assemblyengine.extension.api.lowering",
          "org.assemblyengine.extension.api.read",
          "org.assemblyengine.extension.api.report",
          "org.assemblyengine.extension.api.rule",
          "org.assemblyengine.extension.api.space");

  /// What the allow-list gives of each class of the platform a component's classes may name, by
  /// binary name.
  static final SortedMap<String, Allowed> ALLOWED = allowed();

  /// The member that walks a collection, which a `for` statement over one names.
  private static final String ITERATOR = "iterator:()Ljava/util/Iterator;";

  private Api() {}

  /// What the allow-list gives of one class.
  sealed interface Allowed permits Every, Listed {}

  /// Every member of the class but some, and a component's class may also extend or implement it.
  ///
  /// @param except each member it does not give, as its name, a `:` and its descriptor
  record Every(Set<String> except) implements Allowed {}

  /// The listed members of the class and no other.
  ///
  /// @param members each member, as its name, a `:` and its descriptor
  record Listed(Set<String> members) implements Allowed {}

  /// Whether a component built against a level runs on this one: the same major and minor and a
  /// patch at most this one's.
  public static boolean accepts(long major, long minor, long patch) {
    return accepts(major, minor, patch, PATCH);
  }

  /// Within this API series, a reader can load every patch through its own.
  static boolean accepts(long major, long minor, long patch, long availablePatch) {
    return major == MAJOR && minor == MINOR && patch <= availablePatch;
  }

  /// The package of a binary name: up to its last `.`, or empty for the unnamed package.
  public static String packageOf(String binary) {
    int dot = binary.lastIndexOf('.');
    return dot < 0 ? "" : binary.substring(0, dot);
  }

  /// The allow-list: the classes of the platform a component's classes may name, and the members of
  /// each that they may use.
  private static SortedMap<String, Allowed> allowed() {
    var none = new Listed(Set.of());
    var constructedWithMessage = new Listed(Set.of("<init>:(Ljava/lang/String;)V"));
    var allowed = new TreeMap<String, Allowed>(CodePointOrder.INSTANCE);

    // The identity hash and its text differ between runs, so `Object` gives neither member.
    allowed.put(
        "java.lang.Object", new Every(Set.of("hashCode:()I", "toString:()Ljava/lang/String;")));
    allowed.put(
        "java.lang.String", new Listed(Set.of("equals:(Ljava/lang/Object;)Z", "length:()I")));
    allowed.put("java.lang.Throwable", none);
    allowed.put("java.lang.Exception", constructedWithMessage);
    allowed.put("java.lang.IllegalStateException", constructedWithMessage);

    // What the API throws for an argument it refuses, which a component may catch or compare.
    allowed.put("java.lang.IllegalArgumentException", none);
    allowed.put("java.lang.NullPointerException", none);
    allowed.put("java.lang.AssertionError", new Listed(Set.of("<init>:(Ljava/lang/Object;)V")));
    allowed.put("java.lang.ClassNotFoundException", none);

    // No member of these: `getClass` gives the class of any object, and an object the engine hands
    // a component may have a class whose loader, or whose loader's class, the engine's own class
    // loader defines. A member that gave or used a loader would reach the engine's classes and
    // files through it, whichever components a lock combines.
    allowed.put("java.lang.Class", none);
    allowed.put("java.lang.ClassLoader", none);

    // What the class file of a class that joins strings with `+` names.
    allowed.put("java.lang.invoke.MethodHandles", none);
    allowed.put("java.lang.invoke.MethodHandles$Lookup", none);
    allowed.put(
        "java.lang.invoke.StringConcatFactory",
        new Listed(
            Set.of(
                "makeConcatWithConstants:(Ljava/lang/invoke/MethodHandles$Lookup;"
                    + "Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;"
                    + "[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;")));

    // The arithmetic of a lowerer. Java's floating point is strict, so these give the same value on
    // every machine. `random` is the one member that does not: it draws from a generator the run
    // seeds.
    allowed.put("java.lang.StrictMath", new Every(Set.of("random:()D")));

    // The box of a `long`, which a list or a tree map holds. `Integer` is not given, because how
    // many of its boxes are shared is a setting of the Java runtime that `==` can observe.
    allowed.put(
        "java.lang.Long", new Listed(Set.of("valueOf:(J)Ljava/lang/Long;", "longValue:()J")));

    // What builds the values a lowerer gives and takes.
    allowed.put("java.util.List", new Listed(listMembers()));
    allowed.put("java.util.Map", new Listed(mapMembers()));

    allowed.put(
        "java.util.Map$Entry",
        new Listed(Set.of("getKey:()Ljava/lang/Object;", "getValue:()Ljava/lang/Object;")));

    allowed.put(
        "java.util.Optional",
        new Listed(
            Set.of(
                "empty:()Ljava/util/Optional;",
                "isPresent:()Z",
                "of:(Ljava/lang/Object;)Ljava/util/Optional;",
                "orElse:(Ljava/lang/Object;)Ljava/lang/Object;")));

    // What reads the bytes of a data file, which `Element.dataFile` gives as a read-only buffer.
    // The buffer's other members would move its position or give the array behind it, which a
    // read-only buffer refuses.
    allowed.put("java.nio.ByteBuffer", new Listed(Set.of("get:()B", "get:(I)B", "remaining:()I")));
    ordered(allowed);
    return Collections.unmodifiableSortedMap(allowed);
  }

  /// The members of `List`: the factories, and what reads, extends and walks one.
  private static SortedSet<String> listMembers() {
    SortedSet<String> list = of("java/util/List", 1);
    list.add("of:([Ljava/lang/Object;)Ljava/util/List;");
    list.add("size:()I");
    list.add("get:(I)Ljava/lang/Object;");
    list.add("add:(Ljava/lang/Object;)Z");
    list.add(ITERATOR);
    return list;
  }

  /// The members of `Map`: the factories only, since no member of `Map` walks it.
  private static SortedSet<String> mapMembers() {
    SortedSet<String> map = of("java/util/Map", 2);
    map.add("entry:(Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/Map$Entry;");
    map.add("ofEntries:([Ljava/util/Map$Entry;)Ljava/util/Map;");
    return map;
  }

  /// The collections whose order a lowerer can rely on, and what walks them. Every one iterates in
  /// the order its elements went in, or in the order of its keys, so no run can see another order.
  /// `HashMap` is not here: it iterates in an order its keys' hash codes decide.
  ///
  /// A class file names a member through the type of the receiver, so a list held as a `List` names
  /// `List.add` and the same list held as an `ArrayList` names `ArrayList.add`. The views of a
  /// `TreeMap` come back as a `Set` or a `Collection`, and `Map.entrySet`, `Map.keySet` and
  /// `Map.values` are not given, since a map built by `Map.of` would walk in a salted order.
  private static void ordered(SortedMap<String, Allowed> allowed) {
    walkers(allowed);
    sequences(allowed);
    sortedMap(allowed);
  }

  /// What a `for` statement over a collection names: the iterator and the types that give one.
  private static void walkers(SortedMap<String, Allowed> allowed) {
    allowed.put(
        "java.util.Iterator", new Listed(Set.of("hasNext:()Z", "next:()Ljava/lang/Object;")));

    allowed.put("java.util.Collection", new Listed(Set.of(ITERATOR)));

    allowed.put("java.util.Set", new Listed(Set.of(ITERATOR)));
  }

  /// The collections that walk in the order their elements went in.
  private static void sequences(SortedMap<String, Allowed> allowed) {
    allowed.put(
        "java.util.ArrayList",
        new Listed(
            Set.of(
                "<init>:()V",
                "add:(Ljava/lang/Object;)Z",
                "get:(I)Ljava/lang/Object;",
                "size:()I",
                ITERATOR)));

    allowed.put(
        "java.util.ArrayDeque",
        new Listed(
            Set.of(
                "<init>:()V",
                "addFirst:(Ljava/lang/Object;)V",
                "addLast:(Ljava/lang/Object;)V",
                "pollFirst:()Ljava/lang/Object;",
                "pollLast:()Ljava/lang/Object;",
                "isEmpty:()Z",
                "size:()I",
                ITERATOR)));
  }

  /// The map that walks in the order of its keys, with the views that give it a `Set` or a
  /// `Collection`.
  private static void sortedMap(SortedMap<String, Allowed> allowed) {
    allowed.put(
        "java.util.TreeMap",
        new Listed(
            Set.of(
                "<init>:()V",
                "put:(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                "get:(Ljava/lang/Object;)Ljava/lang/Object;",
                "containsKey:(Ljava/lang/Object;)Z",
                "size:()I",
                "entrySet:()Ljava/util/Set;",
                "keySet:()Ljava/util/Set;",
                "values:()Ljava/util/Collection;")));
  }

  /// The fixed-arity `of` factories of a collection interface, by its internal name: one for each
  /// count of entries from none to ten, where each entry is that many `Object` arguments.
  private static SortedSet<String> of(String collection, int arguments) {
    var factories = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (int entries = 0; entries <= 10; entries++) {
      factories.add(
          "of:(" + "Ljava/lang/Object;".repeat(entries * arguments) + ")L" + collection + ";");
    }
    return factories;
  }
}
