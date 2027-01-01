package org.assemblyengine.logging;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Takes out of a log line what a user would not want to send to someone else: where their home
/// folder is, which servers they use, and passwords and keys.
///
/// This is the second line of defense. It knows addresses and secrets by their shape, so it cannot
/// see that a plain word is a user's or a server's name. Code that logs must leave those out
/// itself.
///
/// Every pattern is bounded or possessive, so that a long line takes no more time than its length.
final class Masking {
  /// What to look for, and what stands there instead.
  private record Rule(Pattern pattern, String replacement) {
    String apply(String text) {
      return pattern.matcher(text).replaceAll(replacement);
    }
  }

  private static final String SERVER = "[server]";
  private static final String REMOVED = "[removed]";
  private static final String SECRET_WORD =
      "(?:password|passwd|passphrase|secret|token|api[-_]?key|private[-_]?key|access[-_]?key"
          + "|credential)";
  private static final String NUMBER = "(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)";
  private static final String PORT = "(?::\\d{1,5})?";

  private static final List<Rule> RULES =
      List.of(
          // Secrets, before anything takes their lines apart.
          rule("(?i)(authorization[\"']?\\s{0,3}[:=]\\s{0,3})[^\\r\\n]++", "$1" + REMOVED),
          rule("(?i)\\b(bearer\\s{1,3})[\\w.~+/=-]++", "$1" + REMOVED),
          rule("\\b(?:gh[pousr]_|github_pat_|sk-)[\\w-]{10,}+", REMOVED),
          rule(
              "(?i)("
                  + SECRET_WORD
                  + "[\\w-]{0,20}[\"']?\\s{0,3}[:=]\\s{0,3})(?:\"[^\"\\n]*+\"?|'[^'\\n]*+'?|[^\\s,;&]++)",
              "$1" + REMOVED),
          rule("(?i)(--[\\w-]{0,30}" + SECRET_WORD + "[\\w-]{0,20}\\s{1,3})\\S++", "$1" + REMOVED),
          // Servers.
          rule("(?i)\\b([a-z][a-z0-9+.-]{0,15}://)[^/\\s\"'<>]++", "$1" + SERVER),
          // A version such as 25.0.5.1+1 has the shape of an address, except for what follows it.
          rule("(?<![\\w.])" + NUMBER + "(?:\\." + NUMBER + "){3}(?![\\d+]|\\.\\d)" + PORT, SERVER),
          rule("\\[?" + ipv6() + "(?:%\\w{1,20})?(?:\\]" + PORT + ")?", SERVER),
          rule("(?<![\\w.-])[\\w.-]++/(?:<unresolved>" + PORT + "|\\[server\\])", SERVER),
          rule("(UnknownHostException: )[^\\s:]++", "$1" + SERVER),
          // A name with a dot and a port, unless it is a source file and a line in it.
          rule(
              "(?<![\\w.-])[\\w-]++(?:\\.[\\w-]++)++"
                  + "(?<!\\.(?:java|kt|ae|json|toml|py|md|log|txt)):\\d{2,5}(?![\\w:])",
              SERVER),
          // Home folders of other users.
          rule("((?:/Users/|/home/|\\\\Users\\\\{1,2}))[^/\\\\\\s:\"']++", "$1[user]"));

  private final List<Rule> rules = new ArrayList<>();

  /// Masks for the user with this home folder.
  Masking(Path home) {
    // The root of the file system is the home folder of some service accounts.
    if (home.getNameCount() > 0) {
      String path = home.toString();
      String uri = home.toUri().getRawPath();
      var forms = new ArrayList<String>();
      forms.add(path.replace("\\", "\\\\"));
      forms.add(path);
      forms.add(path.replace('\\', '/'));
      forms.add(uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri);
      for (String form : forms.stream().distinct().toList()) {
        rules.add(rule("(?i)" + Pattern.quote(form) + "(?![\\w-]|\\.\\w)", "~"));
      }
    }
    rules.addAll(RULES);
  }

  /// The text without what the rules find.
  String mask(String text) {
    String masked = text;
    for (Rule rule : rules) {
      masked = rule.apply(masked);
    }
    return masked;
  }

  /// An address of eight groups, or a shorter one with `::` in it.
  private static String ipv6() {
    String group = "[0-9a-fA-F]{1,4}";
    String full = "(?:" + group + ":){7}" + group;
    String compact =
        "(?:" + group + "(?::" + group + "){0,6})?::(?:" + group + "(?::" + group + "){0,6})?";
    return "(?<![\\w:.])(?:" + full + "|(?=[0-9a-fA-F:]*\\d)" + compact + ")(?![\\w:])";
  }

  private static Rule rule(String pattern, String replacement) {
    return new Rule(Pattern.compile(pattern), escaped(replacement));
  }

  /// The replacement with only its leading `$1` read as a group.
  private static String escaped(String replacement) {
    return replacement.startsWith("$1")
        ? "$1" + Matcher.quoteReplacement(replacement.substring(2))
        : Matcher.quoteReplacement(replacement);
  }
}
