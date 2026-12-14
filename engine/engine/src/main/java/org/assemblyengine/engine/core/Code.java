package org.assemblyengine.engine.core;

import java.util.List;

/// The finding codes the engine raises, each with the message template and the causes the findings
/// catalog gives it. A finding is a code, one of its causes and a place, and its message is the
/// template with the cause and any named part filled in. [#causes()] maps each code to the causes
/// it takes, and [Finding] refuses a pairing outside that map. A test holds this enum to the
/// catalog, code for code and cause for cause.
///
/// The constants are grouped by the first digit of the code: reading a file, binding, form and
/// lowering, physical rules, planning and the ownership index, applying, rendering, and stored
/// files and the component registry. The cases of [#causes()] fall in the same groups.
public enum Code {
  // Reading a file and the command line (AE1xxx).
  SYNTAX("AE1001", "The file cannot be read as the .ae language: {cause}."),
  NOT_CANONICAL("AE1002", "The file is not in canonical form."),
  COMMAND_LINE("AE1003", "The command line is not accepted: {cause}."),
  NUMBER_SYNTAX("AE1004", "The number cannot be read: {cause}."),

  // Binding the design files (AE2xxx).
  SITE_FILE("AE2001", "site.ae must hold exactly one site block: {cause}."),
  BLOCK_TYPE("AE2002", "The {type} block is not accepted: {cause}."),
  MEMBER("AE2003", "The member {member} is {cause}."),
  VALUE("AE2004", "The value of {member} is not accepted: {cause}."),
  DUPLICATE_ELEMENT("AE2005", "Another block of the design files is also named {name}."),
  USES("AE2006", "The site cannot use the component {name}: {cause}."),
  OWNS("AE2320", "The owns block for {name} cannot be used: {cause}."),
  DATA_FILE("AE2340", "The data file {name} cannot be used: {cause}."),
  WRITTEN_SOLVED_MEMBER(
      "AE2341",
      "Remove the {member} member from the design. Its solved file is found by element name."),
  ORPHAN_SOLVED_FILE(
      "AE2342",
      "Orphan solved file {name}. Rename the element back or deliberately delete the file."),
  RESERVED_PATH_SPELLING("AE2343", "Reserved path spelling is invalid: {name}."),
  DOWNGRADE("AE2470", "The downgrade for {name} cannot be used: {cause}."),
  VIEW("AE2480", "The view {name} cannot be declared: {cause}."),
  CHOICE("AE2500", "The value of {member} is not one of its choices: {cause}."),
  SETTINGS_BLOCK("AE2510", "The settings block {name} cannot be used: {cause}."),

  // The form of the design, and lowering and composing it (AE3xxx).
  OUTSIDE_BOUNDS("AE3001", "The element's box reaches outside the site's bounds."),
  VIEW_OUTSIDE_BOUNDS("AE3480", "The view's box reaches outside the site's bounds."),
  OVERLAPPING_PROTECTIONS(
      "AE3002", "The protection's box shares a cell with another protection's box."),
  LOWERING("AE3003", "{name} cannot be lowered: {cause}."),
  CONFLICT(
      "AE3004", "The element {name} and another element set one cell, and they conflict: {cause}."),
  SOLVED_DATA("AE3005", "The solved data for {name} is {cause}."),
  SETTING("AE3510", "An element cannot be lowered: {cause}: {member} is required."),

  // What the planned cells do to the world's physics, and rules that extensions add (AE4xxx).
  PHYSICAL_COMPONENT("AE4090", "The cells of {name} leave a component of blocks with no support."),
  PHYSICAL_FALLING("AE4160", "The cells of {name} leave a falling block with nothing under it."),
  PHYSICAL_LEAF("AE4161", "The cells of {name} leave a leaf too far from a log."),
  ORIGINAL_GRAVITY_ORDER(
      "AE4162", "The cells of {name} cannot keep an original falling block supported: {cause}."),
  PHYSICAL_SEAM("AE4170", "The cells of {name} leave a seam with nothing to meet."),
  PHYSICAL_SUPPORT("AE4171", "The cells of {name} leave a cell with nothing to lean on."),
  PHYSICAL_MISSING_SEAM("AE4172", "{name} has a seam condition and no seam to test."),
  RULE_EXTENSION("AE4360", "{name}"),

  // Planning cells, reading a plan, and the ownership index (AE5xxx).
  PLAN_CELLS("AE5001", "The cells of {name} cannot be planned: {cause}."),
  PLAN_APPLY("AE5002", "The plan {name} cannot be applied: {cause}."),
  INDEX("AE5003", "The ownership index is invalid: {name} ({cause})."),
  PLAN_SUPPORT(
      "AE5004", "The cells of {name} change the support of a block the plan does not write."),
  INDEX_DRIFT("AE5005", "Drift in the index cannot be judged for {name}: {cause}."),
  PLAN_UNREADABLE("AE5006", "The plan {name} cannot be read: {cause}."),
  PLAN_UNCHANGED("AE5007", "{name} wrote nothing: {cause}."),
  PLAN_FILL_SKIPPED("AE5008", "{name} skipped guarded fill cells: {cause}."),
  PLAN_STAGE("AE5260", "The plan cannot be split into stages with --stage {name}: {cause}."),
  PLAN_POST("AE5270", "The post of a wall {name} sets cannot be predicted: {cause}."),
  PLAN_MERGE("AE5380", "The merge of the block pack family {name} cannot be used: {cause}."),
  PLAN_DOWNGRADE("AE5470", "The downgrade for {name} names a code the plan does not raise for it."),

  // The sync server, and applying, rolling back and reconciling a plan (AE6xxx).
  SYNC_REFUSED("AE6001", "The server refused the request: {cause}."),
  SYNC_ANSWER("AE6002", "The answer of the server cannot be stored: {cause}."),
  APPLY_SERVER("AE6003", "The server {name} cannot take this apply: {cause}."),
  APPLY_SETTING("AE6004", "The sandbox differs from the live server {name} in {cause}."),
  APPLY_ANSWER("AE6005", "The answer of the server is not accepted: {cause}."),
  APPLY_REFUSED("AE6006", "The server refused the transaction: {cause}."),
  APPLY_FAILED("AE6007", "The transaction failed: {cause}."),
  APPLY_RECEIPTS("AE6008", "The receipt store is invalid: {name} ({cause})."),
  ROLLBACK_RECEIPT("AE6009", "The receipt {name} cannot be rolled back: {cause}."),
  CHECK_BUILD("AE6010", "The build of the receipt {name} was not checked: {cause}."),
  APPLY_GATE("AE6011", "The live apply of {name} is refused: {cause}."),
  APPLY_PROTECTIONS("AE6012", "The site's protections file cannot be used: {cause}."),
  APPLY_FIDELITY("AE6013", "The payload family {name} has not passed fidelity sampling: {cause}."),
  APPLY_RECONCILE("AE6014", "The receipt {name} cannot be reconciled: {cause}."),
  APPLY_LIVE("AE6015", "The live server {name} was not compared with the sandbox: {cause}."),
  ROLLBACK_GATE("AE6016", "The live rollback of {name} is refused: {cause}."),
  SYNC_STREAM("AE6017", "The stream of the server did not finish as asked: {cause}."),
  SYNC_PROTOCOL("AE6018", "The sync mod does not speak the protocol of this engine: {cause}."),

  // Rendering views of a plan, the inspection record of a render, and scene requests (AE7xxx).
  RENDER_VIEW("AE7001", "The view {name} cannot be rendered: {cause}."),
  RENDER_PLAN("AE7002", "The plan {name} cannot be rendered: {cause}."),
  RENDER_ASSETS("AE7003", "The asset archive {name} cannot be read: {cause}."),
  INSPECTION_NOTE("AE7005", "The inspection record of {name} cannot be written: {cause}."),
  SCENE_REQUEST("AE7006", "The scene request {name} cannot be answered: {cause}."),
  SCENE_PRUNE("AE7007", "The scene store cannot be pruned: {cause}."),
  ASSETS_BUILD("AE7020", "The asset input {name} cannot be used: {cause}."),

  // Stored files, servers, the lock, components, libraries and block packs (AE8xxx).
  SERVERS_FILE("AE8001", "servers.json is not accepted: {cause}."),
  UNKNOWN_SERVER("AE8002", "The server {name} cannot be used: {cause}."),
  STORED_FILE("AE8003", "The stored file {name} cannot be used: {cause}."),
  FAMILY(
      "AE8004",
      "The block {name} is not registered on the server as the plan was compiled against:"
          + " {cause}."),
  LOCK_FILE("AE8005", "ae.lock is not accepted: {cause}."),
  LOCK_COMPONENT("AE8006", "The component {name} cannot be loaded: {cause}."),
  LOCK_LIBRARY("AE8007", "The library {name} cannot be used: {cause}."),
  REGISTRATION("AE8008", "The component cannot register {name}: {cause}."),
  CONFIRM("AE8009", "The cells {name} adopts no longer hold what the plan confirms: {cause}."),
  BLOCK_PACK_FILE("AE8010", "The block pack {name} cannot be read: {cause}."),
  BLOCK_PACK_FAMILY("AE8011", "The block pack family {name} cannot be used: {cause}."),
  ROLE("AE8012", "The component cannot register the role {name}: {cause}."),
  UNKNOWN_CODE("AE8013", "The finding code {name} is not in the catalog."),
  MEMBER_SHAPE("AE8014", "The component cannot register {name}: {cause}."),
  NUMBER_REGISTRATION("AE8015", "The component cannot register {name}: {cause}."),
  SETTINGS_REGISTRATION("AE8016", "The component cannot register the settings {name}: {cause}."),
  MANIFEST("AE8017", "The manifest {name} cannot be used: {cause}."),
  ENVIRONMENT_UNREADABLE("AE8018", "The file {name} cannot be read: {cause}."),
  DISTRIBUTION_INDEX("AE8019", "The distribution {name} cannot be used: {cause}."),
  DISTRIBUTION_COMPONENT("AE8020", "The component {name} cannot be added: {cause}."),
  LOCK_PART(
      "AE8021",
      "The parts of the component {name} are not as its component.json declares them: {cause}."),
  AUTHORING_PART("AE8022", "The authoring part of {name} cannot be loaded: {cause}."),
  ENVIRONMENT_BUSY(
      "AE8023", "The snapshots cannot be pruned while {name} runs on this site: {cause}."),
  QUERY_SIZE("AE8024", "The query {name} reads too many cells: {cause}."),
  SNAPSHOT_PRUNE("AE8025", "The snapshot store cannot be pruned: {cause}."),
  SOLVE("AE8026", "The solve for {name} cannot finish: {cause}."),
  MISPLACED_SOLVER_STORE("AE8027", "Move .ae/stores/{name}/ to data/stores/{name}/ by hand."),
  ORPHAN_SOLVER_STORE(
      "AE8028",
      "Orphan solver store {name}: rename the element back or deliberately delete the directory."),
  STALE_SOLVE("AE8029", "The pending solves cannot run: {cause} for {name}.");

  private final String text;
  private final String template;

  Code(String text, String template) {
    this.text = text;
    this.template = template;
  }

  /// The code as printed, such as `AE2003`.
  public String text() {
    return text;
  }

  /// The catalog's message template, with each filled-in part written `{name}`.
  public String template() {
    return template;
  }

  /// The cause kinds the code takes, in the catalog's order.
  public List<Cause> causes() {
    return switch (this) {
      // Reading a file and the command line.
      case SYNTAX ->
          List.of(
              Cause.INTEGER_OUT_OF_RANGE,
              Cause.INVALID_ENCODING,
              Cause.UNEXPECTED_CHARACTER,
              Cause.UNEXPECTED_END);
      case NOT_CANONICAL -> List.of(Cause.NOT_CANONICAL);
      case NUMBER_SYNTAX -> List.of(Cause.NUMBER_OUT_OF_RANGE, Cause.ZERO_DENOMINATOR);
      case COMMAND_LINE ->
          List.of(
              Cause.INVALID_VALUE,
              Cause.MISSING_COMMAND,
              Cause.MISSING_OPTION,
              Cause.UNEXPECTED_ARGUMENT,
              Cause.UNKNOWN_COMMAND,
              Cause.UNKNOWN_OPTION);

      // Binding the design files.
      case SITE_FILE -> List.of(Cause.MISSING, Cause.NO_SITE_BLOCK, Cause.SEVERAL_SITE_BLOCKS);
      case BLOCK_TYPE -> List.of(Cause.AMBIGUOUS, Cause.NOT_ACCEPTED);
      case MEMBER -> List.of(Cause.DUPLICATE, Cause.MISSING, Cause.UNKNOWN);
      case VALUE ->
          List.of(
              Cause.INVERTED_BOX,
              Cause.MALFORMED_ELEMENT_NAME,
              Cause.MALFORMED_RESOURCE_ID,
              Cause.MALFORMED_SLOT_NAME,
              Cause.QUOTED_WORD,
              Cause.UNSUPPORTED_ADOPTION,
              Cause.UNSUPPORTED_LANGUAGE,
              Cause.UNSUPPORTED_LOOK,
              Cause.WRONG_TYPE);
      case DUPLICATE_ELEMENT -> List.of(Cause.DUPLICATE_NAME);
      case USES -> List.of(Cause.DUPLICATE, Cause.NOT_LOCKED);
      case OWNS ->
          List.of(
              Cause.DUPLICATE_ROLE,
              Cause.NO_ROLES,
              Cause.SEVERAL,
              Cause.UNKNOWN_ELEMENT,
              Cause.UNKNOWN_ROLE);
      case DATA_FILE -> List.of(Cause.MALFORMED_PATH, Cause.MISSING);
      case WRITTEN_SOLVED_MEMBER, ORPHAN_SOLVED_FILE, RESERVED_PATH_SPELLING ->
          List.of(Cause.NOT_ACCEPTED);
      case DOWNGRADE ->
          List.of(
              Cause.BLANK_REASON,
              Cause.DUPLICATE_CODE,
              Cause.NOT_DOWNGRADABLE,
              Cause.UNKNOWN_ELEMENT);
      case VIEW -> List.of(Cause.KERNEL_NAME);
      case CHOICE -> List.of(Cause.UNSUPPORTED_CHOICE);
      case SETTINGS_BLOCK ->
          List.of(Cause.AMBIGUOUS_GROUP, Cause.IN_LIBRARY, Cause.SEVERAL, Cause.UNKNOWN_GROUP);

      // The form of the design, and lowering and composing it.
      case OUTSIDE_BOUNDS, VIEW_OUTSIDE_BOUNDS -> List.of(Cause.OUTSIDE_BOUNDS);
      case OVERLAPPING_PROTECTIONS -> List.of(Cause.OVERLAP);
      case LOWERING ->
          List.of(
              Cause.COMPOSED_CHAIN,
              Cause.COMPOSED_UNSETTLED,
              Cause.CYCLE,
              Cause.DEPENDENCY,
              Cause.DUPLICATE_FEATURE,
              Cause.DUPLICATE_MARK,
              Cause.DUPLICATE_SLOT,
              Cause.FEATURE_TYPE,
              Cause.FOREIGN_ROLE,
              Cause.INVALID_PAYLOAD,
              Cause.INVERTED_RUN,
              Cause.MISSING_FEATURE,
              Cause.NO_GROUND,
              Cause.REFUSED,
              Cause.TERMINAL_INWARD,
              Cause.TERMINAL_OUTSIDE,
              Cause.UNDECLARED_DIRECTION,
              Cause.UNDECLARED_FEATURE,
              Cause.UNFIT_PATH,
              Cause.UNKNOWN_ANCHOR,
              Cause.UNKNOWN_GROUND,
              Cause.UNKNOWN_READ,
              Cause.UNKNOWN_SECTION,
              Cause.UNKNOWN_SLOT,
              Cause.UNSEEN_GROUND,
              Cause.UNSETTLED_FACET);
      case CONFLICT -> List.of(Cause.EARTH, Cause.ENVELOPE, Cause.STRUCTURE);
      case SOLVED_DATA -> List.of(Cause.ABSENT, Cause.INVALID, Cause.STALE);
      case SETTING -> List.of(Cause.MISSING_SETTING);

      // Physical rules, and rules that extensions add.
      case PHYSICAL_COMPONENT -> List.of(Cause.NEWLY_FLOATING);
      case PHYSICAL_FALLING -> List.of(Cause.FALLING);
      case PHYSICAL_LEAF -> List.of(Cause.DECAYING);
      case ORIGINAL_GRAVITY_ORDER -> List.of(Cause.FALLING_REMAINS, Cause.ORDER_CYCLE);
      case PHYSICAL_SEAM -> List.of(Cause.OPEN_SEAM);
      case PHYSICAL_MISSING_SEAM -> List.of(Cause.NO_SEAM);
      case PHYSICAL_SUPPORT -> List.of(Cause.UNMET_SUPPORT);
      case RULE_EXTENSION -> List.of(Cause.FAILED);

      // Planning cells, reading a plan, and the ownership index.
      case PLAN_CELLS ->
          List.of(
              Cause.BLOCK_ENTITY,
              Cause.CLAIMED,
              Cause.FIELD_TYPE,
              Cause.INVALID_STATE,
              Cause.LONE_HALF,
              Cause.NO_BLOCK_ENTITY,
              Cause.OUTSIDE_BOUNDS,
              Cause.PROTECTED,
              Cause.UNDECLARED_FIELD,
              Cause.UNKNOWN_CONTENT,
              Cause.UNLISTED_BLOCK);
      case PLAN_APPLY ->
          List.of(
              Cause.APPLIED,
              Cause.BLOCKING,
              Cause.CLAIMED,
              Cause.DIMENSION_PATH,
              Cause.EMPTY,
              Cause.OWNED,
              Cause.PROTECTED,
              Cause.RELEASED_SINCE,
              Cause.ROLE_CHANGED,
              Cause.STAGE_ORDER);
      case INDEX ->
          List.of(
              Cause.FINGERPRINT_MISMATCH,
              Cause.INCONSISTENT,
              Cause.INVALID_MEMBERS,
              Cause.INVALID_RECORDS,
              Cause.NOT_CANONICAL,
              Cause.PENDING,
              Cause.WRONG_FILES);
      case PLAN_SUPPORT -> List.of(Cause.UNWRITTEN_DEPENDENT);
      case INDEX_DRIFT ->
          List.of(Cause.EARLY_SNAPSHOT, Cause.UNREAD_RECORDS, Cause.UNRECONCILED, Cause.WRONG_PLAN);
      case PLAN_UNREADABLE ->
          List.of(
              Cause.AMBIGUOUS,
              Cause.FINGERPRINT_MISMATCH,
              Cause.INVALID_CELLS,
              Cause.INVALID_MEMBERS,
              Cause.INVALID_REPORTS,
              Cause.MISNAMED,
              Cause.UNKNOWN,
              Cause.WRONG_FILES);
      case PLAN_UNCHANGED -> List.of(Cause.NOTHING_WRITTEN, Cause.SETS_NO_CELLS);
      case PLAN_FILL_SKIPPED -> List.of(Cause.BLOCK_NOT_LISTED);
      case PLAN_STAGE -> List.of(Cause.UNIT_BYTES, Cause.UNIT_CELLS);
      case PLAN_POST ->
          List.of(Cause.UNKNOWN_NEIGHBOR, Cause.UNKNOWN_SHAPE, Cause.UNSETTLED_NEIGHBOR);
      case PLAN_MERGE -> List.of(Cause.BLOCK_ENTITY, Cause.NOT_BOOLEAN, Cause.UNKNOWN_PROPERTY);
      case PLAN_DOWNGRADE -> List.of(Cause.NOT_RAISED);

      // The sync server, and applying, rolling back and reconciling a plan.
      case APPLY_SERVER -> List.of(Cause.SAME_SERVER);
      case APPLY_SETTING ->
          List.of(
              Cause.BACKUP_SCHEDULE,
              Cause.FORCELOADED,
              Cause.RANDOM_TICK_SPEED,
              Cause.TILE_DROPS,
              Cause.TRANSACTION_ITEM_DROPS);
      case APPLY_ANSWER -> List.of(Cause.INVALID_MEMBERS, Cause.UNEXPECTED_STATUS);
      case APPLY_REFUSED ->
          List.of(
              Cause.BODY_TOO_LARGE,
              Cause.CHUNK_UNAVAILABLE,
              Cause.FAULT,
              Cause.INVALID_CELLS,
              Cause.INVALID_JSON,
              Cause.INVALID_MEMBERS,
              Cause.KEY_USED,
              Cause.NO_SCRATCH_BOX,
              Cause.OUTSIDE_SCRATCH_BOX,
              Cause.PROTECTED,
              Cause.REQUEST_EXPIRED,
              Cause.SCRATCH_REGION,
              Cause.TOO_MANY_CELLS,
              Cause.TOO_MANY_CHUNKS,
              Cause.TRANSACTION_ACTIVE,
              Cause.UNAUTHORIZED,
              Cause.UNKNOWN_DIMENSION);
      case APPLY_FAILED ->
          List.of(
              Cause.CHUNK_UNAVAILABLE,
              Cause.DURABILITY_STALLED,
              Cause.EXPECTATION_FAILED,
              Cause.FAULT,
              Cause.NEIGHBOR_UNAVAILABLE,
              Cause.NO_SAFE_POSITION,
              Cause.STOPPED,
              Cause.SUPPORT_REMOVED);
      case APPLY_RECEIPTS ->
          List.of(
              Cause.INCONSISTENT,
              Cause.INVALID_MEMBERS,
              Cause.MISNAMED,
              Cause.NOT_CANONICAL,
              Cause.WRONG_FILES);
      case ROLLBACK_RECEIPT ->
          List.of(
              Cause.ACCEPTED,
              Cause.CLAIMED,
              Cause.DEPENDENT,
              Cause.LATER_STAGE,
              Cause.LIVE_APPLY,
              Cause.NOT_APPLY,
              Cause.NOT_DONE,
              Cause.NOT_STAGED,
              Cause.OTHER_SERVER,
              Cause.ROLLED_BACK,
              Cause.TOUCHED,
              Cause.UNKNOWN,
              Cause.UNKNOWN_CONTENT);
      case CHECK_BUILD ->
          List.of(
              Cause.DESIGNS_CHANGED,
              Cause.EARLY_SNAPSHOT,
              Cause.NOT_APPLY,
              Cause.NOT_DONE,
              Cause.OTHER_DIMENSION,
              Cause.UNKNOWN,
              Cause.UNREAD_CELLS,
              Cause.WRONG_PLAN);
      case APPLY_GATE, ROLLBACK_GATE ->
          List.of(Cause.INVALID_RECORD, Cause.NO_RECORD, Cause.RENDER_CHANGED);
      case APPLY_PROTECTIONS -> List.of(Cause.INVALID_MEMBERS, Cause.MISSING, Cause.NOT_CANONICAL);
      case APPLY_FIDELITY ->
          List.of(
              Cause.DIFFERS,
              Cause.INVALID_RECORD,
              Cause.NO_FAMILY,
              Cause.NO_MOD_VERSION,
              Cause.NO_SCRATCH_BOX,
              Cause.NOT_RESTORED,
              Cause.NOT_WRITTEN,
              Cause.RUN_FAILED,
              Cause.SCRATCH_UNAVAILABLE,
              Cause.STALE_FAMILY);
      case APPLY_RECONCILE -> List.of(Cause.NOT_ENDED, Cause.NOT_EXPIRED, Cause.WRONG_PLAN);
      case APPLY_LIVE -> List.of(Cause.UNREADABLE);
      case SYNC_REFUSED ->
          List.of(
              Cause.BODY_TOO_LARGE,
              Cause.FAULT,
              Cause.INVALID_JSON,
              Cause.INVALID_MEMBERS,
              Cause.STALE_VERSION,
              Cause.TOO_MANY_CHUNKS,
              Cause.TRANSACTION_ACTIVE,
              Cause.UNAUTHORIZED,
              Cause.UNKNOWN_DIMENSION);
      case SYNC_ANSWER -> List.of(Cause.INVALID_CHUNKS, Cause.INVALID_MEMBERS, Cause.NOT_CANONICAL);
      case SYNC_STREAM ->
          List.of(
              Cause.FAULT,
              Cause.MISCOUNTED,
              Cause.MISORDERED,
              Cause.STOPPED,
              Cause.TRAILING,
              Cause.UNFINISHED);
      case SYNC_PROTOCOL -> List.of(Cause.TOO_NEW, Cause.TOO_OLD);

      // Rendering views of a plan, and the inspection record of a render.
      case RENDER_VIEW -> List.of(Cause.NO_CELLS);
      case RENDER_PLAN -> List.of(Cause.UNKNOWN_VIEW);
      case RENDER_ASSETS ->
          List.of(
              Cause.DUPLICATE_ENTRY,
              Cause.ENTRIES_TOO_LARGE,
              Cause.ENTRY_TOO_LARGE,
              Cause.MISSING,
              Cause.NOT_A_ZIP);
      case INSPECTION_NOTE -> List.of(Cause.MISSING);
      case SCENE_REQUEST ->
          List.of(
              Cause.DETAIL,
              Cause.LAYERS,
              Cause.MODEL_NUMBER,
              Cause.NO_DESIGN,
              Cause.REGION,
              Cause.STORE_IS_LINK,
              Cause.TOO_MANY_QUADS,
              Cause.TOO_MANY_TILES);
      case SCENE_PRUNE -> List.of(Cause.STORE_IS_LINK, Cause.UNKNOWN_KEEP);
      case ASSETS_BUILD ->
          List.of(
              Cause.DUPLICATE_ENTRY,
              Cause.ENTRIES_TOO_LARGE,
              Cause.ENTRY_TOO_LARGE,
              Cause.MISSING,
              Cause.NESTED_TOO_DEEP,
              Cause.NESTED_TOO_LARGE,
              Cause.NO_ASSETS,
              Cause.NO_VERSION,
              Cause.NOT_A_ZIP,
              Cause.OUTPUT_IS_INPUT,
              Cause.WRONG_GAME);

      // Stored files, servers, the lock, components, libraries and block packs.
      case SERVERS_FILE -> List.of(Cause.INVALID_MEMBERS, Cause.NOT_A_VALUE);
      case UNKNOWN_SERVER -> List.of(Cause.SITE_NOT_LISTED, Cause.UNKNOWN);
      case STORED_FILE ->
          List.of(
              Cause.AMBIGUOUS,
              Cause.INVALID_CHUNKS,
              Cause.INVALID_MEMBERS,
              Cause.MISNAMED,
              Cause.NOT_CANONICAL,
              Cause.OTHER_DIMENSION,
              Cause.UNKNOWN);
      case FAMILY -> List.of(Cause.DIFFERS, Cause.UNLISTED_BLOCK);
      case LOCK_FILE -> List.of(Cause.INVALID_MEMBERS, Cause.NOT_A_VALUE);
      case LOCK_COMPONENT ->
          List.of(
              Cause.CLASS_PATH,
              Cause.CRC_MISMATCH,
              Cause.DUPLICATE_CLASS,
              Cause.DUPLICATE_ENTRY,
              Cause.ENTRIES_TOO_LARGE,
              Cause.FINGERPRINT_MISMATCH,
              Cause.INVALID_ENTRY,
              Cause.INVALID_MANIFEST,
              Cause.INVALID_MEMBERS,
              Cause.MISSING,
              Cause.NAME_MISMATCH,
              Cause.NO_COMPONENT_FILE,
              Cause.NOT_A_CLASS,
              Cause.NOT_A_VALUE,
              Cause.NOT_A_ZIP,
              Cause.RESERVED_SEGMENT,
              Cause.RUN_DEPENDENT,
              Cause.SHADOWS_API,
              Cause.SHADOWS_COMPONENT,
              Cause.SHARED_SEGMENT,
              Cause.UNKNOWN_ENTRY,
              Cause.UNKNOWN_EXPORT,
              Cause.UNKNOWN_REQUIREMENT,
              Cause.UNLISTED_CLASS,
              Cause.UNLISTED_MEMBER,
              Cause.UNLISTED_SUPERTYPE,
              Cause.UNSUPPORTED_API,
              Cause.VERSIONED_CLASSES,
              Cause.WRONG_ID);
      case LOCK_PART -> List.of(Cause.MISSING_PART, Cause.UNDECLARED_PART);
      case AUTHORING_PART ->
          List.of(
              Cause.CLASS_PATH,
              Cause.CRC_MISMATCH,
              Cause.DUPLICATE_CLASS,
              Cause.DUPLICATE_ENTRY,
              Cause.ENTRIES_TOO_LARGE,
              Cause.INVALID_ENTRY,
              Cause.INVALID_MANIFEST,
              Cause.NAME_MISMATCH,
              Cause.NOT_A_ZIP,
              Cause.SHADOWS_API,
              Cause.SHADOWS_COMPONENT,
              Cause.UNKNOWN_ENTRY,
              Cause.UNKNOWN_EXPORT,
              Cause.UNSUPPORTED_API,
              Cause.VERSIONED_CLASSES);
      case LOCK_LIBRARY ->
          List.of(
              Cause.FINGERPRINT_MISMATCH,
              Cause.INVALID_MEMBERS,
              Cause.MISSING,
              Cause.NO_LIBRARY_FILE,
              Cause.NOT_A_FILE,
              Cause.NOT_A_VALUE,
              Cause.NOT_LOCKED);
      case REGISTRATION ->
          List.of(
              Cause.DUPLICATE,
              Cause.DUPLICATE_FEATURE,
              Cause.DUPLICATE_MEMBER,
              Cause.DUPLICATE_READ,
              Cause.DUPLICATE_REPORT,
              Cause.DUPLICATE_RULE,
              Cause.ELEMENT_FEATURE,
              Cause.EMPTY_SEAM,
              Cause.EMPTY_SUPPORT,
              Cause.KERNEL_NAME,
              Cause.NOT_ELEMENT_MEMBER,
              Cause.POSITIONS_FEATURE,
              Cause.RESERVED_MEMBER,
              Cause.UNKNOWN_KIND);
      case CONFIRM -> List.of(Cause.DIFFERS, Cause.UNKNOWN_CONTENT);
      case BLOCK_PACK_FILE -> List.of(Cause.INVALID_MEMBERS, Cause.NOT_A_VALUE);
      case BLOCK_PACK_FAMILY ->
          List.of(
              Cause.ASYMMETRIC_TRANSITION,
              Cause.EMPTY_DESIGN_SET,
              Cause.EMPTY_MERGE,
              Cause.MASKED_DESIGN_SET,
              Cause.MASKED_MERGE,
              Cause.OVERLAPPING_DESIGN_SET,
              Cause.PREDICTED_POST,
              Cause.REPEATED_MERGE,
              Cause.SHARED_FAMILY,
              Cause.UNLINED_POST,
              Cause.UNMASKED_CONNECTION,
              Cause.UNSAMPLED_DESIGN_SET);
      case ROLE -> List.of(Cause.DUPLICATE);
      case UNKNOWN_CODE -> List.of(Cause.UNKNOWN);
      case MEMBER_SHAPE ->
          List.of(
              Cause.CHOICE_FEATURE,
              Cause.RECORDS_FEATURE,
              Cause.ELEMENTS_FEATURE,
              Cause.INTEGERS_FEATURE,
              Cause.OPTIONAL_FEATURE,
              Cause.EMPTY_CHOICE,
              Cause.DUPLICATE_CHOICE,
              Cause.MALFORMED_CHOICE,
              Cause.EMPTY_RECORD,
              Cause.FIELD_TYPE,
              Cause.OPTIONAL_FIELD,
              Cause.DUPLICATE_FIELD,
              Cause.INVALID_MEMBER_DEFAULT,
              Cause.INVALID_MEMBER_PRESENTATION);
      case NUMBER_REGISTRATION -> List.of(Cause.NUMBER_FEATURE);
      case SETTINGS_REGISTRATION ->
          List.of(
              Cause.DATA_FILE_SETTING,
              Cause.DUPLICATE_GROUP,
              Cause.DUPLICATE_MEMBER,
              Cause.ELEMENT_SETTING);
      case MANIFEST ->
          List.of(
              Cause.INVALID_MEMBERS,
              Cause.MISNAMED,
              Cause.MISSING_TILE,
              Cause.NOT_CANONICAL,
              Cause.OVERLAP,
              Cause.TILE_DIFFERS,
              Cause.TILE_REFUSED,
              Cause.UNORDERED,
              Cause.WRONG_TICK);
      case ENVIRONMENT_UNREADABLE -> List.of(Cause.JOURNAL_UNREADABLE, Cause.PLAN_UNREADABLE);
      case ENVIRONMENT_BUSY ->
          List.of(Cause.FETCH_RUNNING, Cause.PLAN_RUNNING, Cause.PRUNE_RUNNING);
      case QUERY_SIZE -> List.of(Cause.TOO_LARGE);
      case SNAPSHOT_PRUNE -> List.of(Cause.STORE_IS_LINK);
      case SOLVE ->
          List.of(
              Cause.CANCELLED,
              Cause.INCOMPLETE_CAPTURE,
              Cause.LOCKED_LIBRARY,
              Cause.SOLVER_FAILED,
              Cause.STOPPED,
              Cause.UNKNOWN_ELEMENT,
              Cause.UNKNOWN_SOLVER,
              Cause.WRONG_KIND);
      case MISPLACED_SOLVER_STORE, ORPHAN_SOLVER_STORE -> List.of(Cause.NOT_ACCEPTED);
      case STALE_SOLVE -> List.of(Cause.AMBIGUOUS_SOLVER, Cause.CYCLE, Cause.NO_SOLVER);
      case DISTRIBUTION_INDEX ->
          List.of(
              Cause.BAD_SIGNATURE,
              Cause.CONFIG_INVALID_MEMBERS,
              Cause.CONFIG_NOT_A_VALUE,
              Cause.INVALID_MEMBERS,
              Cause.NOT_A_VALUE,
              Cause.TOO_LARGE,
              Cause.UNAVAILABLE,
              Cause.UNSIGNED);
      case DISTRIBUTION_COMPONENT ->
          List.of(
              Cause.FINGERPRINT_MISMATCH,
              Cause.LOCK_CHANGED,
              Cause.LOCKED,
              Cause.NOT_A_COMPONENT,
              Cause.UNAVAILABLE,
              Cause.UNKNOWN_COMPONENT,
              Cause.UNKNOWN_VERSION,
              Cause.WRONG_SIZE);
    };
  }

  /// Whether the catalog gives the code the severity `warning`, which never blocks a plan.
  public boolean warning() {
    return this == RENDER_VIEW
        || this == PLAN_DOWNGRADE
        || this == PLAN_UNCHANGED
        || this == PLAN_FILL_SKIPPED
        || this == APPLY_SETTING
        || this == APPLY_LIVE;
  }

  /// The causes the catalog gives the standing `pending`: a finding of the code with one of them
  /// waits for a solver result, and is neither an error nor a warning.
  public List<Cause> pendingCauses() {
    return this == SOLVED_DATA ? List.of(Cause.ABSENT, Cause.STALE) : List.of();
  }

  /// Whether the catalog marks the code `downgradable`, so a `downgrade` block can make a finding
  /// of it a warning.
  public boolean downgradable() {
    return this == PHYSICAL_SEAM || this == PHYSICAL_SUPPORT;
  }

  /// Whether the message names a member, a block type or an element, which a finding of this code
  /// then carries.
  boolean named() {
    return template.contains("{member}")
        || template.contains("{type}")
        || template.contains("{name}");
  }
}
