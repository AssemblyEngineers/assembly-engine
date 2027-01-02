package org.assemblyengine.engine.language;

/// Commands for findings that can name the assembly before a plan exists.
public final class AssemblyCommands {
  public static final String APPLY = "ae apply <plan> --servers <file> --server <name>";

  private AssemblyCommands() {}

  /// The caller supplies the assembly. The operator selects the stored inputs.
  public static String plan(String assembly) {
    return "ae plan --assembly " + assembly + " --snapshot <hash> --registry <hash>";
  }

  /// Use the result of the new plan for the apply.
  public static String planAndApply(String assembly) {
    return "Run " + plan(assembly) + " and use the new plan with " + APPLY + ".";
  }
}
