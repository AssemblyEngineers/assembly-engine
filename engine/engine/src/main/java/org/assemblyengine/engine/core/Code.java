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
/// files and the component registry. The cause definitions follow the same families.
public enum Code {
  // Reading a file and the command line (AE1xxx).
  SYNTAX("AE1001", "The file cannot be read as the .ae language: {cause}."),
  NOT_CANONICAL("AE1002", "The file is not in canonical form."),
  COMMAND_LINE("AE1003", "The command line is not accepted: {cause}."),
  NUMBER_SYNTAX("AE1004", "The number cannot be read: {cause}."),

  // Binding the design files (AE2xxx).
  SITE_FILE("AE2001", "The original header site.ae must hold exactly one site block: {cause}."),
  BLOCK_TYPE("AE2002", "The {type} block is not accepted: {cause}."),
  MEMBER("AE2003", "The member {member} is {cause}."),
  VALUE("AE2004", "The value of {member} is not accepted: {cause}."),
  DUPLICATE_ELEMENT("AE2005", "Another block of the design files is also named {name}."),
  USES("AE2006", "The world cannot use the component {name}: {cause}."),
  HEADER("AE2007", "The header is not accepted: {cause}."),
  OWNS("AE2320", "The owns block for {name} cannot be used: {cause}."),
  DATA_FILE("AE2340", "The data file {name} cannot be used: {cause}."),
  WRITTEN_SOLVED_MEMBER(
      "AE2341",
      "Remove the {member} member from the design. Its solved file is found by element name."),
  ORPHAN_SOLVED_FILE(
      "AE2342",
      "Nothing declares the solved file {name}. If its element may already be built, put the"
          + " declaration back before you delete anything."),
  RESERVED_PATH_SPELLING("AE2343", "Reserved path spelling is invalid: {name}."),
  MEMBER_DEFAULT(
      "AE2344", "The default {name} of a member this element leaves out cannot be used: {cause}."),
  DOWNGRADE("AE2470", "The downgrade for {name} cannot be used: {cause}."),
  VIEW("AE2480", "The view {name} cannot be declared: {cause}."),
  PROTECTION("AE2490", "The protection {name} cannot be used: {cause}."),
  CHOICE("AE2500", "The value of {member} is not one of its choices: {cause}."),
  SETTINGS_BLOCK("AE2510", "The settings block {name} cannot be used: {cause}."),
  LOCAL_NAME("AE2520", "The name {name} cannot be used in this element: {cause}."),
  ELEMENT_REFERENCE("AE2530", "The element reference {name} cannot be used: {cause}."),
  OPEN_NAME("AE2540", "Nothing in the scope defines {name}."),
  KIT_ENTRY("AE2600", "The kit entry {name} cannot be used: {cause}."),
  KIT_BLOCK("AE2601", "The block {name} cannot be used in a kit: {cause}."),
  KIT_NAME("AE2602", "The kit does not declare {name}: {cause}."),
  KIT_SECTION("AE2603", "The section {name} cannot be used: {cause}."),
  KIT_PART("AE2604", "The part {name} of the kit cannot be used: {cause}."),
  KIT_SURFACE("AE2605", "The surface {name} cannot be used: {cause}."),
  TEMPLATE_INPUT("AE2700", "The template input cannot be used: {cause}."),
  TEMPLATE_TYPE("AE2701", "The template input has an invalid type: {cause}."),
  TEMPLATE_CYCLE("AE2702", "The template uses itself."),
  TEMPLATE_CALL("AE2703", "The template cannot be used here: {cause}."),
  TEMPLATE_ARGUMENT("AE2704", "The template argument cannot be used: {cause}."),
  TEMPLATE_VALUE("AE2705", "The supplied value does not meet the template's requirements."),
  TEMPLATE_OVERRIDE("AE2706", "The template already supplies this field or argument."),
  TEMPLATE_ROW("AE2707", "The row name conflicts with another name: {cause}."),
  TEMPLATE_LIMIT("AE2708", "The expansion exceeds a limit: {cause}."),
  TEMPLATE_EACH("AE2709", "This block cannot use `each`."),

  // The form of the design, and lowering and composing it (AE3xxx).
  OUTSIDE_BOUNDS("AE3001", "The element's box reaches outside the assembly's bounds."),
  VIEW_OUTSIDE_BOUNDS("AE3480", "The view's box reaches outside the assembly's bounds."),
  OVERLAPPING_PROTECTIONS(
      "AE3002", "The protection's box shares a cell with another protection's box."),
  LOWERING("AE3003", "{name} cannot be lowered: {cause}."),
  CONFLICT(
      "AE3004", "The element {name} and another element set one cell, and they conflict: {cause}."),
  SOLVED_DATA("AE3005", "The solved data for {name} is {cause}."),
  TAKEN_FROM_SOLVED(
      "AE3006",
      "{name} shares cells with another element, and the solved one written first loses them."),
  SETTING("AE3510", "An element cannot be lowered: {cause}: {member} is required."),

  // What the planned cells do to the world's physics, and rules that extensions add (AE4xxx).
  PHYSICAL_COMPONENT("AE4090", "The cells of {name} leave a component of blocks with no support."),
  PHYSICAL_FLOATING_BUILD("AE4091", "The cells of {name} leave a component of blocks in the air."),
  PHYSICAL_FALLING("AE4160", "The cells of {name} leave a falling block with nothing under it."),
  PHYSICAL_LEAF("AE4161", "The cells of {name} leave a leaf too far from a log."),
  ORIGINAL_GRAVITY_ORDER(
      "AE4162", "The cells of {name} cannot keep an original falling block supported: {cause}."),
  PHYSICAL_SEAM("AE4170", "The cells of {name} leave a seam with nothing to meet."),
  PHYSICAL_SUPPORT("AE4171", "The cells of {name} leave a cell with nothing to lean on."),
  PHYSICAL_MISSING_SEAM("AE4172", "{name} has a seam condition and no seam to test."),
  PHYSICAL_UNCARRIED_SPAN("AE4173", "No element carries this span of {name}."),
  PHYSICAL_EMPTY_SPAN("AE4174", "A span of {name} holds none of its cells."),
  PHYSICAL_SHARED_STRETCH("AE4175", "{name} carries the same stretch as another element."),
  RULE_EXTENSION("AE4360", "{name}"),
  RULE_FINISHED("AE4361", "{name}"),
  SHARED_EVIDENCE("AE4407", "Cannot verify the records at {name}."),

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
  PLAN_STILL_BUILT("AE5009", "{name} is gone from the design, but blocks it built still stand."),
  PLAN_STAGE("AE5260", "The plan cannot be split into stages with --stage {name}: {cause}."),
  PLAN_POST("AE5270", "The post of a wall {name} sets cannot be predicted: {cause}."),
  PLAN_UNDESCRIBED("AE5271", "The state of {name} cannot be predicted: {cause}."),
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
  APPLY_PROTECTIONS("AE6012", "The world's protections file cannot be used: {cause}."),
  APPLY_FIDELITY("AE6013", "The payload family {name} has not passed fidelity sampling: {cause}."),
  APPLY_RECONCILE("AE6014", "The receipt {name} cannot be reconciled: {cause}."),
  APPLY_LIVE("AE6015", "The live server {name} was not compared with the sandbox: {cause}."),
  ROLLBACK_GATE("AE6016", "The live rollback of {name} is refused: {cause}."),
  SYNC_STREAM("AE6017", "The stream of the server did not finish as asked: {cause}."),
  SYNC_PROTOCOL("AE6018", "The sync mod does not speak the protocol of this engine: {cause}."),
  APPLY_NOT_PUT_BACK(
      "AE6019", "The failed receipt {name} left cells that could not be put back: {cause}."),
  ROLLBACK_WATER(
      "AE6020",
      "Rollback failed at an air or running water write ({cause}). Check for a placed block or"
          + " source. Running water needs sync protocol 0.4.0 and the original apply on this"
          + " server."),
  ROLLBACK_FALLBACK(
      "AE6021",
      "Rollback uses exact expectations ({cause}). For no_record the server could not verify the"
          + " apply. For too_large the inverse with running water would exceed 64 MiB."),
  ROLLBACK_SOIL(
      "AE6022",
      "Rollback failed at an air or running water write ({cause}). Soil had turned, so water was"
          + " expected exactly as it was read. Run the rollback again."),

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
  LOCK_FILE("AE8005", "The lock file is not accepted: {cause}."),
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
      "AE8023", "The snapshots cannot be pruned while {name} runs in this world: {cause}."),
  QUERY_SIZE("AE8024", "The query {name} reads too many cells: {cause}."),
  SNAPSHOT_PRUNE("AE8025", "The snapshot store cannot be pruned: {cause}."),
  SOLVE("AE8026", "The solve for {name} cannot finish: {cause}."),
  MISPLACED_SOLVER_STORE("AE8027", "Move .ae/stores/{name}/ to data/stores/{name}/ by hand."),
  ORPHAN_SOLVER_STORE(
      "AE8028",
      "No element owns the solver store {name}. If the element may already be built, put the"
          + " declaration back before you delete anything."),
  STALE_SOLVE("AE8029", "The pending solves cannot run: {cause} for {name}."),
  COMPONENT_REMOVAL("AE8030", "The component {name} cannot be removed: {cause}."),
  TOOL_UPDATE("AE8031", "ae was not updated: {cause}."),
  UNKNOWN_KIND("AE8032", "No element kind here is named {name}.");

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
    return CodeCauses.of(this);
  }

  /// Whether the catalog gives the code the severity `warning`, which never blocks a plan.
  public boolean warning() {
    return this == OPEN_NAME
        || this == RENDER_VIEW
        || this == PLAN_DOWNGRADE
        || this == PLAN_UNCHANGED
        || this == PLAN_FILL_SKIPPED
        || this == PHYSICAL_FLOATING_BUILD
        || this == PHYSICAL_SHARED_STRETCH
        || this == TAKEN_FROM_SOLVED
        || this == APPLY_SETTING
        || this == ROLLBACK_FALLBACK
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
    return this == PHYSICAL_COMPONENT
        || this == PHYSICAL_SEAM
        || this == PHYSICAL_SUPPORT
        || this == PHYSICAL_UNCARRIED_SPAN
        || this == PLAN_STILL_BUILT;
  }

  /// Template messages depend on the particular call and the linked requirement.
  boolean templateFinding() {
    return text.startsWith("AE27");
  }

  /// Whether the message names a member, a block type or an element, which a finding of this code
  /// then carries.
  boolean named() {
    return template.contains("{member}")
        || template.contains("{type}")
        || template.contains("{name}");
  }
}
