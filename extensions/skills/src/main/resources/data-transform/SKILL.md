---
name: data-transform
description: Clean, convert or count records in text files; process large inputs and build a verified output file in batches.
license: Apache-2.0
metadata:
  helix.built-in-version: "1"

---
# Data transform

1. State the input schema, output schema, row or byte bounds, and treatment of missing values.
2. Prefer a pure deterministic transform. Use `code_javascript_run` only
   through its normal ToolCall and approval path.
For frequency counts of strings, read `scripts/count-values.js` with `skills_read_resource` on this
selected Skill. Inspect the complete UTF-8 content. Use that source as `code` followed on a new
line by `return valueCounts.count(input);`; pass the string array as `input`. No imports or eval.
3. Keep source data outside generated code when possible and never embed secrets.
4. Validate counts, types, and representative edge cases before reporting success.
5. If the required runtime is unavailable, explain the gap instead of inventing output.

## When a text file exceeds one tool call
In isolated JS the bridge returns an object. For ordinary UTF-8 text, one window can read
a whole small output or a substantial part of the source. For example:
```js
const r = hilex.call('read', {path, offset, maxBytes: 128 * 1024});
if (r.status !== 'SUCCEEDED') throw Error(JSON.stringify(r));
const {text, nextOffset, eof} = r.output;
```
The outer script tool serializes what you return in `result`. Inside the script, consume
`text` directly and keep only counts or checks in the return value. Use the first window
as data. For heavily escaped text, size windows smaller so each encoded reply fits within
256 KiB. Follow `nextOffset` to `eof` and carry incomplete records across windows. Combine small
transformed records into one write per batch. Allow space for transform expansion;
keep data inside the script and return only progress, not the whole transformed text.

Create the output with `write(path,content)` for the first block. For each later block,
in the same script invocation `read` the destination with `maxBytes:1,includeSha256:true`,
check its size against the last verified receipt, then `write` with `append:true`.
Append preserves the block verbatim, including line endings (32 MiB total limit).
Advance the saved input offset only after verified output; if interrupted, inspect the
destination before retrying. Validate the transformation while you have the expected records.
Compare a finished file with the expected content in one read when it fits the bridge.
For larger outputs, compare a known expected whole-file digest with the `sha256` from
`read(path,maxBytes:1,includeSha256:true)`, or check all required properties in one paged pass.
