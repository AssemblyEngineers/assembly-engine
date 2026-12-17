package org.assemblyengine.engine.editor;

import java.util.LinkedHashMap;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;

/// What a scene request answers: the value of its result, or a JSON-RPC error.
public sealed interface SceneReply {
  /// The JSON-RPC error code of parameters that are refused.
  int INVALID_PARAMS = -32602;

  /// The JSON-RPC error code of a request for a compile that is not the latest.
  int CONTENT_MODIFIED = -32801;

  /// The request was answered.
  ///
  /// @param value the result
  record Result(JsonValue value) implements SceneReply {}

  /// The request was refused with a JSON-RPC error.
  ///
  /// @param code the error code
  /// @param message the error message
  /// @param finding the finding the error carries as `data.finding`, empty for an error without one
  record Refused(int code, String message, Optional<Finding> finding) implements SceneReply {
    /// The error as the object a JSON-RPC response holds, with the finding in the event form.
    public JsonValue error() {
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("code", new JsonInteger(code));
      members.put("message", new JsonString(message));
      finding.ifPresent(found -> {
        var data = new LinkedHashMap<String, JsonValue>();
        data.put("finding", finding(found));
        members.put("data", new JsonObject(data));
      });

      return new JsonObject(members);
    }

    /// A finding as its cause, code, message and the name the message holds.
    private static JsonValue finding(Finding found) {
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("cause", new JsonString(found.cause().text()));
      members.put("code", new JsonString(found.code().text()));
      members.put("message", new JsonString(found.message()));
      if (found instanceof Finding.Named named) {
        members.put("name", new JsonString(named.name()));
      }

      return new JsonObject(members);
    }
  }

  /// The refusal of parameters that break the schema of the request, which has no finding.
  static Refused invalid() {
    return new Refused(INVALID_PARAMS, "Invalid params", Optional.empty());
  }

  /// The refusal of a request for a compile that is not the latest.
  static Refused modified() {
    return new Refused(CONTENT_MODIFIED, "Content modified", Optional.empty());
  }

  /// The refusal of a request by one of the checks of the scene request finding, named after the
  /// method of the request.
  static Refused refusal(Cause cause, String method) {
    var finding = new Finding.Named(Code.SCENE_REQUEST, cause, Place.NONE, method);
    return new Refused(INVALID_PARAMS, "Invalid params", Optional.of(finding));
  }
}
