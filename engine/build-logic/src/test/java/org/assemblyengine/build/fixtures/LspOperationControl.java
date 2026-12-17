package org.assemblyengine.build.fixtures;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

/// Enters real packaged operations with absent inputs and an invalid server key.
public final class LspOperationControl {
  private LspOperationControl() {}

  /// Exercises refusing operation paths in an empty disposable site.
  public static void main(String[] args) throws Exception {
    Path site = Path.of(args[0]);
    Class<?> engineType = Class.forName("org.assemblyengine.engine.Engine");
    Class<?> digestType = Class.forName("org.assemblyengine.engine.command.DigestPrefix");
    Class<?> modeType = Class.forName("org.assemblyengine.engine.command.ApplyMode");
    Object engine = engineType.getConstructor(Path.class).newInstance(site);
    Object digest = digestType.getConstructor(String.class).newInstance("0");
    Object mode = modeType.getField("APPLY").get(null);

    require(
        "ApplyOutcome$Refused",
        engineType.getMethod(
            "apply", digestType, String.class, String.class, modeType, Consumer.class),
        engine,
        digest,
        "missing",
        "missing",
        mode,
        (Consumer<Object>) _ -> {});
    requireStopped(
        engineType.getMethod("rollBack", String.class, String.class, String.class),
        engine,
        "r-000000000000",
        "missing",
        "missing");
    requireStopped(
        engineType.getMethod(
            "rollBackStages", String.class, String.class, String.class, Consumer.class),
        engine,
        "r-000000000000",
        "missing",
        "missing",
        (Consumer<Object>) _ -> {});

    Class<?> rollbackerType = Class.forName("org.assemblyengine.engine.apply.Rollbacker");
    Object rollbacker = rollbackerType.getConstructor(Path.class).newInstance(site);
    requireStopped(
        rollbackerType.getMethod(
            "rollBackStages", String.class, String.class, String.class, Consumer.class),
        rollbacker,
        "r-000000000000",
        "missing",
        "missing",
        (Consumer<Object>) _ -> {});

    require(
        "Verification$NotChecked",
        engineType.getMethod("check", String.class, digestType),
        engine,
        "r-000000000000",
        digest);
    var check =
        new FutureTask<>(() -> {
          require(
              "Verification$NotChecked",
              engineType.getMethod("check", String.class, digestType),
              engine,
              "r-000000000000",
              digest);
          return null;
        });
    Thread.ofVirtual().start(check);
    check.get();

    Class<?> serversType = Class.forName("org.assemblyengine.engine.sync.Servers$Server");
    Object server =
        serversType
            .getConstructor(int.class, String.class, boolean.class, List.class)
            .newInstance(1, "\n", false, List.of());
    Class<?> clientType = Class.forName("org.assemblyengine.engine.sync.SyncClient");

    try {
      clientType
          .getMethod("get", serversType, String.class, String.class)
          .invoke(null, server, "/", "");
      throw new IllegalStateException("invalid server key was accepted");
    } catch (InvocationTargetException failure) {
      if (!(failure.getCause() instanceof IllegalArgumentException)) {
        throw failure;
      }
    }
  }

  private static void requireStopped(Method method, Object receiver, Object... arguments)
      throws Exception {
    Object result = method.invoke(receiver, arguments);
    if (!Class.forName("org.assemblyengine.engine.command.RollbackOutcome$Stopped")
        .isInstance(result)) {
      throw new IllegalStateException("rollback did not stop: " + result);
    }
  }

  private static void require(String expected, Method method, Object receiver, Object... arguments)
      throws Exception {
    Object result = method.invoke(receiver, arguments);
    if (!result.getClass().getName().equals("org.assemblyengine.engine.command." + expected)) {
      throw new IllegalStateException("expected " + expected + ", got " + result);
    }
  }
}
