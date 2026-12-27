package org.assemblyengine.engine.solve;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;

/// The design files that the changes of a solve or a survey rewrite, or why they are refused.
public sealed interface DesignRewrite {
  /// The files whose text changes, in code point order of path, which may be none.
  record Written(List<File> files, Optional<DesignLinks.Checked> links) implements DesignRewrite {
    /// Copies the files.
    public Written {
      files = List.copyOf(files);
      Objects.requireNonNull(links);
    }

    /// A rewrite with no design conditions.
    public Written(List<File> files) {
      this(files, Optional.empty());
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

  /// What proposes the changes, with the data that comes with them.
  sealed interface Origin {
    /// The solve of an element. Its solved files stand in the edited site together, which has to
    /// call each of them current.
    ///
    /// @param element the solved element
    /// @param files the solved files the job proposes, one for each member it answers for
    /// @param links the design questions and creation conditions to check before offering
    record Solved(
        EditorResult.Element element, List<SolvedFile> files, Optional<DesignLinks.Proposal> links)
        implements Origin {
      /// Copies the files.
      public Solved {
        files = List.copyOf(files);
        Objects.requireNonNull(links);
      }

      /// A solve without design conditions.
      public Solved(EditorResult.Element element, List<SolvedFile> files) {
        this(element, files, Optional.empty());
      }
    }

    /// A survey, which adds elements beside new data files and changes nothing that the site has.
    ///
    /// @param file the design file for a new element that names none
    /// @param data the proposed data files, in the order of the proposal
    record Surveyed(String file, List<DataFile> data) implements Origin {
      /// Copies the files.
      public Surveyed {
        data = List.copyOf(data);
      }
    }
  }

  /// The solved file of one member that a solve proposes.
  ///
  /// @param member the solved member
  /// @param path the file's path in the site
  /// @param envelope the proposed file
  record SolvedFile(String member, String path, EditorResult.Source envelope) {}

  /// A data file that a survey proposes.
  ///
  /// @param path the path below `data/` as proposed, which nothing has judged
  /// @param bytes the file contents
  record DataFile(String path, EditorResult.Source bytes) {}

  /// What the changes of one job are checked against.
  ///
  /// @param sources the captured design files
  /// @param metadata the declarations captured with them
  /// @param load the registered load, whose components judge the edited site
  /// @param authoring the captured data files and site constraints
  /// @param inputs the captured inputs, which list the data files a value may name
  /// @param origin the solve or the survey
  /// @param components the components whose kinds a change may add: that of the solver or survey
  ///   and those it requires
  /// @param changes the changes, with new blocks written in this order
  /// @param open the text of each document that was open when the job started, by path relative to
  ///   the site
  record Request(
      Map<String, EditorResult.Source> sources,
      EditorResult.Metadata metadata,
      EditorResult.RegisteredLoad load,
      EditorResult.AuthoringCapture authoring,
      List<EditorResult.Input> inputs,
      Origin origin,
      Set<String> components,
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
