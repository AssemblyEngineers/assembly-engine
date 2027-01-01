package org.assemblyengine.lsp;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.FindingText;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.ComponentCompatibility;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.lsp.LspSession.Success;

/// A saved-input request. A compile may have used a different lock or never reached registration.
final class ComponentRequests {
  static final String METHOD = "ae/components/compatibility";

  private ComponentRequests() {}

  /// Validate the exact lock identity before scheduling any archive reads.
  static CompletableFuture<Reply> start(JsonValue params, Executor worker, Engine engine) {
    if (!(params instanceof JsonObject(var fields))
        || fields.size() != 1
        || !(fields.get("lock") instanceof JsonString(var digits))) {
      return CompletableFuture.completedFuture(EditorRequests.invalid());
    }
    var lock = Fingerprint.parse("sha256:" + digits);
    if (lock.isEmpty()) return CompletableFuture.completedFuture(EditorRequests.invalid());
    var expected = lock.orElseThrow();
    return CompletableFuture.supplyAsync(
        () -> new Success(answer(expected, engine.componentCompatibility(expected))), worker);
  }

  /// Only a verdict can identify the bytes it checked.
  private static JsonObject answer(Fingerprint lock, ComponentCompatibility result) {
    var context = new FindingContext(FindingContext.sources(Map.of()));
    var digest = new JsonString(lock.digits());
    return switch (result) {
      case ComponentCompatibility.Changed _ ->
          new JsonObject(Map.of("state", new JsonString("changed")));
      case ComponentCompatibility.Unavailable unavailable -> {
        var state = new JsonString("unavailable");
        yield unavailable
            .finding()
            .map(finding ->
                new JsonObject(Map.of("state", state, "finding", finding(context, finding, ""))))
            .orElseGet(() -> new JsonObject(Map.of("state", state)));
      }
      case ComponentCompatibility.Refused refused ->
          new JsonObject(
              Map.of(
                  "state", new JsonString("refused"),
                  "lock", digest,
                  "findings",
                      new JsonArray(
                          refused.findings().stream()
                              .<JsonValue>map(problem -> finding(context, problem, ""))
                              .toList())));
      case ComponentCompatibility.Compatible compatible ->
          new JsonObject(
              Map.of(
                  "state", new JsonString("compatible"),
                  "lock", digest,
                  "blocked",
                      new JsonArray(
                          compatible.blocked().stream()
                              .<JsonValue>map(item -> blocked(context, item))
                              .toList())));
    };
  }

  /// Keep the blocking archive's advice even when this component is a transitive dependent.
  private static JsonObject blocked(FindingContext context, ComponentCompatibility.Blocked item) {
    String prefix =
        item.requirement().map(required -> item.id() + " requires " + required + ". ").orElse("");
    return new JsonObject(
        Map.of(
            "id", new JsonString(item.id()), "finding", finding(context, item.finding(), prefix)));
  }

  /// Keep the terminal wording without suppressing help repeated by another finding.
  private static JsonObject finding(FindingContext context, Finding problem, String prefix) {
    var text = FindingText.of(context.explain(problem));
    return new JsonObject(
        Map.of(
            "code", new JsonString(text.code()),
            "message", new JsonString(prefix + text.message()),
            "help", new JsonString(text.help())));
  }
}
