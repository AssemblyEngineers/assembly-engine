# Survey jobs

A survey is a job that starts from boxes in the world. It reads the stored snapshot, and proposes new
data files with new elements that use them. A person reviews the whole proposal, and accepts or
refuses it, as for a solve. Nothing is written before that.

## What a component registers

`AuthoringRegistry.survey` takes a `SurveyDeclaration` with a name, the settings the survey takes and
the callback.

- The names of a component's surveys are their own. A tool, a solver and a survey can share one.
  [R-SURVEY-1]
- A setting is a `Member` of type `INTEGER`, `NUMBER`, `CHOICE`, `RESOURCE_ID` or `NAME`, required or
  optional, with the presentation a member of a kind can have. A setting of type `NAME` is made with
  `Member.openName`. There are at most 32, no two of one name. `inherits`, `group`, `singular`,
  `footprint` and `closedWhen` have no meaning here and are refused. [R-SURVEY-2]

## What a survey reads

- `SurveyProblem.boxes()` gives the boxes of the request in its order, and `settings()` gives the
  settings as a `RecordValue`, so a missing optional setting and its default read as they do in a
  record. [R-SURVEY-3]
- `world()`, `defaultBlockState`, `bounds()`, `protections()` and `setting` give what a solver's
  `Problem` gives, from the same capture. A cell outside the boxes can be read. [R-SURVEY-4]
- `hasElement(Name)` and `hasDataFile(String)` say whether a name or a path is taken, so that a
  survey can stop with a reason of its own. A name is taken by any named block, a protection
  included. [R-SURVEY-5]
- Nothing a survey reads is recorded. What it proposes is ordinary design once it is accepted, and
  a later change of the world makes none of it stale. [R-SURVEY-6]
- `kitTakes(BlockState)` says whether a kit of the site may hold a block state. It is false exactly
  when a proposed kit that writes the state gets `AE2601` for it (`R-KIT-10` and `R-KIT-12` in
  `../kits/README.md`), judged under the registry and the block packs that the proposed kit is
  judged under. A state is judged as the kit's text would be, which names only the properties the
  state has. A null state throws `NullPointerException`, and a capture with no registry throws
  `IllegalStateException`, as `defaultBlockState` does. A survey that needs a block that no kit can
  hold stops with a reason of its own and a box, in place of a proposal that the Engine would
  refuse. [R-SURVEY-25]

## What a survey returns

A survey returns a `SurveyProposal` or a `Stopped`. A `SurveyProposal` has data files, new elements, a
summary, and stops that say what the survey was unsure of. It has at least one file or element.

- A `DataFile` has a path below `data/`, written as a data file member writes it, and its bytes. The
  limits are those of a solver's store: 1,024 files, 64 MiB for each and 256 MiB together.
  [R-SURVEY-7]
- A path is refused when, below `data/`, it is longer than 500 bytes of UTF-8, which is asked before
  its form; when it is not one that a data file member could name; when it is in `solved` or
  `stores`; when a name in it is longer than 200 bytes of UTF-8; or when a proposed or existing file
  has it. An open document that is not saved counts as an existing file. A path that differs from one
  of those only in letter case or in how its characters are composed (`R-SOLVEEDIT-19`) is refused
  too, and so is one that goes through a file or a link. An existing file is never overwritten. The
  limit of 500 is for a proposed file, and changes nothing about what a data file member can name.
  [R-SURVEY-8]
- A new element is a `NewElement` (`R-SOLVEEDIT-1`, and `R-SOLVEEDIT-2` with the survey's component in
  place of the solver's). One that names no design file goes in the file the request names. The site
  may have nothing of the same name, of whatever kind it is. A solve skips an element that is there
  already because it runs again, and a survey does not. A proposal has at most 1,024 new elements, no
  two of one name, and the limits of `R-SOLVEEDIT-20` hold. [R-SURVEY-9]
- A survey changes no element, protection or setting that the site has. [R-SURVEY-10]

## How the Engine checks a proposal

- The Engine prints the elements into the captured design files and binds the whole site with the
  proposed data files in place. The captured site has no finding of syntax, binding or form
  (`R-SURVEY-19`), so any such finding comes from the proposal and refuses it. An element that waits
  for a solve is not a finding here. [R-SURVEY-11]
- A proposed file whose path ends in `.aekit` is read as a kit whether or not an element names it, and
  a finding in it refuses the proposal. [R-SURVEY-12]
- A job ends `failed`, with nothing offered, when the callback throws or returns nothing, when its
  summary or the text of a stop is not valid Unicode, since JSON cannot hold it, or when the subject
  of a stop does not resolve in the site (`R-STOP-6`). A subject names an element that the site has,
  so a stop about a proposed element fails the job as `invalid stop subject`. Such a stop names the
  element in its text, or gives a box. All of these come before any check of the proposal.
  A refused proposal ends the job `failed` too, and the report's summary names the file or the
  element and says why. With several reasons it gives the first: the paths of data files in code
  point order, then the findings of kits by path, then the elements that cannot be printed in the
  order of the proposal, then the findings of the bound site in the order a solve's check gives
  them. A path that is not valid Unicode is not quoted. A job whose data file cannot be staged in its
  directory ends `failed` too, with the file's staged name in the summary, and the worker goes on.
  [R-SURVEY-13]

## Requests

- `ae/job/list` gives the surveys as `surveys`, beside `jobs`. It leaves the field out when the site's
  components register none. See `serve-jobs.schema.json`. [R-SURVEY-14]
- `ae/job/start` starts a survey when its parameters have `survey` in place of `solver` and `target`.
  Parameters with both `survey` and `solver` are invalid. Those of a survey are `component`,
  `survey`, 1 to 64 `boxes`, the `settings` by name, the `path` of the design file for new elements,
  and optionally `snapshot`. See `serve-survey-params.schema.json`. [R-SURVEY-15]
- `path` is a design file of the site, or a path at which the site could have one and has nothing. The
  rules of `R-SOLVEEDIT-19` hold for a file that would be new. `site.ae` and a file of a locked
  library are refused. [R-SURVEY-16]
- Refusals come in this order: `Invalid params` for the shape; `Compile stopped`; `Content modified`
  for the snapshot or an incomplete capture; `Unknown survey` with the name; `Invalid setting` with
  the name of the first setting, in code point order, that the survey does not declare, that has the
  wrong type or a value outside its limits, or that is required and missing; `Invalid path` with the
  path; and `Session open` while a tool session is open. `Compile stopped`, `Content modified` and
  `Session open` have the codes a solve gives them, and the others have -32602. [R-SURVEY-17]
- The name of a survey's job is a digest of the component, the survey, the boxes, the settings, the
  path, the snapshot and the session's number. A second start of a running one joins it. The order of
  the boxes counts and the order of the settings does not. A setting that is written with its default
  and one that is left out give different names. [R-SURVEY-18]
- A survey starts from the capture of a site that binds, as a solve does. Findings of lowering and of
  checks do not stop it, and neither does an element that waits for a solve. A site with a finding of
  binding or form, or in a kit, gives `Content modified`, since the Engine takes bounds, protections
  and the world only from a bound site. After a syntax finding the last bound capture stays in place,
  and a survey can start from it. A design file that has to change and has a syntax finding refuses
  the offer with `syntax`, which is asked of every design file of the offer before
  `content_modified` is. [R-SURVEY-19]
- Progress, cancel, discard and the refusal of tool requests while a job runs are those of a solve. A
  cancelled survey offers nothing, whatever it returns. [R-SURVEY-20]

## The offer

- `edit.documentChanges` holds one `dataFile` for each proposed file, in code point order of path,
  and then one `designFile` for each design file whose text changes (`R-SOLVEEDIT-12`). A `dataFile`
  has the `oldUri` of the staged file in the job's directory, the `newUri` it is to have, and the
  `fingerprint` of its bytes. [R-SURVEY-21]
- Asking for the result refuses with `content_modified` when the text of a design file that changes is
  no longer the captured one, or when a file to create exists. A file that the offer does not touch
  can have changed since, as `R-SOLVEEDIT-13` says for solves. [R-SURVEY-22]
- A client applies every entry or none, and checks each guard first (`R-SOLVEEDIT-14`). A `newUri`
  that exists refuses the offer. Refusing the offer writes nothing outside the job's directory.
  [R-SURVEY-23]
- The same boxes, settings, path, design and snapshot give the same offer, byte for byte, apart from
  the names of the job and its directory. A survey has no clock, no random state and no files of its
  own to read. [R-SURVEY-24]

## World offers

The request names the initialized assembly and gives its default design path relative to
the world. The survey sees assembly-local paths and names. The world offer adds one last
entry, `surveyGuard`, with `version: 1`, the job and a fingerprint. The job retains
`survey.json`, a canonical proof of the original request, capture, open documents,
layout, report and checked proposal, including the fingerprints of the printed designs.
The fingerprint covers canonical JSON with the
proof's fingerprint and the complete result before adding the guard. It includes the
ordered edits, staged byte fingerprints and effective versions of touched documents.

Submit the single complete offer and current open buffers to `ae check-solve` under
the acceptance exclusion. The command checks the retained proof, the current world
and assembly, staged bytes and the same destination and design preconditions as a site.
It replays the text edits on the touched designs and checks the resulting fingerprints.
The original capture identifies the survey. Changes to settings, a newer capture and
edits to unrelated designs leave the offer eligible. The command neither runs the
surveyor nor writes files. A missing, duplicate, foreign, misplaced or unknown condition
refuses the entire offer. [R-SURVEY-26]

## Cases

`SurveyJobsConformanceTest` of the CLI runs each case through `ae serve` as a saved site, in the
shape of the `solve-design-edits` fixtures. A `survey ID NAME` line of `kinds.txt` asks for a
fixture survey, and `survey.txt` says what it reads and proposes, with the bytes of its data files
under `proposed/`. A `families ID JSON` line makes a component a block pack with that
`families.json`, and a `kit_query` line has its component ask for the authoring API that has
`kitTakes`. `data/` and `designs/` hold the other files of the site. `run.txt` lists the steps
and what each gave, where `use` swaps the file that the survey follows, `second` starts a second
server beside the first, and `begin` and `close` open and cancel a session of the fixture's tool. A
client in the tests applies an offer, checks each guard first and refuses an offer with a kind of
entry it does not know, and `after/` holds the files that accepting leaves.

```sh
./gradlew :cli:conformance --tests '*SurveyJobsConformanceTest'
```

| Case | Requirements |
|---|---|
| `accepted` | `R-SURVEY-2`, `R-SURVEY-3`, `R-SURVEY-5`, `R-SURVEY-9`, `R-SURVEY-11`, `R-SURVEY-14`, `R-SURVEY-21`, `R-SURVEY-23`, `R-SURVEY-24` |
| `cancelled` | `R-SURVEY-20` |
| `changed` | `R-SURVEY-19`, `R-SURVEY-22`, `R-SURVEY-23` |
| `kit-blocks` | `R-SURVEY-12`, `R-SURVEY-13`, `R-SURVEY-25` |
| `no-surveys` | `R-SURVEY-14`, `R-SURVEY-17` |
| `outcomes` | `R-SURVEY-4`, `R-SURVEY-13` |
| `reads` | `R-SURVEY-4`, `R-SURVEY-5`, `R-SURVEY-8`, `R-SURVEY-20` |
| `refused-elements` | `R-SURVEY-5`, `R-SURVEY-9`, `R-SURVEY-11`, `R-SURVEY-13` |
| `refused-kits` | `R-SURVEY-12`, `R-SURVEY-13` |
| `refused-paths` | `R-SURVEY-8`, `R-SURVEY-13` |
| `requests` | `R-SURVEY-15`, `R-SURVEY-16`, `R-SURVEY-17`, `R-SURVEY-18` |
| `session` | `R-SURVEY-1`, `R-SURVEY-17`, `R-SURVEY-20` |
| `unbound` | `R-SURVEY-19` |
| `unstaged` | `R-SURVEY-13` |

No case stops a compile, so the `Compile stopped` of `R-SURVEY-17` has none.

`AuthoringApiTest` checks what registering a survey refuses (`R-SURVEY-2`) and how many files,
bytes and elements a proposal holds (`R-SURVEY-7`, `R-SURVEY-9`), and `RegistrationTest` what the
engine refuses of a survey's presentation. `SiteDirectoryTest` checks a path through a link, and a
name or a path that is too long (`R-SURVEY-8`). `SolveJobTest` checks each text of an outcome that
is not valid Unicode (`R-SURVEY-13`), and `WorkerKitBlocksTest` what `kitTakes` throws for a capture
with no registry and for a null state (`R-SURVEY-25`), which no case can reach: each case's server
starts with a stored registry.
