package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// The design files a solve's changes rewrite, or why the changes are refused.
public sealed interface DesignRewrite {
  /// The files whose text changes, in code point order of path, which may be none.
  record Written(List<File> files) implements DesignRewrite {
    /// Copies the files.
    public Written {
      files = List.copyOf(files);
    }
  }

  /// A refused change. The reason names it.
  record Refused(String reason) implements DesignRewrite {
    /// Checks the reason.
    public Refused {
      Objects.requireNonNull(reason, "a refusal needs its reason");
    }
  }

  /// One design file as the changes leave it.
  ///
  /// @param path the file, relative to the site
  /// @param before the captured text, or none for a file to create
  /// @param after the text with the changes
  /// @param splices the replacements that give `after` from `before`, ascending and apart
  record File(
      String path,
      Optional<EditorResult.Source> before,
      EditorResult.Source after,
      List<Splice> splices) {
    /// Copies the splices and checks the parts.
    public File {
      Objects.requireNonNull(path, "a file needs its path");
      Objects.requireNonNull(before, "a file needs its captured text, which can be empty");
      Objects.requireNonNull(after, "a file needs its new text");
      splices = List.copyOf(splices);
    }
  }

  /// One replacement, by offset in UTF-16 code units of the captured text.
  record Splice(int start, int end, String text) {}

  /// What the changes of one solve are checked against.
  ///
  /// @param sources the captured design files
  /// @param metadata the declarations captured with them
  /// @param load the registered load, whose components judge the edited site
  /// @param authoring the captured data files and site constraints
  /// @param inputs the captured inputs, which list the data files a value may name
  /// @param element the solved element
  /// @param components the components whose kinds a change may add: the solver's own and those it
  ///   requires
  /// @param solved the solved file's path in the site
  /// @param envelope the solved file the job proposes
  /// @param changes the changes, with new blocks written in this order
  /// @param open the text of each document that was open when the solve started, by path relative
  ///   to the site
  record Request(
      Map<String, EditorResult.Source> sources,
      EditorResult.Metadata metadata,
      EditorResult.RegisteredLoad load,
      EditorResult.AuthoringCapture authoring,
      List<EditorResult.Input> inputs,
      EditorResult.Element element,
      Set<String> components,
      String solved,
      EditorResult.Source envelope,
      List<DesignChange> changes,
      Map<String, EditorResult.Source> open) {
    /// Copies the collections.
    public Request {
      sources = Map.copyOf(sources);
      open = Map.copyOf(open);
      inputs = List.copyOf(inputs);
      components = Set.copyOf(components);
      changes = List.copyOf(changes);
    }
  }
}
