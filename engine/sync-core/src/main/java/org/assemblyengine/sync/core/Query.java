package org.assemblyengine.sync.core;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.RefusalCode;

/// The parameters of a request, in the order the request names them.
///
/// A missing, unknown or repeated parameter, or one whose value does not match the operation's, is
/// answered 400 `invalid_members`, and each such parameter is a place, listed once.
final class Query {
  private static final String TAKES_NO_SUCH = "The operation takes no such parameter.";
  private static final String REPEATED = "A parameter is named more than once.";
  private static final String MISMATCH = "A parameter does not match its schema.";
  private static final String MISSING = "A required parameter is missing.";
  private static final Pattern BAD_ESCAPE = Pattern.compile("%(?![0-9A-Fa-f]{2})");

  private final List<Parameter> parameters;

  /// A parameter as the request names it, name and value decoded.
  private record Parameter(String name, String value) {}

  private Query(List<Parameter> parameters) {
    this.parameters = parameters;
  }

  /// Whether the caller named an optional parameter, before checking its value.
  boolean has(String name) {
    return parameters.stream().anyMatch(parameter -> parameter.name().equals(name));
  }

  /// Splits a raw query on `&` and `=` and decodes each name and value as percent-encoded UTF-8.
  static Query parse(String rawQuery) {
    var parameters = new ArrayList<Parameter>();
    if (!rawQuery.isEmpty()) {
      for (String pair : rawQuery.split("&", -1)) {
        int equals = pair.indexOf('=');
        String name = equals < 0 ? pair : pair.substring(0, equals);
        String value = equals < 0 ? "" : pair.substring(equals + 1);
        parameters.add(new Parameter(decode(name), decode(value)));
      }
    }
    return new Query(parameters);
  }

  /// Decodes percent escapes. A text with a `%` that no two hexadecimal digits follow stays as
  /// sent: it still holds the `%`, which no parameter name or value of the protocol does, so it is
  /// reported as the unknown name or the value that does not match.
  private static String decode(String text) {
    return BAD_ESCAPE.matcher(text).find() ? text : URLDecoder.decode(text, StandardCharsets.UTF_8);
  }

  /// Checks the parameters against the operation's, returning the 400 `invalid_members` answer when
  /// they do not match and nothing when they do.
  ///
  /// @param operation the operation's parameters by name, in the order they are listed, each with
  ///   the test its value must pass; all are required
  Optional<Reply> mismatch(Map<String, Predicate<String>> operation) {
    var places = new ArrayList<Place>();
    var named = new LinkedHashSet<String>();
    var reported = new LinkedHashSet<String>();
    String message = "";

    for (Parameter parameter : parameters) {
      Optional<String> problem = problemWith(parameter, operation, named);
      if (problem.isPresent() && reported.add(parameter.name())) {
        places.add(new Place.Parameter(parameter.name()));
        message = message.isEmpty() ? problem.orElseThrow() : message;
      }
    }

    for (String required : missing(operation, named)) {
      places.add(new Place.Parameter(required));
      message = message.isEmpty() ? MISSING : message;
    }

    if (places.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(Refusals.of(RefusalCode.INVALID_MEMBERS, message, places));
  }

  /// What is wrong with one parameter, or nothing when it is valid.
  private static Optional<String> problemWith(
      Parameter parameter, Map<String, Predicate<String>> operation, Set<String> named) {
    Predicate<String> accepts = operation.get(parameter.name());
    if (accepts == null) {
      return Optional.of(TAKES_NO_SUCH);
    }
    if (!named.add(parameter.name())) {
      return Optional.of(REPEATED);
    }
    return accepts.test(parameter.value()) ? Optional.empty() : Optional.of(MISMATCH);
  }

  /// The required parameters the request does not name, in the order the operation lists them.
  private static List<String> missing(Map<String, Predicate<String>> operation, Set<String> named) {
    var absent = new ArrayList<String>();
    for (String required : operation.keySet()) {
      if (!named.contains(required)) {
        absent.add(required);
      }
    }
    return absent;
  }

  /// The value of a parameter that [#mismatch] accepted.
  String value(String name) {
    for (Parameter parameter : parameters) {
      if (parameter.name().equals(name)) {
        return parameter.value();
      }
    }
    throw new IllegalStateException("the parameter " + name + " was checked but is not there");
  }
}
