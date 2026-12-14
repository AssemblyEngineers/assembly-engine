package org.assemblyengine.build.fixtures;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/// Canonical JSON of plain values, for the scene tiles gate: a map
/// is an object with its keys in code point order, a list an array, and a number a whole number.
/// The gate writes what the contract says a request writes, and compares it with the fixture byte
/// for byte, so nothing here reads a fixture.
final class SceneJson {
  private SceneJson() {}

  /// The canonical text of a value: a map, a list, a string, a boolean, a whole number or null.
  static String write(Object value) {
    var out = new StringBuilder();
    write(value, out);
    return out.toString();
  }

  private static void write(Object value, StringBuilder out) {
    switch (value) {
      case null -> out.append("null");
      case Boolean b -> out.append(b ? "true" : "false");
      case Integer i -> out.append(i);
      case Long l -> out.append(l);
      case BigInteger b -> out.append(b);
      case String s -> string(s, out);
      case List<?> list -> {
        out.append('[');
        for (int i = 0; i < list.size(); i++) {
          if (i > 0) {
            out.append(',');
          }
          write(list.get(i), out);
        }
        out.append(']');
      }
      case Map<?, ?> map -> {
        var sorted = new TreeMap<String, Object>(SceneJson::compareCodePoints);
        for (Map.Entry<?, ?> entry : map.entrySet()) {
          sorted.put((String) entry.getKey(), entry.getValue());
        }
        out.append('{');
        boolean first = true;
        for (Map.Entry<String, Object> entry : sorted.entrySet()) {
          if (!first) {
            out.append(',');
          }
          first = false;
          string(entry.getKey(), out);
          out.append(':');
          write(entry.getValue(), out);
        }
        out.append('}');
      }
      default -> throw new IllegalArgumentException("not a canonical JSON value: " + value);
    }
  }

  // The gate writes ids, paths and names, which hold no character that needs an escape but the
  // quote and the backslash.
  private static void string(String s, StringBuilder out) {
    out.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c < 0x20 || c > 0x7e) {
        throw new IllegalArgumentException("the gate writes plain ASCII text only: " + s);
      }
      if (c == '"' || c == '\\') {
        out.append('\\');
      }
      out.append(c);
    }
    out.append('"');
  }

  /// Orders strings by code point, as canonical JSON orders keys.
  static int compareCodePoints(String a, String b) {
    int i = 0;
    int j = 0;
    while (i < a.length() && j < b.length()) {
      int x = a.codePointAt(i);
      int y = b.codePointAt(j);
      if (x != y) {
        return Integer.compare(x, y);
      }
      i += Character.charCount(x);
      j += Character.charCount(y);
    }
    return Integer.compare(a.length() - i, b.length() - j);
  }
}
