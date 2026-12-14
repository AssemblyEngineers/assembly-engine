package org.assemblyengine.build.fixtures;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/// A forbidden engine entry point. Every overload is observed, with its actual thread kind.
record LspObservedOperation(String type, String method) {
  private static final List<LspObservedOperation> TARGETS =
      List.of(
          new LspObservedOperation("org.assemblyengine.engine.Engine", "apply"),
          new LspObservedOperation("org.assemblyengine.engine.Engine", "rollBack"),
          new LspObservedOperation("org.assemblyengine.engine.Engine", "rollBackStages"),
          new LspObservedOperation("org.assemblyengine.engine.Engine", "check"),
          new LspObservedOperation("org.assemblyengine.engine.apply.Applier", "apply"),
          new LspObservedOperation("org.assemblyengine.engine.apply.Rollbacker", "rollBack"),
          new LspObservedOperation("org.assemblyengine.engine.apply.Rollbacker", "rollBackStages"),
          new LspObservedOperation("org.assemblyengine.engine.apply.Verifier", "verify"),
          new LspObservedOperation("org.assemblyengine.engine.store.SyncClient", "send"));
  private static final List<String> TARGET_TYPES =
      TARGETS.stream().map(LspObservedOperation::type).distinct().toList();

  static List<String> targetTypes() {
    return TARGET_TYPES;
  }

  static Set<String> targetNames() {
    return TARGETS.stream()
        .map(LspObservedOperation::qualifiedName)
        .collect(Collectors.toUnmodifiableSet());
  }

  static List<LspObservedOperation> targetsIn(String type) {
    return TARGETS.stream().filter(target -> target.type.equals(type)).toList();
  }

  String qualifiedName() {
    return type + "#" + method;
  }

  String entry(boolean virtualThread) {
    return qualifiedName() + (virtualThread ? "@virtual" : "");
  }
}
