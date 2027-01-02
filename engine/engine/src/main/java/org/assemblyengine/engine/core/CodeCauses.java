package org.assemblyengine.engine.core;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// The catalog's ordered cause vocabulary for each engine code. Each code belongs to exactly one
/// family. A duplicate or missing definition is a broken engine invariant.
final class CodeCauses {
  private static final Map<Code, List<Cause>> BY_CODE = definitions();

  private CodeCauses() {}

  static List<Cause> of(Code code) {
    return Objects.requireNonNull(BY_CODE.get(code));
  }

  /// Assembles the families once, publishing only a complete, immutable vocabulary.
  private static Map<Code, List<Cause>> definitions() {
    var definitions = new EnumMap<Code, List<Cause>>(Code.class);
    reading(definitions);
    binding(definitions);
    kits(definitions);
    lowering(definitions);
    physicalRules(definitions);
    planning(definitions);
    sync(definitions);
    transactions(definitions);
    receipts(definitions);
    rendering(definitions);
    environment(definitions);
    lockedInputs(definitions);
    registration(definitions);
    distribution(definitions);
    solves(definitions);
    tool(definitions);
    for (Code code : Code.values()) {
      if (!definitions.containsKey(code)) {
        throw new EngineFault(
            "finding-cause-definition", "Missing causes for " + code.text() + ".");
      }
    }
    return Map.copyOf(definitions);
  }

  /// Registers each code exactly once, preserving the supplied order in its immutable list.
  private static void define(Map<Code, List<Cause>> definitions, Code code, Cause... causes) {
    if (causes.length == 0 || definitions.putIfAbsent(code, List.of(causes)) != null) {
      throw new EngineFault(
          "finding-cause-definition", "Empty or repeated causes for " + code.text() + ".");
    }
  }

  /// The file and command line readers report what prevents parsing.
  private static void reading(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.SYNTAX,
        Cause.INTEGER_OUT_OF_RANGE,
        Cause.INVALID_ENCODING,
        Cause.NESTED_TOO_DEEP,
        Cause.UNEXPECTED_CHARACTER,
        Cause.UNEXPECTED_END);
    define(definitions, Code.NOT_CANONICAL, Cause.NOT_CANONICAL);
    define(definitions, Code.NUMBER_SYNTAX, Cause.NUMBER_OUT_OF_RANGE, Cause.ZERO_DENOMINATOR);
    define(
        definitions,
        Code.COMMAND_LINE,
        Cause.INVALID_VALUE,
        Cause.MISSING_COMMAND,
        Cause.MISSING_OPTION,
        Cause.UNEXPECTED_ARGUMENT,
        Cause.UNKNOWN_COMMAND,
        Cause.UNKNOWN_OPTION);
  }

  /// Binding checks what the design files declare before lowering.
  private static void binding(Map<Code, List<Cause>> definitions) {
    define(
        definitions, Code.SITE_FILE, Cause.MISSING, Cause.NO_SITE_BLOCK, Cause.SEVERAL_SITE_BLOCKS);
    define(definitions, Code.BLOCK_TYPE, Cause.AMBIGUOUS, Cause.NOT_ACCEPTED);
    define(definitions, Code.MEMBER, Cause.DUPLICATE, Cause.MISSING, Cause.UNKNOWN);
    define(
        definitions,
        Code.VALUE,
        Cause.INVERTED_BOX,
        Cause.MALFORMED_ELEMENT_NAME,
        Cause.MALFORMED_RESOURCE_ID,
        Cause.MALFORMED_SLOT_NAME,
        Cause.QUOTED_WORD,
        Cause.UNSUPPORTED_ADOPTION,
        Cause.UNSUPPORTED_LANGUAGE,
        Cause.UNSUPPORTED_LOOK,
        Cause.WRONG_TYPE);
    define(definitions, Code.DUPLICATE_ELEMENT, Cause.DUPLICATE_NAME);
    define(definitions, Code.USES, Cause.DUPLICATE, Cause.NOT_LOCKED);
    define(
        definitions,
        Code.HEADER,
        Cause.DIRECTORY_MISMATCH,
        Cause.MALFORMED_COMPONENT_ID,
        Cause.MISSING_BLOCK,
        Cause.REPEATED_BLOCK,
        Cause.UNSUPPORTED_FORMAT);
    define(
        definitions,
        Code.OWNS,
        Cause.DUPLICATE_ROLE,
        Cause.NO_ROLES,
        Cause.SEVERAL,
        Cause.UNKNOWN_ELEMENT,
        Cause.UNKNOWN_ROLE);
    define(
        definitions,
        Code.DATA_FILE,
        Cause.MALFORMED_PATH,
        Cause.MISSING,
        Cause.NOT_A_KIT,
        Cause.UNLOCKED_LIBRARY,
        Cause.UNREADABLE_KIT);
    define(definitions, Code.WRITTEN_SOLVED_MEMBER, Cause.NOT_ACCEPTED);
    define(definitions, Code.ORPHAN_SOLVED_FILE, Cause.NOT_ACCEPTED);
    define(definitions, Code.RESERVED_PATH_SPELLING, Cause.NOT_ACCEPTED);
    define(
        definitions,
        Code.MEMBER_DEFAULT,
        Cause.MISSING,
        Cause.UNKNOWN_ELEMENT,
        Cause.UNLOCKED_LIBRARY,
        Cause.UNREADABLE_KIT);
    define(
        definitions,
        Code.DOWNGRADE,
        Cause.BLANK_REASON,
        Cause.DUPLICATE_CODE,
        Cause.NOT_DOWNGRADABLE,
        Cause.UNKNOWN_ELEMENT);
    define(definitions, Code.VIEW, Cause.KERNEL_NAME);
    define(
        definitions, Code.PROTECTION, Cause.DUPLICATE_NAME, Cause.NO_NAMES, Cause.UNKNOWN_ELEMENT);
    define(definitions, Code.CHOICE, Cause.UNSUPPORTED_CHOICE);
    define(
        definitions,
        Code.SETTINGS_BLOCK,
        Cause.AMBIGUOUS_GROUP,
        Cause.IN_LIBRARY,
        Cause.SEVERAL,
        Cause.UNKNOWN_GROUP);
    define(definitions, Code.LOCAL_NAME, Cause.DUPLICATE_NAME, Cause.UNDEFINED_NAME);
    define(definitions, Code.ELEMENT_REFERENCE, Cause.UNKNOWN_ELEMENT, Cause.WRONG_KIND);
    define(definitions, Code.OPEN_NAME, Cause.UNDEFINED_NAME);
  }

  /// Reading a kit file checks its entries, blocks, names and grids.
  private static void kits(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.KIT_ENTRY,
        Cause.DUPLICATE_NAME,
        Cause.NO_KIT,
        Cause.SEVERAL,
        Cause.UNKNOWN_ENTRY,
        Cause.UNSUPPORTED_VERSION);
    define(
        definitions,
        Code.KIT_BLOCK,
        Cause.INVALID_STATE,
        Cause.MALFORMED_BLOCK,
        Cause.UNDESCRIBED_STATE,
        Cause.UNLISTED_BLOCK);
    define(
        definitions,
        Code.KIT_NAME,
        Cause.UNDECLARED_LETTER,
        Cause.UNDECLARED_PART,
        Cause.UNDECLARED_ROLE);
    define(
        definitions,
        Code.KIT_SECTION,
        Cause.EMPTY_GRID,
        Cause.INVALID_BAY,
        Cause.OUTSIDE_GRID,
        Cause.ROW_LENGTH);
    define(definitions, Code.KIT_PART, Cause.DUPLICATE_CELL, Cause.ELSE_LOOP);
    define(
        definitions,
        Code.KIT_SURFACE,
        Cause.DUPLICATE_HEIGHT,
        Cause.DUPLICATE_STATE,
        Cause.EMPTY_SURFACE,
        Cause.INVALID_HEIGHT,
        Cause.INVALID_REQUEST);
    define(
        definitions,
        Code.TEMPLATE_INPUT,
        Cause.DUPLICATE_INPUT,
        Cause.UNKNOWN_INPUT,
        Cause.UNUSED_INPUT);
    define(definitions, Code.TEMPLATE_TYPE, Cause.CONFLICT, Cause.INVALID_DEFAULT);
    define(definitions, Code.TEMPLATE_CYCLE, Cause.CYCLE);
    define(definitions, Code.TEMPLATE_CALL, Cause.UNKNOWN_TEMPLATE, Cause.WRONG_TYPE);
    define(
        definitions, Code.TEMPLATE_ARGUMENT, Cause.DUPLICATE, Cause.MISSING, Cause.UNKNOWN_INPUT);
    define(definitions, Code.TEMPLATE_VALUE, Cause.WRONG_TYPE);
    define(definitions, Code.TEMPLATE_OVERRIDE, Cause.DUPLICATE);
    define(definitions, Code.TEMPLATE_ROW, Cause.DUPLICATE_NAME, Cause.DUPLICATE_ELEMENT);
    define(definitions, Code.TEMPLATE_LIMIT, Cause.LIMIT);
    define(definitions, Code.TEMPLATE_EACH, Cause.NOT_ACCEPTED);
  }

  /// Lowering and composition check the resolved form, reads and intersections of elements.
  private static void lowering(Map<Code, List<Cause>> definitions) {
    define(definitions, Code.OUTSIDE_BOUNDS, Cause.OUTSIDE_BOUNDS);
    define(definitions, Code.VIEW_OUTSIDE_BOUNDS, Cause.OUTSIDE_BOUNDS);
    define(definitions, Code.OVERLAPPING_PROTECTIONS, Cause.OVERLAP);
    define(
        definitions,
        Code.LOWERING,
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
        Cause.MALFORMED_PROPERTY,
        Cause.MALFORMED_REPORT,
        Cause.MALFORMED_RESOURCE_ID,
        Cause.MALFORMED_TAG,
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
    define(definitions, Code.CONFLICT, Cause.EARTH, Cause.ENVELOPE, Cause.STRUCTURE);
    define(definitions, Code.SOLVED_DATA, Cause.ABSENT, Cause.INVALID, Cause.STALE);
    define(definitions, Code.TAKEN_FROM_SOLVED, Cause.TAKEN_FROM_SOLVED);
    define(definitions, Code.SETTING, Cause.MISSING_SETTING);
  }

  /// Physical and extension rules judge the planned change.
  private static void physicalRules(Map<Code, List<Cause>> definitions) {
    define(definitions, Code.PHYSICAL_COMPONENT, Cause.NEWLY_FLOATING);
    define(definitions, Code.PHYSICAL_FLOATING_BUILD, Cause.BUILT_IN_AIR);
    define(definitions, Code.PHYSICAL_FALLING, Cause.FALLING);
    define(definitions, Code.PHYSICAL_LEAF, Cause.DECAYING);
    define(definitions, Code.ORIGINAL_GRAVITY_ORDER, Cause.FALLING_REMAINS, Cause.ORDER_CYCLE);
    define(definitions, Code.PHYSICAL_SEAM, Cause.OPEN_SEAM);
    define(definitions, Code.PHYSICAL_MISSING_SEAM, Cause.NO_SEAM);
    define(definitions, Code.PHYSICAL_SUPPORT, Cause.UNMET_SUPPORT);
    define(definitions, Code.PHYSICAL_UNCARRIED_SPAN, Cause.UNCARRIED);
    define(definitions, Code.PHYSICAL_EMPTY_SPAN, Cause.NO_CELLS);
    define(definitions, Code.PHYSICAL_SHARED_STRETCH, Cause.SHARED_STRETCH);
    define(definitions, Code.RULE_EXTENSION, Cause.FAILED);
    define(definitions, Code.RULE_FINISHED, Cause.FAILED, Cause.UNKNOWN_CONTENT);
    define(definitions, Code.SHARED_EVIDENCE, Cause.INVALID_RECORD);
  }

  /// The plan and the ownership index describe the changes the engine may send.
  private static void planning(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.PLAN_CELLS,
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
    define(
        definitions,
        Code.PLAN_APPLY,
        Cause.APPLIED,
        Cause.BLOCKING,
        Cause.CLAIMED,
        Cause.DIMENSION_PATH,
        Cause.EMPTY,
        Cause.OWNED,
        Cause.PROTECTED,
        Cause.RELEASED_SINCE,
        Cause.ROLE_CHANGED,
        Cause.STAGE_ORDER,
        Cause.STAGE_SUPPORT_CHANGED,
        Cause.STAGE_SUPPORT_UNKNOWN);
    define(
        definitions,
        Code.INDEX,
        Cause.FINGERPRINT_MISMATCH,
        Cause.INCONSISTENT,
        Cause.INVALID_MEMBERS,
        Cause.INVALID_RECORDS,
        Cause.NOT_CANONICAL,
        Cause.PENDING,
        Cause.WRONG_FILES);
    define(definitions, Code.PLAN_SUPPORT, Cause.UNWRITTEN_DEPENDENT);
    define(
        definitions,
        Code.INDEX_DRIFT,
        Cause.EARLY_SNAPSHOT,
        Cause.UNREAD_RECORDS,
        Cause.UNRECONCILED,
        Cause.WRONG_PLAN);
    define(
        definitions,
        Code.PLAN_UNREADABLE,
        Cause.AMBIGUOUS,
        Cause.FINGERPRINT_MISMATCH,
        Cause.INVALID_CELLS,
        Cause.INVALID_MEMBERS,
        Cause.INVALID_REPORTS,
        Cause.MISNAMED,
        Cause.UNKNOWN,
        Cause.WRONG_FILES);
    define(definitions, Code.PLAN_UNCHANGED, Cause.NOTHING_WRITTEN, Cause.SETS_NO_CELLS);
    define(definitions, Code.PLAN_FILL_SKIPPED, Cause.BLOCK_NOT_LISTED);
    define(definitions, Code.PLAN_STILL_BUILT, Cause.BLOCKS_STAND);
    define(definitions, Code.PLAN_STAGE, Cause.UNIT_BYTES, Cause.UNIT_CELLS);
    define(
        definitions,
        Code.PLAN_POST,
        Cause.UNKNOWN_NEIGHBOR,
        Cause.UNKNOWN_SHAPE,
        Cause.UNSETTLED_NEIGHBOR);
    define(definitions, Code.PLAN_UNDESCRIBED, Cause.UNDESCRIBED_STATE);
    define(
        definitions,
        Code.PLAN_MERGE,
        Cause.BLOCK_ENTITY,
        Cause.NOT_BOOLEAN,
        Cause.UNKNOWN_PROPERTY);
    define(definitions, Code.PLAN_DOWNGRADE, Cause.NOT_RAISED);
  }

  /// Sync findings cover request, response, stream and protocol validity.
  private static void sync(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.SYNC_REFUSED,
        Cause.BODY_TOO_LARGE,
        Cause.FAULT,
        Cause.INVALID_JSON,
        Cause.INVALID_MEMBERS,
        Cause.STALE_VERSION,
        Cause.TOO_MANY_CHUNKS,
        Cause.TRANSACTION_ACTIVE,
        Cause.UNAUTHORIZED,
        Cause.UNKNOWN_DIMENSION);
    define(
        definitions,
        Code.SYNC_ANSWER,
        Cause.INVALID_CHUNKS,
        Cause.INVALID_MEMBERS,
        Cause.NOT_CANONICAL);
    define(
        definitions,
        Code.SYNC_STREAM,
        Cause.FAULT,
        Cause.MISCOUNTED,
        Cause.MISORDERED,
        Cause.STOPPED,
        Cause.TRAILING,
        Cause.UNFINISHED);
    define(definitions, Code.SYNC_PROTOCOL, Cause.TOO_NEW, Cause.TOO_OLD);
  }

  /// Transaction findings distinguish refusal before execution from failure during execution.
  private static void transactions(Map<Code, List<Cause>> definitions) {
    define(definitions, Code.APPLY_SERVER, Cause.SAME_SERVER);
    define(
        definitions,
        Code.APPLY_SETTING,
        Cause.BACKUP_SCHEDULE,
        Cause.FORCELOADED,
        Cause.PROTOCOL,
        Cause.RANDOM_TICK_SPEED,
        Cause.TILE_DROPS,
        Cause.TRANSACTION_ITEM_DROPS);
    define(definitions, Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, Cause.UNEXPECTED_STATUS);
    define(
        definitions,
        Code.APPLY_REFUSED,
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
    define(
        definitions,
        Code.APPLY_FAILED,
        Cause.CHUNK_UNAVAILABLE,
        Cause.DURABILITY_STALLED,
        Cause.EXPECTATION_FAILED,
        Cause.FAULT,
        Cause.NEIGHBOR_UNAVAILABLE,
        Cause.NO_SAFE_POSITION,
        Cause.STOPPED,
        Cause.SUPPORT_REMOVED);
    define(
        definitions, Code.APPLY_GATE, Cause.INVALID_RECORD, Cause.NO_RECORD, Cause.RENDER_CHANGED);
    define(
        definitions,
        Code.ROLLBACK_GATE,
        Cause.INVALID_RECORD,
        Cause.NO_RECORD,
        Cause.RENDER_CHANGED);
    define(
        definitions,
        Code.APPLY_PROTECTIONS,
        Cause.INVALID_MEMBERS,
        Cause.MISSING,
        Cause.NOT_CANONICAL);
    define(
        definitions,
        Code.APPLY_FIDELITY,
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
    define(definitions, Code.APPLY_LIVE, Cause.UNREADABLE);
  }

  /// Receipts constrain rollback, checking and reconciliation after a transaction.
  private static void receipts(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.APPLY_RECEIPTS,
        Cause.INCONSISTENT,
        Cause.INVALID_MEMBERS,
        Cause.MISNAMED,
        Cause.NOT_CANONICAL,
        Cause.WRONG_FILES);
    define(
        definitions,
        Code.ROLLBACK_RECEIPT,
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
    define(
        definitions,
        Code.CHECK_BUILD,
        Cause.DESIGNS_CHANGED,
        Cause.EARLY_SNAPSHOT,
        Cause.NOT_APPLY,
        Cause.NOT_DONE,
        Cause.OTHER_DIMENSION,
        Cause.UNKNOWN,
        Cause.UNREAD_CELLS,
        Cause.WRONG_PLAN);
    define(definitions, Code.APPLY_RECONCILE, Cause.NOT_ENDED, Cause.NOT_EXPIRED, Cause.WRONG_PLAN);
    define(definitions, Code.APPLY_NOT_PUT_BACK, Cause.CHANGED);
    define(definitions, Code.ROLLBACK_WATER, Cause.CHANGED, Cause.NO_RECORD, Cause.TOO_OLD);
    define(definitions, Code.ROLLBACK_FALLBACK, Cause.NO_RECORD, Cause.TOO_LARGE);
    define(definitions, Code.ROLLBACK_SOIL, Cause.CHANGED);
  }

  /// The renderer and scene store use the plan, view and assets to produce an inspection.
  private static void rendering(Map<Code, List<Cause>> definitions) {
    define(definitions, Code.RENDER_VIEW, Cause.NO_CELLS);
    define(definitions, Code.RENDER_PLAN, Cause.RENDERS_BROKEN, Cause.UNKNOWN_VIEW);
    define(
        definitions,
        Code.RENDER_ASSETS,
        Cause.DUPLICATE_ENTRY,
        Cause.ENTRIES_TOO_LARGE,
        Cause.ENTRY_TOO_LARGE,
        Cause.MISSING,
        Cause.NOT_A_ZIP);
    define(definitions, Code.INSPECTION_NOTE, Cause.MISSING);
    define(
        definitions,
        Code.SCENE_REQUEST,
        Cause.DETAIL,
        Cause.LAYERS,
        Cause.MODEL_NUMBER,
        Cause.NO_DESIGN,
        Cause.REGION,
        Cause.STORE_IS_LINK,
        Cause.TOO_MANY_QUADS,
        Cause.TOO_MANY_TILES);
    define(definitions, Code.SCENE_PRUNE, Cause.STORE_IS_LINK, Cause.UNKNOWN_KEEP);
    define(
        definitions,
        Code.ASSETS_BUILD,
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
  }

  /// Environment findings describe the availability and validity of the site's stored inputs.
  private static void environment(Map<Code, List<Cause>> definitions) {
    define(definitions, Code.SERVERS_FILE, Cause.INVALID_MEMBERS, Cause.NOT_A_VALUE);
    define(definitions, Code.UNKNOWN_SERVER, Cause.SITE_NOT_LISTED, Cause.UNKNOWN);
    define(
        definitions,
        Code.STORED_FILE,
        Cause.AMBIGUOUS,
        Cause.INVALID_CHUNKS,
        Cause.INVALID_MEMBERS,
        Cause.MISNAMED,
        Cause.NOT_CANONICAL,
        Cause.OTHER_DIMENSION,
        Cause.UNKNOWN);
    define(definitions, Code.FAMILY, Cause.DIFFERS, Cause.UNLISTED_BLOCK);
    define(definitions, Code.CONFIRM, Cause.DIFFERS, Cause.UNKNOWN_CONTENT);
    define(definitions, Code.UNKNOWN_CODE, Cause.UNKNOWN);
    define(
        definitions,
        Code.MANIFEST,
        Cause.INVALID_MEMBERS,
        Cause.MISNAMED,
        Cause.MISSING_TILE,
        Cause.NOT_CANONICAL,
        Cause.OVERLAP,
        Cause.TILE_DIFFERS,
        Cause.TILE_REFUSED,
        Cause.UNORDERED,
        Cause.WRONG_TICK);
    define(
        definitions, Code.ENVIRONMENT_UNREADABLE, Cause.JOURNAL_UNREADABLE, Cause.PLAN_UNREADABLE);
    define(
        definitions,
        Code.ENVIRONMENT_BUSY,
        Cause.FETCH_RUNNING,
        Cause.PLAN_RUNNING,
        Cause.PRUNE_RUNNING);
    define(definitions, Code.QUERY_SIZE, Cause.TOO_LARGE);
    define(definitions, Code.SNAPSHOT_PRUNE, Cause.STORE_IS_LINK);
  }

  /// Locked inputs must agree with their declarations before they can contribute to a compile.
  private static void lockedInputs(Map<Code, List<Cause>> definitions) {
    define(definitions, Code.LOCK_FILE, Cause.INVALID_MEMBERS, Cause.NOT_A_VALUE);
    define(
        definitions,
        Code.LOCK_COMPONENT,
        Cause.CLASS_PATH,
        Cause.CONSUMER_TOO_OLD,
        Cause.CRC_MISMATCH,
        Cause.DUPLICATE_CLASS,
        Cause.DUPLICATE_ENTRY,
        Cause.ENTRIES_TOO_LARGE,
        Cause.FINGERPRINT_MISMATCH,
        Cause.INVALID_ENTRY,
        Cause.INVALID_MANIFEST,
        Cause.INVALID_MEMBERS,
        Cause.INVALID_PROVIDER_FLOOR,
        Cause.MISSING,
        Cause.NAME_MISMATCH,
        Cause.NO_COMPONENT_FILE,
        Cause.NOT_A_CLASS,
        Cause.NOT_A_VALUE,
        Cause.NOT_A_ZIP,
        Cause.PROVIDER_TOO_OLD,
        Cause.RESERVED_SEGMENT,
        Cause.RUN_DEPENDENT,
        Cause.SHADOWS_API,
        Cause.SHADOWS_COMPONENT,
        Cause.SHARED_SEGMENT,
        Cause.UNKNOWN_ENTRY,
        Cause.UNKNOWN_EXPORT,
        Cause.UNKNOWN_REQUIREMENT,
        Cause.UNVERIFIABLE_RELEASE,
        Cause.UNLISTED_CLASS,
        Cause.UNLISTED_MEMBER,
        Cause.UNLISTED_SUPERTYPE,
        Cause.UNSUPPORTED_API,
        Cause.VERSIONED_CLASSES,
        Cause.WRONG_ID);
    define(definitions, Code.LOCK_PART, Cause.MISSING_PART, Cause.UNDECLARED_PART);
    define(
        definitions,
        Code.AUTHORING_PART,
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
        Cause.SOCKET_DUPLICATE,
        Cause.SOCKET_EARLY,
        Cause.SOCKET_MISMATCH,
        Cause.SOCKET_MISSING,
        Cause.SOCKET_OWNER,
        Cause.SOCKET_REQUIREMENT,
        Cause.SOCKET_TYPE,
        Cause.SOCKET_WORD,
        Cause.UNKNOWN_ENTRY,
        Cause.UNKNOWN_EXPORT,
        Cause.UNSUPPORTED_API,
        Cause.VERSIONED_CLASSES);
    define(
        definitions,
        Code.LOCK_LIBRARY,
        Cause.FINGERPRINT_MISMATCH,
        Cause.INVALID_MEMBERS,
        Cause.MISSING,
        Cause.NO_LIBRARY_FILE,
        Cause.NOT_A_FILE,
        Cause.NOT_A_VALUE,
        Cause.NOT_LOCKED);
  }

  /// Registration checks what extensions and block packs contribute to the engine.
  private static void registration(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.REGISTRATION,
        Cause.ASPECT_MEMBER_TYPE,
        Cause.ASPECT_OWNER,
        Cause.DUPLICATE,
        Cause.DUPLICATE_ASPECT,
        Cause.DUPLICATE_ASPECT_CLAIM,
        Cause.DUPLICATE_ASPECT_MEMBER,
        Cause.DUPLICATE_FEATURE,
        Cause.DUPLICATE_MEMBER,
        Cause.DUPLICATE_READ,
        Cause.DUPLICATE_REPORT,
        Cause.DUPLICATE_RULE,
        Cause.DUPLICATE_TAKE_OUT,
        Cause.DUPLICATE_TAKE_OUT_ROLE,
        Cause.ELEMENT_FEATURE,
        Cause.EMPTY_ASPECT,
        Cause.EMPTY_SEAM,
        Cause.EMPTY_SUPPORT,
        Cause.EMPTY_TAKE_OUT,
        Cause.INVALID_NESTED_BLOCK,
        Cause.KERNEL_NAME,
        Cause.MALFORMED_BLOCK,
        Cause.MISSING_ASPECT_MEMBER,
        Cause.MISSING_ASPECT_REQUIREMENT,
        Cause.NOT_ELEMENT_MEMBER,
        Cause.POSITIONS_FEATURE,
        Cause.RESERVED_MEMBER,
        Cause.SOCKET_DUPLICATE,
        Cause.SOCKET_EARLY,
        Cause.SOCKET_MISSING,
        Cause.SOCKET_OWNER,
        Cause.SOCKET_REQUIREMENT,
        Cause.SOCKET_TYPE,
        Cause.SOCKET_WORD,
        Cause.UNKNOWN_ASPECT,
        Cause.UNKNOWN_KIND,
        Cause.UNKNOWN_TAKE_OUT_MEMBER,
        Cause.UNKNOWN_TAKE_OUT_ROLE);
    blockPacks(definitions);
  }

  /// The checks for block packs and the other registration checks have their own codes.
  private static void blockPacks(Map<Code, List<Cause>> definitions) {
    define(definitions, Code.BLOCK_PACK_FILE, Cause.INVALID_MEMBERS, Cause.NOT_A_VALUE);
    define(
        definitions,
        Code.BLOCK_PACK_FAMILY,
        Cause.ASYMMETRIC_TRANSITION,
        Cause.EMPTY_DESIGN_SET,
        Cause.EMPTY_MERGE,
        Cause.MASKED_DESIGN_SET,
        Cause.MASKED_MERGE,
        Cause.OVERLAPPING_DESIGN_SET,
        Cause.PREDICTED_CORNER,
        Cause.PREDICTED_POST,
        Cause.REPEATED_MERGE,
        Cause.SHARED_FAMILY,
        Cause.UNLINED_POST,
        Cause.UNMASKED_CONNECTION,
        Cause.UNSAMPLED_DESIGN_SET);
    define(definitions, Code.ROLE, Cause.DUPLICATE);
    define(
        definitions,
        Code.MEMBER_SHAPE,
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
        Cause.INVALID_MEMBER_PRESENTATION,
        Cause.DATA_FILE_FEATURE,
        Cause.NAME_FEATURE,
        Cause.UNDEFINED_SCOPE,
        Cause.INVALID_PEER_PLACE,
        Cause.INVALID_VALUE_DECLARATION);
    define(definitions, Code.NUMBER_REGISTRATION, Cause.NUMBER_FEATURE);
    define(
        definitions,
        Code.SETTINGS_REGISTRATION,
        Cause.DATA_FILE_SETTING,
        Cause.DUPLICATE_GROUP,
        Cause.DUPLICATE_MEMBER,
        Cause.ELEMENT_SETTING,
        Cause.NAME_SETTING);
  }

  /// Distribution checks both the signed index and the selected component.
  private static void distribution(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.DISTRIBUTION_INDEX,
        Cause.BAD_SIGNATURE,
        Cause.CONFIG_INVALID_MEMBERS,
        Cause.CONFIG_NOT_A_VALUE,
        Cause.INVALID_MEMBERS,
        Cause.NOT_A_VALUE,
        Cause.TOO_LARGE,
        Cause.UNAVAILABLE,
        Cause.UNSIGNED);
    define(
        definitions,
        Code.DISTRIBUTION_COMPONENT,
        Cause.FINGERPRINT_MISMATCH,
        Cause.LIBRARY_LOCKED,
        Cause.LOCK_CHANGED,
        Cause.LOCKED,
        Cause.NOT_A_COMPONENT,
        Cause.UNAVAILABLE,
        Cause.UNKNOWN_COMPONENT,
        Cause.UNKNOWN_VERSION,
        Cause.WRONG_SIZE);
    define(
        definitions,
        Code.COMPONENT_REMOVAL,
        Cause.BUILT,
        Cause.LIBRARY_LOCKED,
        Cause.LOCK_CHANGED,
        Cause.REQUIRED,
        Cause.UNKNOWN_COMPONENT,
        Cause.USED);
  }

  /// Solver findings cover admission, execution and retained solver data.
  private static void solves(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.SOLVE,
        Cause.CANCELLED,
        Cause.INCOMPLETE_CAPTURE,
        Cause.LOCKED_LIBRARY,
        Cause.SOLVER_FAILED,
        Cause.STOPPED,
        Cause.UNKNOWN_ELEMENT,
        Cause.UNKNOWN_SOLVER,
        Cause.WRONG_KIND);
    define(definitions, Code.MISPLACED_SOLVER_STORE, Cause.NOT_ACCEPTED);
    define(definitions, Code.ORPHAN_SOLVER_STORE, Cause.NOT_ACCEPTED);
    define(definitions, Code.STALE_SOLVE, Cause.AMBIGUOUS_SOLVER, Cause.CYCLE, Cause.NO_SOLVER);
  }

  /// Findings about the installed tool itself, which no world has a part in.
  private static void tool(Map<Code, List<Cause>> definitions) {
    define(
        definitions,
        Code.TOOL_UPDATE,
        Cause.HOMEBREW,
        Cause.NO_ANSWER,
        Cause.NO_TERMINAL,
        Cause.NOT_INSTALLED,
        Cause.OTHER_COPY);
  }
}
