package org.assemblyengine.cli;

/// The form of the JSON events. A program asks for a later form, because one that checks the
/// members of an event strictly would stop at a member it has never met.
enum EventForm {
  /// What a program gets that asks for no form.
  FIRST("1"),
  /// A finished plan counts the finished elements in place of a finding for each. Its readers
  /// ignore members they do not know, so a new member needs no later form.
  SECOND("2");

  private final String written;

  EventForm(String written) {
    this.written = written;
  }

  /// The form as the command line writes it.
  String written() {
    return written;
  }
}
