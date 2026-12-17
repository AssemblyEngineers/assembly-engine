package org.assemblyengine.sync.core;

import java.util.List;
import java.util.ResourceBundle;
import java.util.concurrent.CopyOnWriteArrayList;

/// The server log as an operator reads it: each line the mod writes, with its level, in order.
final class OperatorLog implements System.Logger {
  /// A line of the log.
  ///
  /// @param level how severe the mod says it is
  /// @param text what it says
  record Line(Level level, String text) {}

  private final List<Line> lines = new CopyOnWriteArrayList<>();

  /// Every line so far.
  List<Line> lines() {
    return List.copyOf(lines);
  }

  /// The text of every line of a level so far.
  List<String> at(Level level) {
    return lines.stream().filter(line -> line.level() == level).map(Line::text).toList();
  }

  @Override
  public String getName() {
    return "assembly-sync";
  }

  @Override
  public boolean isLoggable(Level level) {
    return true;
  }

  @Override
  public void log(Level level, ResourceBundle bundle, String text, Throwable thrown) {
    lines.add(new Line(level, text));
  }

  @Override
  public void log(Level level, ResourceBundle bundle, String format, Object... params) {
    lines.add(new Line(level, format));
  }
}
