package org.assemblyengine.sync.core;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;

/// The server log as an operator reads it: each line the mod writes, with its level, in order.
final class OperatorLog extends LegacyAbstractLogger {
  // SLF4J's base class is serializable, though no test serializes a log.
  private static final long serialVersionUID = 1L;

  /// A line of the log.
  ///
  /// @param level how severe the mod says it is
  /// @param text what it says
  record Line(Level level, String text) {}

  private final transient List<Line> lines = new CopyOnWriteArrayList<>();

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
  public boolean isTraceEnabled() {
    return true;
  }

  @Override
  public boolean isDebugEnabled() {
    return true;
  }

  @Override
  public boolean isInfoEnabled() {
    return true;
  }

  @Override
  public boolean isWarnEnabled() {
    return true;
  }

  @Override
  public boolean isErrorEnabled() {
    return true;
  }

  // Only a binding that reads the caller's place from the stack asks for this.
  @Override
  protected String getFullyQualifiedCallerName() {
    return OperatorLog.class.getName();
  }

  @Override
  protected void handleNormalizedLoggingCall(
      Level level, Marker marker, String format, Object[] arguments, Throwable thrown) {
    lines.add(new Line(level, MessageFormatter.basicArrayFormat(format, arguments)));
  }
}
