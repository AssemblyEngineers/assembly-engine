package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;

/// What a survey proposes: new data files and new elements that use them. A person reviews the
/// whole proposal and accepts or refuses it. A survey changes nothing that the assembly already
/// has.
///
/// The engine refuses the whole proposal, and offers nothing, when a file's path is longer than 500
/// bytes of UTF-8 below `data/`, is one that a data file member could not name, is in `solved` or
/// `stores`, has a name longer than 200 bytes of UTF-8, goes through a file or a link, or is taken
/// by an existing or another proposed file, with letter case and Unicode composition left out of
/// the comparison. It prints each element into the captured design and binds the assembly with the
/// proposed files in place, and refuses a proposal that gives a finding of syntax, binding or form.
/// A proposed file whose path ends in `.aekit` is read as a kit whether or not an element names it.
///
/// A [DesignEdit.NewElement] is of a kind of the survey's own component or of one that it requires.
/// One that names no design file goes in the file the request names. The assembly may have nothing
/// of its name.
///
/// The [StopSubject] of a stop, when it has one, names an element that the assembly has, since the
/// engine resolves it against the captured assembly, and a subject that names a proposed element
/// fails the job. A stop about a proposed element names it in its text, or gives its box.
///
/// @param files the new data files, at most 1,024 and 256 MiB together
/// @param elements the new elements, at most 1,024 with no two of one name, written in this order
/// @param summary a user-facing description of the result
/// @param stops what the survey was unsure of, in report order, or an empty list
/// @since 0.2.5
public record SurveyProposal(
    List<DataFile> files, List<DesignEdit.NewElement> elements, String summary, List<Stop> stops)
    implements SurveyOutcome {
  private static final int MAX_ELEMENTS = 1_024;

  /// Copies the lists.
  ///
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when there is neither a file nor an element, when there are
  ///   more than 1,024 files or their combined size exceeds 256 MiB, or when there are more than
  ///   1,024 elements or two of one name
  public SurveyProposal {
    Objects.requireNonNull(files, "a proposal needs its files");
    Objects.requireNonNull(elements, "a proposal needs its elements");
    Objects.requireNonNull(summary, "a proposal needs a summary");
    stops = List.copyOf(Objects.requireNonNull(stops, "a proposal needs its stops"));
    // The counts come first, so that a list far past them is not copied.
    if (files.size() > StoreFile.MAX_FILES) {
      throw new IllegalArgumentException("a proposal holds at most 1,024 data files");
    }
    if (elements.size() > MAX_ELEMENTS) {
      throw new IllegalArgumentException("a proposal holds at most 1,024 new elements");
    }
    files = List.copyOf(files);
    elements = List.copyOf(elements);

    if (files.isEmpty() && elements.isEmpty()) {
      throw new IllegalArgumentException("a proposal needs a data file or an element");
    }
    if (files.stream().mapToLong(file -> file.data().remaining()).sum()
        > StoreFile.MAX_TOTAL_BYTES) {
      throw new IllegalArgumentException("a proposal holds at most 256 MiB of data files");
    }
    Checks.distinct(elements, DesignEdit.NewElement::name, "a proposal adds the element ");
  }
}
