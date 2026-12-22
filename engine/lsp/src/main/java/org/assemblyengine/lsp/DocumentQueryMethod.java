package org.assemblyengine.lsp;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorQuery.Declaration;
import org.assemblyengine.lsp.SourcePositions.Position;

/// Standard document queries and whether they can use a tolerant parse after a compile stops.
enum DocumentQueryMethod {
  COMPLETION("textDocument/completion", CompileRequirement.TOLERANT_PARSE),
  HOVER("textDocument/hover", CompileRequirement.TOLERANT_PARSE),
  DEFINITION("textDocument/definition", CompileRequirement.REQUIRED),
  REFERENCES("textDocument/references", CompileRequirement.REQUIRED),
  PREPARE_RENAME("textDocument/prepareRename", CompileRequirement.REQUIRED),
  RENAME("textDocument/rename", CompileRequirement.REQUIRED),
  SYMBOLS("textDocument/documentSymbol", CompileRequirement.REQUIRED),
  FORMATTING("textDocument/formatting", CompileRequirement.TOLERANT_PARSE);

  private final String wireName;
  private final CompileRequirement requirement;

  /// Which queries can use the parsed inputs while the compiler is blocked.
  private enum CompileRequirement {
    REQUIRED,
    TOLERANT_PARSE
  }

  DocumentQueryMethod(String wireName, CompileRequirement requirement) {
    this.wireName = wireName;
    this.requirement = requirement;
  }

  /// Recognizes only supported document queries so unknown methods keep their own refusal.
  static Optional<DocumentQueryMethod> named(String wireName) {
    for (DocumentQueryMethod method : values()) {
      if (method.wireName.equals(wireName)) {
        return Optional.of(method);
      }
    }
    return Optional.empty();
  }

  String wireName() {
    return wireName;
  }

  boolean toleratesBlockedCompile() {
    return requirement == CompileRequirement.TOLERANT_PARSE;
  }

  /// Reads the entire target before the workspace resolves the URI by its discovery rules.
  Optional<Target> read(JsonValue params) {
    return switch (this) {
      case REFERENCES ->
          QueryParameters.references(params)
              .map(query -> new Target(query.located(), query.declaration()));
      case RENAME -> QueryParameters.rename(params).map(Target::new);
      case SYMBOLS -> SyncParameters.uri(params).map(Target::new);
      case FORMATTING -> QueryParameters.formatting(params).map(Target::new);
      case COMPLETION, HOVER, DEFINITION, PREPARE_RENAME ->
          QueryParameters.located(params).map(query -> new Target(query, Declaration.OMIT));
    };
  }

  /// A validated request target whose URI has yet to be resolved in the workspace.
  record Target(
      String uri, Optional<Position> position, Declaration declaration, Optional<String> newName) {
    private Target(String uri) {
      this(uri, Optional.empty(), Declaration.OMIT, Optional.empty());
    }

    private Target(QueryParameters.Located location, Declaration declaration) {
      this(location.uri(), Optional.of(location.position()), declaration, Optional.empty());
    }

    /// A rename is addressed by position and carries the new name.
    private Target(QueryParameters.Rename rename) {
      this(
          rename.located().uri(),
          Optional.of(rename.located().position()),
          Declaration.OMIT,
          Optional.of(rename.newName()));
    }

    EditorRequests.Query atPath(String path) {
      return new EditorRequests.Query(path, position, declaration, newName);
    }
  }
}
