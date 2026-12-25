# Picked elements and refusal texts

A tool that picks something often has to read it. A tool that picks a road needs the road's path to
say where its stations lie, and a tool that cannot take what was picked should be able to say why.
A session can ask for the picked elements themselves, and a refusal can carry a text.

## What a session is given

- `Session.pickElements(Name pick, List<Element> elements)` is a default method that calls
  `pick(pick, names)` with the names of the elements in the same order. A session that only has
  `pick` works as it did. [R-PICKED-1]
- The Engine calls `pickElements` for a pick request that passes its checks and whose every element
  it can hand over, with the elements in the order of the selection, in a list that cannot be
  changed. An empty selection gives an empty list. [R-PICKED-2]
- Each element is what `Tool.begin` gives for an element that a session edits: its name, its
  members, the defaults of its kind and of its component's settings, and its data files, all from
  the last compile that bound when the session began, which the session keeps. That compile can be
  older than the text of an element's file: a change that is not compiled yet, or that does not
  bind, is not seen, and neither is a change made while the session is open. Only the session's own
  file is compared with that compile, when the session opens, at each change and at commit, so a
  commit does not check the files of the picked elements. [R-PICKED-3]
- A session reads only the picked elements. An element that one of them names is still a name, and a
  read of its features or facets throws an `IllegalStateException`, as in `begin`. An element
  carries no class of a component. [R-PICKED-4]
- The checks of a pick come first and are as they were: the pick, the count, a repeated name, an
  unknown element and then a kind that the pick does not declare. A request that fails one of them
  calls no method of the session. [R-PICKED-5]

## When an element cannot be handed over

The captured site does not always hold what an element needs.

- A capture holds no authoring data when a finding keeps the whole site from lowering, such as a box
  outside the bounds or a kit with a finding. No element of such a site can be handed over, however
  sound it is itself. `ae/tool/begin` is refused there as `Content modified`, but `ae/tool/scratch`
  opens a session. [R-PICKED-6]
- A capture that holds authoring data still has elements that are never handed over, since
  `Tool.begin` is never given them either. One is an element of a kind of the kernel, such as
  `cells`, which a pick may still declare. Another is an element that a finding on it leaves
  incomplete: its kind reads the digest of the element that a member names, and the member names
  one that has no digest, such as a `cells` element, which the finding `unknown_read` says.
  [R-PICKED-7]
- When one element of a selection cannot be handed over, the Engine calls `pick` with the names of
  the whole selection and does not call `pickElements`. A session that needs the elements overrides
  `pickElements`. Its default `pick` then refuses, so the client gets `Input refused` and the session
  keeps its state. It may override `pick` as well, to refuse with a text of its own. A session that
  only has `pick` takes such a selection as it did. [R-PICKED-8]

## A refusal's text

- `ToolInputRefused(String text)` takes 1 to 200 code points with no line feed, carriage return or
  unpaired surrogate. It refuses any other text with an `IllegalArgumentException` and no text with
  a `NullPointerException`. It does not cut a text short. Such an exception that leaves a session's
  call ends the session with `tool_failure`, as any other does. [R-PICKED-9]
- A refusal with a text answers the request with the same code and message as one without, and its
  data has `text` beside the `pick`, `range` or `gesture` that it names. A refusal made with no text
  answers byte for byte as it did, with no `text`. See `refusedInput` in
  `serve-tool-session.schema.json`. [R-PICKED-10]
- The text is the tool's words. A client shows it as plain text and never reads it as markup, a
  link or a command. [R-PICKED-11]
- `pickElements` and the constructor with a text are in authoring API 0.2.7, which a part that uses
  either declares. [R-PICKED-12]

## Cases

From `engine/`, run `./gradlew :cli:conformance --tests '*ToolPickedElementsConformanceTest'`. Each
row of `cases.jsonl` has `id`, `requirements`, `kind`, `input` and `expected`, and the test matches
the row IDs to the table below before it replays them. `R-PICKED-11` is a rule for a client, so no
row shows it, and the authoring module's level test holds `R-PICKED-12`.

The kinds of rows are these:

- `text` gives one string to the constructor (`constructor`) and to the canonical JSON writer
  (`writer`). The string is `units`, its UTF-16 code units, or the units of `unit` written `count`
  times over. A row with neither gives no string. Each answer is `accepted` or the simple name of the
  exception thrown.
- `session` opens a tool of the `fixture.picked` component in a real worker, scratch when `scratch`
  is set and otherwise on the road `drawn` of `route.ae`, and runs its steps. A step with `write`
  replaces a file of the site, and a step with `compile` compiles the site again and hands the
  worker that compile, as a server does after a change. Neither has an answer. `expected` has one
  entry for each request, the opening one first: `called`, the methods of the tool that ran and
  what they were given, and then either `error`, or `picks` and `lines` when the reply has them.
  `picks` is each selection that is not empty, by the name of its pick, and a long one is its
  `count`, `first` and `last`. A request whose step has `fails` set fails the worker, and its
  answer has `failed` and how many messages were written. With `canonical` set, a refusal is given
  as the text of the whole reply. Every `Input refused` reply also passes `refusedInput`.

The tools are these. `names` overrides only `pick`. `elements` overrides only `pickElements`, gives
the path of the first picked road as the line of its range, and refuses a road named `own` with a
text. `both` does the same and also overrides `pick`, to refuse with a text. `bad` gives a text that
the constructor refuses.

The site variants are these. `whole` compiles without findings. `outside` also has a `cells` box
that leaves the bounds, and `broken_kit` also has a road whose kit file cannot be read. `unread`
also has a road `unread` whose `next` names the `cells` element. The road kind reads the digest of
the element that `next` names.

An element is written as its name and members between braces. `width` is read with the kind's
default, `lanes` with the component's setting, `edge` with the default data file, which is a file of
the locked library `fixture.halls`, and `surface` and `next` only when written. `feature` says that a read of the named element's feature was refused, and
`as-begun` that the picked element has the digest of the one `begin` was given.

| Case | What it verifies |
|---|---|
| `reads-the-path` | A tool reads a picked road's path and answers with its cells as a range line. |
| `as-begin-gives-it` | A picked element reads as the one `begin` was given, with the same digest. |
| `defaults-and-data-files` | A road that leaves members out has the kind's, the settings' and the data file's defaults. |
| `element-of-another-component` | An element of another component reads with its own component's settings. |
| `selection-order` | Elements come in the order of the selection. |
| `emptied` | An emptied pick gives an empty list, and the line goes. |
| `most-elements` | A selection of 64 elements is handed over. |
| `over-the-maximum` | A selection above the maximum is refused and calls nothing. |
| `under-the-minimum` | So is one below the minimum. |
| `undeclared-kind` | A cells element and an element of another kind are refused by a pick of roads. |
| `files-changed-after-begin` | Design and data files changed on disk after the session began are not seen. |
| `compiled-again-during-the-session` | After a second compile the session still reads its own, a removed element included, and a new one is unknown. |
| `compiled-again-after-begin` | So does a session that was begun on an element. |
| `element-that-a-lowerer-refuses` | A road that its lowerer refuses is still handed over. |
| `names-only-on-a-whole-site` | A session with only `pick` gets names. |
| `refused-with-a-text` | A text reaches the reply, and the selection stays. |
| `range-refused-with-a-text` | So does the text of a range's refusal. |
| `gesture-refused-with-a-text` | So does the text of a gesture's refusal. |
| `refused-without-a-text` | A refusal with no text answers as before, byte for byte. |
| `kernel-kind-names-only` | A selection with a cells element reaches `pick` as names. |
| `kernel-kind-elements-only` | A session with only `pickElements` refuses it and keeps its state. |
| `kernel-kind-both` | A session with both refuses it with its text. |
| `unread-element-names-only` | A selection with a road that a finding leaves incomplete reaches `pick` as names. |
| `unread-element-elements-only` | A session with only `pickElements` takes the sound road alone and refuses the selection with both. |
| `unread-element-both` | A session with both refuses the incomplete road with its text. |
| `begin-without-authoring-data` | A site whose capture has no authoring data refuses `begin`. |
| `no-authoring-data-names-only` | A scratch session with only `pick` takes a selection there as names. |
| `no-authoring-data-elements-only` | One with only `pickElements` refuses it. |
| `no-authoring-data-both` | One with both refuses it with its text. |
| `no-authoring-data-emptied` | An empty selection still gives an empty list. |
| `broken-kit-names-only` | A kit with a finding leaves no element to hand over, and `pick` gets names. |
| `broken-kit-elements-only` | A session with only `pickElements` refuses there. |
| `text-too-long` | A text of 201 code points fails the worker. |
| `text-with-a-line-break` | So does a text with a line feed. |
| `text-with-a-lone-surrogate` | So does a text with an unpaired surrogate. |
| `text-empty` | So does an empty text. |
| `one-code-point` | A text of one code point is taken. |
| `two-hundred-code-points` | So is one of 200. |
| `two-hundred-pairs` | 200 code points above the basic plane are 400 units and are taken. |
| `two-hundred-and-one` | 201 code points are refused. |
| `two-hundred-and-one-pairs` | So are 201 above the basic plane. |
| `tab` | A tab is taken. |
| `empty` | An empty text is refused. |
| `line-feed` | A line feed is refused. |
| `carriage-return` | So is a carriage return. |
| `lone-high-surrogate` | An unpaired high surrogate is refused, as the writer refuses it. |
| `lone-low-surrogate` | So is an unpaired low surrogate. |
| `surrogates-the-wrong-way-round` | So is a low surrogate before a high one. |
| `no-text` | No text is refused. |
