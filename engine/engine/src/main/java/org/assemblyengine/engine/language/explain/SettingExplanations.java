package org.assemblyengine.engine.language.explain;

import java.util.List;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.Explainer.Located;

/// What the findings about settings mean for the author of a design: a `settings` block that no
/// group fits, and an element that needs a setting the site did not write.
final class SettingExplanations {
  private static final String SEPARATOR = " in settings ";

  private SettingExplanations() {}

  /// `AE2510`: a `settings` block that is for no group of a component the file uses, for a group
  /// two of them declare, for a group another block is for, or that a library holds.
  static void block(Explainer explainer, Draft draft, Located at) {
    String group = ((Finding.Named) draft.finding()).name();
    Cause cause = draft.finding().cause();
    draft.fact("group", group).fact("file", at.path());

    if (cause == Cause.UNKNOWN_GROUP) {
      List<String> known =
          explainer.queries().groups(at.path()).stream()
              .map(EditorResult.Group::name)
              .distinct()
              .toList();
      draft
          .summary(
              "No component the world uses declares a group of settings named `"
                  + group
                  + "`"
                  + (known.isEmpty()
                      ? ", and none of them declares a group."
                      : ". The groups they declare are " + quoted(known) + "."))
          .step(
              "Name the block for one of those groups, or add the component that declares `"
                  + group
                  + "` to `uses` in `world.ae`.");
    } else if (cause == Cause.AMBIGUOUS_GROUP) {
      List<String> owners =
          explainer.queries().groups(at.path()).stream()
              .filter(declared -> declared.name().equals(group))
              .map(EditorResult.Group::component)
              .toList();
      draft
          .summary(
              "`"
                  + group
                  + "` is a group of settings that "
                  + quoted(owners)
                  + " each declare, and the world uses them together, so no one group can be chosen.")
          .fact("components", String.join(", ", owners))
          .step("Keep only one of " + quoted(owners) + " in `uses` in `world.ae`.");
    } else if (cause == Cause.SEVERAL) {
      draft
          .summary(
              "The assembly holds more than one `settings` block for `"
                  + group
                  + "`, which would leave it two answers for each setting.")
          .step("Keep one block and move the settings of the others into it.");
    } else {
      draft
          .summary(
              "A library's design file holds a `settings` block for `"
                  + group
                  + "`. A library holds none, since its block and the assembly's could break the rule"
                  + " of one block with no change the assembly could make.")
          .step(
              "Remove the block from the library. The assembly writes the settings its elements read.");
    }
  }

  /// `AE3510`: an element whose lowerer, rule or report contributor read a required setting that
  /// the site wrote no block for.
  static void missing(Draft draft, Located at) {
    String named = ((Finding.Named) draft.finding()).name();
    int split = named.indexOf(SEPARATOR);
    if (split < 0) return;
    String setting = named.substring(0, split);
    String group = named.substring(split + SEPARATOR.length());
    String element = at.token().map(token -> "`" + token.spelling() + "`").orElse("The element");
    draft
        .fact("setting", setting)
        .fact("group", group)
        .summary(
            element
                + " needs the setting `"
                + setting
                + "` of the group `"
                + group
                + "`, and the assembly writes no `settings "
                + group
                + "` block.")
        .stepElsewhere(
            "Write `settings "
                + group
                + " { ... }` in a design file of the assembly, with `"
                + setting
                + "` and the other required settings of the group. If the component that declares"
                + " the group is not in `uses` in `world.ae`, add it first.");
  }

  private static String quoted(List<String> names) {
    return names.stream().map(name -> "`" + name + "`").collect(Collectors.joining(", "));
  }
}
