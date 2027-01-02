package org.assemblyengine.engine.registry.isolation;

import static org.assemblyengine.engine.registry.isolation.ClassPool.FIELDREF;
import static org.assemblyengine.engine.registry.isolation.ClassPool.INTERFACE_METHODREF;
import static org.assemblyengine.engine.registry.isolation.ClassPool.METHODREF;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.junit.jupiter.api.Test;

/// What a component's classes reach of the platform, held to the allow-list, with one example per
/// broken rule and the first broken rule as the cause.
class ReachTest {
  private static final String CONCAT =
      "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
          + "Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;";
  private static final String GET_CLASS = "()Ljava/lang/Class;";
  private static final String LOADER = "()Ljava/lang/ClassLoader;";

  // The clock, the environment and files are reached through classes the list omits.
  @Test
  void aClassOfTheClockTheEnvironmentOrFilesIsRefused() {
    for (Consumer<ClassPool> names :
        List.<Consumer<ClassPool>>of(
            p -> p.ref(METHODREF, "java/lang/System", "currentTimeMillis", "()J"),
            p -> p.ref(METHODREF, "java/lang/System", "nanoTime", "()J"),
            p ->
                p.ref(
                    METHODREF,
                    "java/lang/System",
                    "getenv",
                    "(Ljava/lang/String;)Ljava/lang/String;"),
            p -> p.ref(METHODREF, "java/time/Instant", "now", "()Ljava/time/Instant;"),
            p -> p.classEntry("java/io/File"),
            p -> p.classEntry("[[Ljava/io/File;"),
            p ->
                p.ref(
                    INTERFACE_METHODREF,
                    "java/nio/file/Path",
                    "of",
                    "(Ljava/lang/String;[Ljava/lang/String;)Ljava/nio/file/Path;"))) {
      assertEquals(Optional.of(Cause.UNLISTED_CLASS), cause(object(names)));
    }
  }

  // What a class needs to join strings, throw and compare the class of an object, the classes the
  // list gives no member of, an array of a primitive type, and a class the platform does not hold.
  @Test
  void whatTheListGivesIsAccepted() {
    byte[] allowed =
        object(p -> {
          p.ref(METHODREF, "java/lang/Object", "equals", "(Ljava/lang/Object;)Z");
          p.handle(
              p.member(
                  METHODREF,
                  "java/lang/invoke/StringConcatFactory",
                  "makeConcatWithConstants",
                  CONCAT));
          p.callSite("(BCDFIJSZLjava/lang/String;)Ljava/lang/String;");
          p.callSite("()Ljava/lang/String;");
          p.classEntry("java/lang/IllegalArgumentException");
          p.classEntry("java/lang/NullPointerException");
          p.classEntry("java/lang/invoke/MethodHandles");
          p.classEntry("java/lang/invoke/MethodHandles$Lookup");
          p.ref(METHODREF, "java/lang/IllegalStateException", "<init>", "(Ljava/lang/String;)V");
          p.ref(METHODREF, "java/lang/Object", "getClass", GET_CLASS);
          p.ref(
              INTERFACE_METHODREF,
              "org/assemblyengine/extension/api/Registry",
              "getClass",
              GET_CLASS);
          p.classEntry("java/lang/Class");
          p.classEntry("java/lang/ClassLoader");
          p.classEntry("java/lang/ClassNotFoundException");
          p.classEntry("[[I");
          p.ref(METHODREF, "[I", "clone", "()Ljava/lang/Object;");
          p.ref(METHODREF, "fixture/Clock", "now", "()J");
          p.ref(
              INTERFACE_METHODREF,
              "org/assemblyengine/extension/api/Registry",
              "elementKind",
              "(Lorg/assemblyengine/extension/api/ElementKind;)V");
        });

    assertEquals(Optional.empty(), cause(allowed));
  }

  @Test
  void anOfferLookupCanCheckPresenceAndReadTheValueWithoutCallbacks() {
    byte[] lookup =
        object(p -> {
          p.ref(METHODREF, "java/util/Optional", "isPresent", "()Z");
          p.ref(
              METHODREF, "java/util/Optional", "orElse", "(Ljava/lang/Object;)Ljava/lang/Object;");
        });
    assertEquals(Optional.empty(), cause(lookup));
    byte[] callback =
        object(p ->
            p.ref(
                METHODREF, "java/util/Optional", "ifPresent", "(Ljava/util/function/Consumer;)V"));
    assertEquals(Optional.of(Cause.UNLISTED_MEMBER), cause(callback));
  }

  // `Object` gives neither its identity hash nor its text, though a class may still extend it.
  @Test
  void theIdentityMembersOfObjectAreNotGiven() {
    for (Consumer<ClassPool> names :
        List.<Consumer<ClassPool>>of(
            p -> p.ref(METHODREF, "java/lang/Object", "hashCode", "()I"),
            p -> p.ref(METHODREF, "java/lang/Object", "toString", "()Ljava/lang/String;"))) {
      assertEquals(Optional.of(Cause.UNLISTED_MEMBER), cause(object(names)));
    }
  }

  // The class an entry names does not decide what a call ends in, so the name and descriptor do:
  // an enum of the API, a record of the API, a component's own class and an array.
  @Test
  void aCallOfAnIdentityMemberOnAnyOtherClassIsRunDependent() {
    for (String owner :
        List.of(
            "org/assemblyengine/extension/api/space/Side",
            "org/assemblyengine/extension/api/Role",
            "fixture/Own",
            "[I",
            "[Lfixture/Own;")) {
      for (int tag : List.of(METHODREF, INTERFACE_METHODREF)) {
        byte[] hash = object(p -> p.ref(tag, owner, "hashCode", "()I"));
        byte[] text = object(p -> p.ref(tag, owner, "toString", "()Ljava/lang/String;"));

        assertEquals(Optional.of(Cause.RUN_DEPENDENT), cause(hash), owner);
        assertEquals(Optional.of(Cause.RUN_DEPENDENT), cause(text), owner);
      }
    }
  }

  // Only the name and the descriptor together are the identity member.
  @Test
  void aMemberOfTheNameWithAnotherDescriptorIsNotAnIdentityMember() {
    byte[] others =
        object(p -> {
          p.ref(METHODREF, "fixture/Own", "hashCode", "(I)I");
          p.ref(METHODREF, "fixture/Own", "hashCode", "()J");
          p.ref(METHODREF, "fixture/Own", "toString", "(I)Ljava/lang/String;");
          p.ref(METHODREF, "fixture/Own", "toString", "()Ljava/lang/Object;");
          p.ref(METHODREF, "[I", "clone", "()Ljava/lang/Object;");
          p.ref(METHODREF, "fixture/Own", "text", "()Ljava/lang/String;");
          p.method("hashCode", "(I)I");
          p.method("equals", "(Lfixture/Own;)Z");
          p.method("toString", "(I)Ljava/lang/String;");
          p.method("finalize", "(I)V");
        });

    assertEquals(Optional.empty(), cause(others));
  }

  // A class that declares `hashCode`, `equals` or `toString` would see the calls of a hash map or
  // of its text as its own code, in an order that differs between runs, without naming any member.
  // A class that declares `finalize` sees the collector run it at a time that differs between runs.
  @Test
  void aClassThatDeclaresAMethodTheRuntimeCallsIsRunDependent() {
    for (Consumer<ClassPool> declares :
        List.<Consumer<ClassPool>>of(
            p -> p.method("hashCode", "()I"),
            p -> p.method("equals", "(Ljava/lang/Object;)Z"),
            p -> p.method("toString", "()Ljava/lang/String;"),
            p -> p.method("finalize", "()V"))) {
      assertEquals(Optional.of(Cause.RUN_DEPENDENT), cause(object(declares)));
    }
  }

  // A handler of `Throwable`, or one with no catch type, takes the error that ends a plan when a
  // stack or a heap runs out, and the depth or size it ran out at differs between runs.
  @Test
  void aHandlerOfEveryThrowableIsRunDependent() {
    byte[] throwable =
        object(p -> p.methodCatching("run", "()V", p.classEntry("java/lang/Throwable")));
    byte[] everything = object(p -> p.methodCatching("run", "()V", 0));
    byte[] among =
        object(p -> p.methodCatching("run", "()V", p.classEntry("java/lang/Exception"), 0));

    assertEquals(Optional.of(Cause.RUN_DEPENDENT), cause(throwable));
    assertEquals(Optional.of(Cause.RUN_DEPENDENT), cause(everything));
    assertEquals(Optional.of(Cause.RUN_DEPENDENT), cause(among));
  }

  // A handler of a class of the list that no stack or heap error is an instance of is accepted, as
  // is code with no handler.
  @Test
  void aHandlerOfAnotherListedClassIsAccepted() {
    byte[] exceptions =
        object(p ->
            p.methodCatching(
                "run",
                "()V",
                p.classEntry("java/lang/Exception"),
                p.classEntry("java/lang/IllegalStateException"),
                p.classEntry("java/lang/AssertionError")));
    byte[] none = object(p -> p.methodCatching("run", "()V"));

    assertEquals(Optional.empty(), cause(exceptions));
    assertEquals(Optional.empty(), cause(none));
  }

  // The classes of the errors a stack or a heap that runs out throws, and their superclasses
  // `Error` and `VirtualMachineError`, are not on the list, so a handler of one names a class the
  // list does not give.
  @Test
  void aHandlerOfAnErrorTheListDoesNotGiveIsAnUnlistedClass() {
    for (String error :
        List.of(
            "java/lang/Error",
            "java/lang/VirtualMachineError",
            "java/lang/StackOverflowError",
            "java/lang/OutOfMemoryError")) {
      byte[] bytes = object(p -> p.methodCatching("run", "()V", p.classEntry(error)));

      assertEquals(Optional.of(Cause.UNLISTED_CLASS), cause(bytes), error);
    }
  }

  // A handler's catch type is the index of a `Class` entry, or 0.
  @Test
  void aHandlerWhoseCatchTypeIsNotAClassEntryIsNotAClass() {
    byte[] bytes = object(p -> p.methodCatching("run", "()V", p.utf8("java/lang/Throwable")));

    assertEquals(Optional.of(Cause.NOT_A_CLASS), cause(bytes));
  }

  // A string join converts a parameter of any type but a primitive type and `String` with its
  // `toString`, which no entry of the class then names.
  @Test
  void aCallSiteWithAnObjectParameterIsRunDependent() {
    for (String descriptor :
        List.of(
            "(Ljava/lang/Object;)Ljava/lang/String;",
            "(Lfixture/Own;)Ljava/lang/String;",
            "([I)Ljava/lang/String;",
            "([Ljava/lang/String;)Ljava/lang/String;",
            "(ILjava/lang/String;Ljava/lang/Object;)Ljava/lang/String;")) {
      byte[] bytes = object(p -> p.callSite(descriptor));

      assertEquals(Optional.of(Cause.RUN_DEPENDENT), cause(bytes), descriptor);
    }
  }

  // A bootstrap method of a class's own could give a string join an object as a constant, which a
  // call site of no parameter hides, so a method handle refers only to the string join.
  @Test
  void aMethodHandleOfAnotherMemberIsRunDependent() {
    for (Consumer<ClassPool> names :
        List.<Consumer<ClassPool>>of(
            p -> p.handle(p.member(METHODREF, "fixture/Own", "boot", CONCAT)),
            p ->
                p.handle(
                    p.member(METHODREF, "java/lang/Object", "equals", "(Ljava/lang/Object;)Z")),
            p ->
                p.handle(
                    p.member(
                        METHODREF,
                        "[Ljava/lang/invoke/StringConcatFactory;",
                        "makeConcatWithConstants",
                        CONCAT)))) {
      assertEquals(Optional.of(Cause.RUN_DEPENDENT), cause(object(names)));
    }
  }

  // Every rule that reads a name and descriptor comes before this one, so the same call gives the
  // cause of the rule its class is under.
  @Test
  void aRunDependentValueComesAfterTheOtherRules() {
    byte[] hash = object(p -> p.ref(METHODREF, "fixture/Own", "hashCode", "()I"));
    byte[] member = object(p -> p.ref(METHODREF, "java/lang/ClassLoader", "getParent", LOADER));
    byte[] unlisted = object(p -> p.classEntry("java/io/File"));

    assertEquals(Optional.of(Cause.UNLISTED_MEMBER), cause(hash, member));
    assertEquals(Optional.of(Cause.UNLISTED_CLASS), cause(hash, unlisted));
    assertEquals(Optional.of(Cause.NOT_A_CLASS), cause(hash, new byte[0]));
  }

  // Only `java.lang.Object` of the platform may be extended.
  @Test
  void aSupertypeOfThePlatformOtherThanObjectIsRefused() {
    var pool = new ClassPool();
    int exception = pool.classEntry("java/lang/Exception");
    pool.ref(METHODREF, "java/lang/Exception", "<init>", "(Ljava/lang/String;)V");
    var loader = new ClassPool();
    loader.classEntry("java/lang/Object");
    int classLoader = loader.classEntry("java/lang/ClassLoader");
    var outside = new ClassPool();
    int thing = outside.classEntry("fixture/Thing");

    assertEquals(Optional.of(Cause.UNLISTED_SUPERTYPE), cause(pool.build(exception)));
    assertEquals(Optional.of(Cause.UNLISTED_SUPERTYPE), cause(loader.build(classLoader)));
    assertEquals(Optional.empty(), cause(outside.build(thing)));
  }

  // A member of a class of the list that the list does not give, by name and descriptor.
  @Test
  void aMemberTheListDoesNotGiveIsRefused() {
    for (Consumer<ClassPool> names :
        List.<Consumer<ClassPool>>of(
            p ->
                p.ref(
                    METHODREF,
                    "java/lang/ClassLoader",
                    "getSystemClassLoader",
                    "()Ljava/lang/ClassLoader;"),
            p ->
                p.ref(
                    METHODREF,
                    "java/lang/Class",
                    "forName",
                    "(Ljava/lang/String;)Ljava/lang/Class;"),
            p -> p.ref(METHODREF, "java/lang/Exception", "<init>", "()V"),
            p ->
                p.ref(
                    FIELDREF,
                    "java/lang/String",
                    "CASE_INSENSITIVE_ORDER",
                    "Ljava/util/Comparator;"))) {
      assertEquals(Optional.of(Cause.UNLISTED_MEMBER), cause(object(names)));
    }
  }

  // The class of an object the engine hands a component may lead to the engine's class loader, so
  // the list gives no member that gives a class loader or finds a class or a resource through one.
  @Test
  void aMemberThatGivesOrUsesAClassLoaderIsRefused() {
    for (Consumer<ClassPool> names :
        List.<Consumer<ClassPool>>of(
            p -> p.ref(METHODREF, "java/lang/Class", "getClassLoader", LOADER),
            p ->
                p.ref(
                    METHODREF,
                    "java/lang/Class",
                    "forName",
                    "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;"),
            p ->
                p.ref(
                    METHODREF,
                    "java/lang/Class",
                    "getResource",
                    "(Ljava/lang/String;)Ljava/net/URL;"),
            p -> p.ref(METHODREF, "java/lang/ClassLoader", "getPlatformClassLoader", LOADER),
            p ->
                p.ref(
                    METHODREF,
                    "java/lang/ClassLoader",
                    "getResource",
                    "(Ljava/lang/String;)Ljava/net/URL;"))) {
      assertEquals(Optional.of(Cause.UNLISTED_MEMBER), cause(object(names)));
    }
  }

  // The primary cause follows rule order, not the order of the jar classes that break them.
  @Test
  void theFirstRuleAnyClassBreaksIsTheCause() {
    byte[] member =
        object(p ->
            p.ref(
                METHODREF,
                "java/lang/ClassLoader",
                "getSystemClassLoader",
                "()Ljava/lang/ClassLoader;"));
    var subclass = new ClassPool();
    byte[] supertype = subclass.build(subclass.classEntry("java/lang/Exception"));
    byte[] unlisted = object(p -> p.classEntry("java/io/File"));
    byte[] notAClass = new byte[0];

    assertEquals(Optional.of(Cause.NOT_A_CLASS), cause(unlisted, supertype, member, notAClass));
    assertEquals(Optional.of(Cause.UNLISTED_CLASS), cause(member, supertype, unlisted));
    assertEquals(Optional.of(Cause.UNLISTED_SUPERTYPE), cause(member, supertype));
    assertEquals(Optional.of(Cause.UNLISTED_MEMBER), cause(member));
    assertEquals(Optional.empty(), cause());
  }

  @Test
  void theJarNameComesBeforeThePlatformReferenceWhenChoosingExamples() {
    byte[] first =
        object(p -> {
          p.ref(METHODREF, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
          p.ref(METHODREF, "java/lang/String", "substring", "(II)Ljava/lang/String;");
          p.ref(METHODREF, "java/lang/String", "substring", "(I)Ljava/lang/String;");
          p.classEntry("java/time/Instant");
          p.classEntry("java/io/File");
        });
    byte[] second =
        object(p -> {
          p.ref(METHODREF, "java/lang/String", "charAt", "(I)C");
          p.classEntry("java/io/BufferedInputStream");
        });
    // These suffixes reverse their order under UTF-16 comparison.
    String earlier = "fixture." + Character.toString(0xe000);
    String later = "fixture." + Character.toString(0x10000);
    var entries = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    entries.put(later, second);
    entries.put(earlier, first);

    Reach.Refusal refusal = Reach.check(entries).orElseThrow();

    assertEquals(Cause.UNLISTED_CLASS, refusal.cause());
    assertEquals(
        "unlisted_class in \""
            + earlier
            + "\": \"java.io.File\"; unlisted_member in \""
            + earlier
            + "\": \"java.lang.String.substring:(I)Ljava/lang/String;\"",
        refusal.examples());
  }

  @Test
  void theFirstUnreadableEntryHidesReferenceExamplesAndNamesItSafely() {
    byte[] readable = object(p -> p.ref(METHODREF, "java/lang/String", "charAt", "(I)C"));
    var entries = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    entries.put("fixture.Z", new byte[0]);
    entries.put("fixture.B\n\"\\\033" + Character.toString(0x202e), new byte[0]);
    entries.put("fixture.A", readable);

    Reach.Refusal refusal = Reach.check(entries).orElseThrow();

    assertEquals(Cause.NOT_A_CLASS, refusal.cause());
    assertEquals("not_a_class in \"fixture.B\\x{a}\\\"\\\\\\x{1b}\\x{202e}\"", refusal.examples());
  }

  @Test
  void onlyAClassThePlatformClassLoaderFindsIsFound() {
    assertEquals(Optional.of(String.class), Reach.platformClass("java.lang.String"));
    assertEquals(
        Optional.of(ClassLoader.getPlatformClassLoader()),
        Reach.platformClass("java.sql.Connection").map(Class::getClassLoader));
    assertEquals(
        Optional.empty(),
        Reach.platformClass("org.assemblyengine.engine.registry.isolation.Reach"));
    assertEquals(Optional.empty(), Reach.platformClass("fixture.Thing"));
  }

  private static Optional<Cause> cause(byte[]... classes) {
    var entries = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    for (int i = 0; i < classes.length; i++) {
      entries.put("fixture.Part" + i, classes[i]);
    }
    return Reach.check(entries).map(Reach.Refusal::cause);
  }

  // A class that extends java.lang.Object and holds the entries a test gives it.
  private static byte[] object(Consumer<ClassPool> names) {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    names.accept(pool);
    return pool.build(object);
  }
}
