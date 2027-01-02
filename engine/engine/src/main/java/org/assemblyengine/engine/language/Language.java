package org.assemblyengine.engine.language;

import java.util.Collection;
import java.util.List;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.layout.WorldView;

/// Which files of a site the language reads, and the names of the members its blocks hold. A site's
/// files are `site.ae` and every `.ae` file below it outside a hidden directory and outside the
/// `data/` at its root, plus the same of each library the site locks. The block types are
/// [BuiltIn]'s.
public final class Language {
  public static final String SITE_FILE = "site.ae";

  /// The member of the site block that names the dimension.
  static final String DIMENSION = "dimension";

  /// The member of the site block that gives the cells the site may write.
  static final String BOUNDS = "bounds";

  /// The optional member of the site block that names the components the site uses.
  public static final String USES = "uses";

  /// The member of a `cells`, `protection` or `view` block that gives its box.
  static final String BOX = "box";

  /// The optional member of a `protection` block that names the elements that may write in its box.
  static final String ALLOWS = "allows";

  /// The member of a `cells` block that names the block that fills the box.
  static final String BLOCK = "block";

  /// The optional member of a `cells` block that says which of its cells the element adopts.
  static final String ADOPT = "adopt";

  /// The optional member of a `cells` block that sets properties of its block's state.
  static final String PROPERTIES = "properties";

  /// The member of an `owns` block that lists the roles.
  static final String ROLES = "roles";

  /// The member of a `downgrade` block that holds the code of the finding.
  static final String CODE = "code";

  /// The member of a `downgrade` block that says why the finding is meant.
  static final String REASON = "reason";

  /// The member of a `view` block that names the direction `ae render` looks from.
  static final String LOOK = "look";

  /// The views `ae render` builds in, which are also the looks a `view` block can give.
  static final List<String> KERNEL_VIEWS = List.of("iso", "top");

  /// The role of what a `cells` element sets.
  static final String BASE_ROLE = "core:base";

  /// The directory at the site's root that holds data files, which are never design files.
  static final String DATA_DIRECTORY = "data";

  private static final String DESIGN_SUFFIX = ".ae";

  private Language() {}

  /// The newest template syntax a library uses, independent of the component API version.
  public enum LibrarySyntax {
    ORDINARY,
    TEMPLATES,
    NAMED_ROWS
  }

  /// Check a file relative to a library root without binding kinds or running component code.
  /// Unreadable files keep their ordinary design diagnostics.
  public static LibrarySyntax librarySyntax(String path, byte[] bytes) {
    if (!path.equals(SITE_FILE) && !isDesignFile(path)) return LibrarySyntax.ORDINARY;
    if (!(Utf8.decode(path, bytes) instanceof Utf8.Decoded.Valid valid))
      return LibrarySyntax.ORDINARY;
    if (!(Parser.parseDesign(valid.source()) instanceof Parser.Result.Matched matched))
      return LibrarySyntax.ORDINARY;
    var blocks = new Parsed(valid.source(), matched.tree()).blocks();
    if (blocks.stream().anyMatch(Language::hasNamedRows)) return LibrarySyntax.NAMED_ROWS;
    return blocks.stream().anyMatch(TemplateExpansion::needed)
        ? LibrarySyntax.TEMPLATES
        : LibrarySyntax.ORDINARY;
  }

  /// A row in a nested instance or an argument belongs to the same carried design.
  private static boolean hasNamedRows(Syntax.Block block) {
    return hasNamedRows(block.body())
        || block.call().flatMap(Syntax.Call::parameters).filter(Language::hasNamedRows).isPresent()
        || block
            .declaration()
            .flatMap(Syntax.Declaration::parameters)
            .filter(Language::hasNamedRows)
            .isPresent();
  }

  private static boolean hasNamedRows(Syntax.Parameters parameters) {
    return parameters.items().stream()
        .flatMap(parameter -> parameter.value().stream())
        .anyMatch(Language::hasNamedRows);
  }

  /// Only a parsed row counts. A member named `each` is ordinary data.
  private static boolean hasNamedRows(Syntax.Value value) {
    if (value instanceof Syntax.ListValue list)
      return list.items().stream().anyMatch(Language::hasNamedRows);
    if (!(value instanceof Syntax.RecordValue record)) return false;
    for (var entry : record.entries()) {
      if (entry instanceof Syntax.Each) return true;
      if (entry instanceof Syntax.Block child && hasNamedRows(child)) return true;
      if (entry instanceof Syntax.Member member && hasNamedRows(member.value())) return true;
    }
    return false;
  }

  /// Only the assembly and locked libraries supply designs. Directory exclusions are relative to
  /// each design root, so an assembly named data remains valid.
  static boolean worldFile(WorldView layout, Collection<String> libraries, String path) {
    if (path.equals("world.ae")) return true;
    if (path.startsWith(layout.assembly() + "/")) return rootedDesign(layout.assembly(), path);
    return libraries.stream().anyMatch(library -> rootedDesign(library, path));
  }

  /// A recovered path can supply elements only from this assembly or a locked library.
  public static boolean editorDesign(String assembly, Collection<String> libraries, String path) {
    if (libraries.stream().anyMatch(library -> rootedDesign(library, path))) return true;
    if (assembly.isEmpty()) return isDesignFile(path) && !path.equals("world.ae");
    return rootedDesign(assembly, path) && !path.equals(assembly + "/assembly.ae");
  }

  /// The files a site reads out of every file path in it: `site.ae` and the design files, in code
  /// point order.
  static List<String> files(Collection<String> paths) {
    return files(paths, List.of());
  }

  /// The files a site reads out of every file path in it, as [#files(Collection)] gives them, with
  /// the design files of each library whose directory, relative to the site, `libraries` lists.
  static List<String> files(Collection<String> paths, Collection<String> libraries) {
    return paths.stream()
        .filter(path ->
            path.equals(SITE_FILE)
                || isDesignFile(path)
                || libraries.stream().anyMatch(library -> rootedDesign(library, path)))
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }

  /// Whether a file path names a design file: it ends in `.ae` and no directory above it is
  /// skipped.
  private static boolean isDesignFile(String path) {
    if (!path.endsWith(DESIGN_SUFFIX) || path.equals(SITE_FILE)) {
      return false;
    }
    // Only the names of directories are tested, not the file's own name. Each is tested where it
    // stands, as `skipsDirectory` would test the path to it: that path, copied once for each of
    // many folders, takes time that grows with the square of their number.
    int name = 0;
    for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', name)) {
      boolean data =
          name == 0 && slash == DATA_DIRECTORY.length() && path.startsWith(DATA_DIRECTORY);
      if (data || path.startsWith(".", name)) {
        return false;
      }
      name = slash + 1;
    }
    return true;
  }

  /// Whether the site's walk skips a directory, given its path relative to the site: one whose name
  /// starts with `.`, and `data` at the root.
  static boolean skipsDirectory(String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    return name.startsWith(".") || path.equals(DATA_DIRECTORY);
  }

  /// A `site.ae` under an assembly or a library is a design file like any other.
  private static boolean rootedDesign(String root, String path) {
    String prefix = root + "/";
    if (!path.startsWith(prefix)) {
      return false;
    }
    String relative = path.substring(prefix.length());
    return relative.equals(SITE_FILE) || isDesignFile(relative);
  }
}
