package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/// Pins how the worker calls a part: with the part's context class loader, one call at a time, and
/// with what the call gave or threw as a value.
class CallsTest {
  private static final ClassLoader PART = new URLClassLoader(new URL[0]);

  @Test
  void aCallRunsWithThePartsContextClassLoaderAndRestoresTheOneBefore() {
    ClassLoader before = Thread.currentThread().getContextClassLoader();
    var during = new AtomicReference<ClassLoader>();

    new Calls()
        .call(
            PART,
            () -> {
              during.set(Thread.currentThread().getContextClassLoader());
              return 1;
            });

    assertSame(PART, during.get());
    assertSame(before, Thread.currentThread().getContextClassLoader());
  }

  @Test
  void theContextClassLoaderIsRestoredAfterACallThatThrows() {
    ClassLoader before = Thread.currentThread().getContextClassLoader();

    new Calls()
        .call(
            PART,
            () -> {
              throw new IllegalStateException("x");
            });

    assertSame(before, Thread.currentThread().getContextClassLoader());
  }

  @Test
  void whatACallGaveOrThrewIsAValue() {
    var calls = new Calls();

    assertEquals(new Calls.Called.Gave<>("a"), calls.call(PART, () -> "a"));
    assertInstanceOf(Calls.Called.GaveNull.class, calls.call(PART, () -> null));
    var error = new StackOverflowError("deep");
    assertSame(
        error,
        ((Calls.Called.Threw<Object>)
                calls.call(
                    PART,
                    () -> {
                      throw error;
                    }))
            .thrown());
    var checked = new IOException("undeclared");
    assertSame(
        checked,
        ((Calls.Called.Threw<Object>)
                calls.call(
                    PART,
                    () -> {
                      throw checked;
                    }))
            .thrown());
  }

  @Test
  void aCallIntoAPartWhileAnotherRunsIsRefusedAndTheFirstEndsWell() {
    var calls = new Calls();
    var inner = new AtomicReference<RuntimeException>();

    Calls.Called<String> outer =
        calls.call(
            PART,
            () -> {
              try {
                calls.call(PART, () -> "inner");
              } catch (IllegalStateException refused) {
                inner.set(refused);
              }
              return "outer";
            });

    assertInstanceOf(IllegalStateException.class, inner.get());
    assertEquals(new Calls.Called.Gave<>("outer"), outer);
    assertEquals(new Calls.Called.Gave<>("again"), calls.call(PART, () -> "again"));
  }

  @Test
  void aCallAfterOneThatThrewIsTaken() {
    var calls = new Calls();
    calls.call(
        PART,
        () -> {
          throw new IllegalStateException("x");
        });

    assertEquals(new Calls.Called.Gave<>(2), calls.call(PART, () -> 2));
  }
}
