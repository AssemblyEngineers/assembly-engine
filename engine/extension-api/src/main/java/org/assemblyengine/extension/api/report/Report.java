package org.assemblyengine.extension.api.report;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/// What a [ReportContributor] writes about one element: a tree of objects, arrays, strings,
/// integers and booleans, with no floating-point number and no null, as canonical JSON has none.
/// The plan writes it as the element's member of the contributor's file, with the keys of every
/// object in code point order whatever order a map gives them in.
public sealed interface Report {
  /// An object, which canonical JSON writes with its keys in code point order.
  ///
  /// @param members the members by key, iterating in code point order of the keys whatever order
  ///   the map it was made from iterates in
  record Obj(Map<String, Report> members) implements Report {
    /// Copies the members into the order the map iterates in.
    ///
    /// @throws NullPointerException when the map is null, or holds a null key or value
    public Obj {
      Objects.requireNonNull(members, "an object needs its members");

      var ordered = new TreeMap<String, Report>(Report::compareCodePoints);

      for (var entry : members.entrySet()) {
        ordered.put(
            Objects.requireNonNull(entry.getKey(), "a member needs a key"),
            Objects.requireNonNull(entry.getValue(), "a key needs a member"));
      }

      members = Collections.unmodifiableSortedMap(new TreeMap<>(ordered));
    }
  }

  /// An array.
  ///
  /// @param elements the elements in their order
  record Arr(List<Report> elements) implements Report {
    /// Copies the elements.
    ///
    /// @throws NullPointerException when the list is null or holds null
    public Arr {
      Objects.requireNonNull(elements, "an array needs its elements");
      elements = List.copyOf(elements);
    }
  }

  /// A string.
  ///
  /// @param text the string
  record Str(String text) implements Report {
    /// Checks the text.
    ///
    /// @throws NullPointerException when the text is null
    public Str {
      Objects.requireNonNull(text, "a string needs its text");
    }
  }

  /// An integer.
  ///
  /// @param integer the integer
  record Int(long integer) implements Report {}

  /// A boolean, which canonical JSON writes as `false` or `true`.
  enum Bool implements Report {
    /// The boolean `false`.
    FALSE,
    /// The boolean `true`.
    TRUE
  }

  /// Orders strings by code point, as canonical JSON orders the keys of an object.
  /// `String.compareTo` orders by UTF-16 code unit, which puts a supplementary character before
  /// U+FF61, so it would order the keys differently from the plan's file. This module requires no
  /// other, so it cannot share the engine's comparator.
  private static int compareCodePoints(String a, String b) {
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

    // One string is exhausted, so the one with characters left is longer and comes after.
    return Integer.compare(a.length() - i, b.length() - j);
  }
}
