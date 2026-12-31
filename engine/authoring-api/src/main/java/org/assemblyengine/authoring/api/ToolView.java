package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;

/// The captured design available to a tool at the opening of a session.
///
/// @param peers a non-null optional, empty when the capture cannot supply a complete peer view
/// @param settings the reader for the captured assembly used by [#setting(Name,Name)]
/// @since 0.2.18
public record ToolView(
    Optional<ToolPeers> peers, BiFunction<Name, Name, Optional<Setting>> settings) {
  /// The two views can be available independently.
  public ToolView {
    Objects.requireNonNull(peers, "peers");
    Objects.requireNonNull(settings, "settings");
  }

  /// Constructs a view with no captured assembly settings.
  ///
  /// @param peers the available peer view, or empty when unavailable
  public ToolView(Optional<ToolPeers> peers) {
    this(peers, (group, setting) -> Optional.empty());
  }

  /// Reads a setting as in [Problem#setting(Name,Name)] from the binding that supplied the
  /// session's picks. A written value wins. An unwritten setting can still supply a registered
  /// scalar default. Neither the lookup nor a default read records a solve input or guards a
  /// commit.
  ///
  /// @param group the registered group name
  /// @param setting the member name within the selected registration
  /// @return the setting, even when unwritten, or empty when the capture cannot answer
  /// @throws NullPointerException when the capture can answer and either name is null
  /// @throws IllegalArgumentException when the capture can answer but no locked component registers
  ///   the group, more than one used component registers it, or the selected group declares no such
  ///   setting
  public Optional<Setting> setting(Name group, Name setting) {
    return settings.apply(group, setting);
  }
}
