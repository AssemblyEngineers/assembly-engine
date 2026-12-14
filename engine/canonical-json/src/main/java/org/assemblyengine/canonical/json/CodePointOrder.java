package org.assemblyengine.canonical.json;

import java.util.Comparator;

/// The one order of strings in the engine: ascending by code point, which is also the order of
/// their UTF-8 bytes.
///
/// `String.compareTo` orders by UTF-16 code unit, so it puts U+1F600 before U+FF61. Every place a
/// string reaches an order uses this comparator instead, so that output never depends on UTF-16.
public enum CodePointOrder implements Comparator<String> {
  /// The only instance.
  INSTANCE;

  @Override
  public int compare(String a, String b) {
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
    // One string is exhausted, so the one with characters left is longer and comes after. A key
    // that is a prefix of another comes before it.
    return Integer.compare(a.length() - i, b.length() - j);
  }
}
