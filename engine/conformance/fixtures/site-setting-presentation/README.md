# Site setting presentation fixtures

Run the Engine registration and read cases and the language server replies from `engine/`.

```sh
./gradlew :engine:conformance --tests '*SiteSettingPresentationConformanceTest'
./gradlew :lsp:conformance --tests '*SiteSettingPresentationConformanceTest'
```

`base/components.json` is a data-only model of the components the sites use. Each entry holds
the component's kinds and, under `settings`, its group of settings, in the form of the member
presentation fixtures: `members` and `words` in declaration order, and `presentation` with the
display `groups` and the authored `facts` of each member. Numbers in facts are reduced exact
strings, integers are JSON integers and choices are design words.

A site case is one site. `site/` holds its design files: `site.ae` with the components it uses,
and the other files as written, `settings.ae` among them when the site has one. `requests.json`
records each request in order, as its `method` and exact `params`. A request may name `current`,
the editor's text of a file (or null for no file) that differs from the retained compile, to
show the stale check. `reads.json` records the typed reads a lowerer of an element makes.
`expected.json` holds the reply to each request, as JSON-RPC `result` or `error`, and the result
of each read, as `value` or `throws`. A choice read gives the word's index.

Replies use UTF-32 positions, compile 1 and a fixture snapshot id: the SHA-256, in hexadecimal,
of canonical JSON holding `files`, each design file's path and the fingerprint of its bytes in
code point order of the paths, `uses`, and `lock`, each used component's fingerprint of its
canonical `components.json` entry. A replay against a running engine substitutes the
checkpoint's own id.

The registration case records attempts to register `fixture.terrain` with one change to its
presentation each. An attempt names a kind or `settings`, and the presentation entries or
display groups it replaces. `order` says whether the kind or the group registers first.
`findings.txt` holds the finding of each refused attempt, in attempt order, as its code, cause,
jar and subject. An attempt with no line registers without a finding.

Review each expected reply, read and finding against the component declarations and
written site. Each `case.txt` cites the requirements exercised by its requests, reads
and registration attempts.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `ambiguous` | `R-SETTINGUI-8`, `R-SETTINGUI-9`, `R-SETTINGUI-11`, `R-SETTINGUI-14` | Two used components register one group with no block, in component id order, and a write or an omission gets `Ambiguous group`. |
| `append-line-feed` | `R-SETTINGUI-8`, `R-SETTINGUI-9`, `R-SETTINGUI-10` | A first write appends after an existing block that ends in a line feed. |
| `append-no-line-feed` | `R-SETTINGUI-10`, `R-SETTINGUI-12` | A batch appends after an existing block with no final line feed. |
| `no-block` | `R-SETTINGUI-4` to `R-SETTINGUI-13` | Defaults in effect, an inherited setting with no value, the opt-in values, first writes that create `settings.ae`, and the first-write refusals. |
| `registration` | `R-SETTINGUI-1`, `R-SETTINGUI-2`, `R-SETTINGUI-3` | The registration rules for coordinates, inheritance and the presentation of settings. |
| `written-block` | `R-SETTINGUI-4` to `R-SETTINGUI-9`, `R-SETTINGUI-12`, `R-SETTINGUI-13` | Written settings and members ahead of fallbacks, and a batch to a group that has a block. |
