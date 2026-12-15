# Canonical JSON fixtures

These conformance fixtures cover canonical JSON. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

| Kind | A case is a directory holding |
|---|---|
| `values/<case>/` | `input`, a JSON text (RFC 8259) of a value in any layout, which may be left out; `canonical`, that value's canonical bytes; and `fingerprint.txt`, the fingerprint of those bytes with no final newline |
| `refuse/<case>/` | `input`, bytes a reader of canonical JSON refuses |
| `refuse-fingerprint/<case>/` | `fingerprint.txt`, text a reader of fingerprints refuses |

`input` and `canonical` are each one file: `.json` holds the bytes themselves, and `.hex` holds them
as pairs of lowercase hexadecimal digits separated by spaces or line feeds, for bytes an editor
would not keep. A value case may leave `input` out, and its input is then `canonical` itself.

A conformance test runs every case of every kind:

- a value case: reading `canonical` gives a value, writing that value gives `canonical` again, and
  the fingerprint of `canonical` is `fingerprint.txt`, which a reader of fingerprints accepts; a
  writer test may build its value from `input`;
- a refusal: reading `input` refuses it;
- a fingerprint refusal: reading `fingerprint.txt` as a fingerprint refuses it.

The `canonicalJsonFixtures` task checks each case with a separate reference reader and writer.
It checks that the tables below list exactly the case directories, that each row cites IDs
in [`contracts/canonical-json.ids`](../../../../contracts/canonical-json.ids), and that each
refusal fails at the stage its row names. It fails when a kind has no cases. The tables and
golden files describe behavior, and the ID list supplies the allowed keys for the tables.

## Writer input

For `R-JSON-6`, `CanonicalJson.write` takes a sealed `JsonValue`. The value constructors
enforce the rules before writing. `ValueRulesTest` verifies that a lone surrogate is
rejected in a string or object key. `JsonInteger` takes a signed 64-bit `long`, so an
integer outside that range cannot be supplied as a value. `CanonicalJsonWriterTest`
checks the bytes at both endpoints. Run from `engine/` with the
[shared fixture setup](../README.md#run-the-families-locally).

```sh
./gradlew :canonical-json:test --tests '*ValueRulesTest' --tests '*CanonicalJsonWriterTest'
```

## Values

| Case | Requirements | What it shows |
|---|---|---|
| `literals` | `R-JSON-8`, `R-JSON-12`, `R-JSON-16` | `true`, `false` and `null` in an array |
| `top-level-string` | `R-JSON-7`, `R-JSON-10`, `R-JSON-16` | A string alone is a value, and the whitespace around it goes |
| `integers` | `R-JSON-1`, `R-JSON-9`, `R-JSON-16` | Zero, `-0` read as zero, signs, and both ends of the range |
| `key-order` | `R-JSON-13`, `R-JSON-14`, `R-JSON-16` | The empty key first, uppercase before lowercase, a prefix before longer keys |
| `key-order-code-points` | `R-JSON-11`, `R-JSON-14`, `R-JSON-16` | Keys above U+007F in code point order, U+FF61 before U+1F600, written unescaped |
| `key-order-before-escaping` | `R-JSON-10`, `R-JSON-14`, `R-JSON-16` | Keys ordered by their code points, not by their escaped bytes |
| `nested` | `R-JSON-12`, `R-JSON-13`, `R-JSON-16` | Keys ordered at every level, array order kept, empty array and object |
| `string-escapes` | `R-JSON-10`, `R-JSON-16` | Every code point the escape table lists |
| `string-unescaped` | `R-JSON-11`, `R-JSON-16` | `/`, U+007F, U+00E9, U+2028, U+2029 and U+1F600 written as raw UTF-8 |
| `no-normalization` | `R-JSON-3`, `R-JSON-14`, `R-JSON-16` | U+00E9 and U+0065 U+0301 stay distinct, as strings and as keys |
| `noncharacters` | `R-JSON-11`, `R-JSON-15`, `R-JSON-16` | U+FDD0, U+FFFE, U+FFFF and U+10FFFF are values, written as raw UTF-8, though I-JSON refuses them |
| `depth-512` | `R-JSON-4`, `R-JSON-16` | Arrays nested to depth 512, the deepest a value may be |
| `depth-512-objects` | `R-JSON-4`, `R-JSON-16` | Objects nested to depth 512 |
| `document` | `R-JSON-7`, `R-JSON-13`, `R-JSON-16`, `R-FINGERPRINT-1`, `R-FINGERPRINT-2`, `R-FINGERPRINT-3` | An indented document of the usual shape, which is no format's schema |

## Refusals

| Case | Refused at | Requirements | What it shows |
|---|---|---|---|
| `utf8-invalid-byte` | `utf-8` | `R-JSON-11`, `R-JSON-15` | The byte FF in a string |
| `utf8-overlong` | `utf-8` | `R-JSON-11`, `R-JSON-15` | `/` in an overlong two-byte form |
| `utf8-encoded-surrogate` | `utf-8` | `R-JSON-2`, `R-JSON-15` | U+D800 encoded as three bytes |
| `utf8-above-u10ffff` | `utf-8` | `R-JSON-11`, `R-JSON-15` | A four-byte sequence above U+10FFFF |
| `utf8-cut-off` | `utf-8` | `R-JSON-11`, `R-JSON-15` | A three-byte sequence with its last byte missing |
| `empty` | `json` | `R-JSON-15` | No bytes at all |
| `byte-order-mark` | `json` | `R-JSON-7`, `R-JSON-15` | A byte order mark before `null` |
| `trailing-comma` | `json` | `R-JSON-12`, `R-JSON-15` | A comma after the last element |
| `leading-zero` | `json` | `R-JSON-9`, `R-JSON-15` | `01` |
| `plus-sign` | `json` | `R-JSON-9`, `R-JSON-15` | `+1` |
| `raw-control-in-string` | `json` | `R-JSON-10`, `R-JSON-15` | A raw tab inside a string |
| `two-values` | `json` | `R-JSON-7`, `R-JSON-15` | Two objects one after the other |
| `fraction` | `value` | `R-JSON-9`, `R-JSON-15` | `1.5` |
| `integral-fraction` | `value` | `R-JSON-9`, `R-JSON-15` | `1.0`, which is whole but has a fraction |
| `exponent` | `value` | `R-JSON-9`, `R-JSON-15` | `1e2`, which is whole but has an exponent |
| `above-range` | `value` | `R-JSON-1`, `R-JSON-15` | One more than the largest integer |
| `below-range` | `value` | `R-JSON-1`, `R-JSON-15` | One less than the smallest integer |
| `lone-high-surrogate` | `value` | `R-JSON-2`, `R-JSON-15` | `\ud800` with no low surrogate after it |
| `lone-low-surrogate` | `value` | `R-JSON-2`, `R-JSON-15` | `\udc00` with no high surrogate before it |
| `reversed-surrogates` | `value` | `R-JSON-2`, `R-JSON-15` | A low surrogate escape before a high one, so neither is paired |
| `duplicate-key` | `value` | `R-JSON-3`, `R-JSON-15` | One key twice |
| `duplicate-key-escaped` | `value` | `R-JSON-3`, `R-JSON-15` | `a` and `\u0061`, the same key written two ways |
| `lone-surrogate-key` | `value` | `R-JSON-2`, `R-JSON-15` | `\ud800` as a key |
| `depth-513` | `value` | `R-JSON-4`, `R-JSON-15` | Arrays nested one deeper than a value may be |
| `depth-513-objects` | `value` | `R-JSON-4`, `R-JSON-15` | Objects nested one deeper than a value may be |
| `space-between-tokens` | `canonical` | `R-JSON-7`, `R-JSON-15` | A space after a comma |
| `leading-space` | `canonical` | `R-JSON-7`, `R-JSON-15` | A space before the value |
| `final-newline` | `canonical` | `R-JSON-7`, `R-JSON-15` | A line feed after the value |
| `crlf` | `canonical` | `R-JSON-7`, `R-JSON-15` | A carriage return and line feed between elements |
| `tab` | `canonical` | `R-JSON-7`, `R-JSON-15` | A tab inside an object |
| `negative-zero` | `canonical` | `R-JSON-9`, `R-JSON-15` | `-0`, which is the integer 0 |
| `keys-out-of-order` | `canonical` | `R-JSON-14`, `R-JSON-15` | `b` before `a` |
| `keys-in-utf16-order` | `canonical` | `R-JSON-14`, `R-JSON-15` | U+1F600 before U+FF61, the order RFC 8785 gives |
| `keys-in-escaped-order` | `canonical` | `R-JSON-14`, `R-JSON-15` | `A` before `\n`, the order of the escaped bytes |
| `escaped-solidus` | `canonical` | `R-JSON-11`, `R-JSON-15` | `\/` |
| `escaped-ascii` | `canonical` | `R-JSON-11`, `R-JSON-15` | `\u0041` for `A` |
| `escaped-non-ascii` | `canonical` | `R-JSON-11`, `R-JSON-15` | `\u00e9` for U+00E9 |
| `escaped-surrogate-pair` | `canonical` | `R-JSON-11`, `R-JSON-15` | `\ud83d\ude00` for U+1F600 |
| `escaped-del` | `canonical` | `R-JSON-11`, `R-JSON-15` | `\u007f` for U+007F |
| `long-form-escape` | `canonical` | `R-JSON-10`, `R-JSON-15` | `\u000a` where the table gives `\n` |
| `uppercase-hex-escape` | `canonical` | `R-JSON-10`, `R-JSON-15` | `\u001F` where the table gives `\u001f` |

## Fingerprint refusals

| Case | Requirements | What it shows |
|---|---|---|
| `uppercase-digits` | `R-FINGERPRINT-1`, `R-FINGERPRINT-3` | Uppercase hexadecimal digits |
| `uppercase-prefix` | `R-FINGERPRINT-1`, `R-FINGERPRINT-3` | `SHA256:` |
| `no-prefix` | `R-FINGERPRINT-1`, `R-FINGERPRINT-3` | The digits alone |
| `other-prefix` | `R-FINGERPRINT-1`, `R-FINGERPRINT-3` | `sha-256:` |
| `too-short` | `R-FINGERPRINT-1`, `R-FINGERPRINT-3` | 63 digits |
| `too-long` | `R-FINGERPRINT-1`, `R-FINGERPRINT-3` | 65 digits |
| `final-newline` | `R-FINGERPRINT-3` | A line feed after the digits |
| `space-after-colon` | `R-FINGERPRINT-1`, `R-FINGERPRINT-3` | A space between `sha256:` and the digits |
