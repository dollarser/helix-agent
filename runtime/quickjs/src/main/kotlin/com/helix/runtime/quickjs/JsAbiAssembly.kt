package com.helix.runtime.quickjs

import java.nio.charset.StandardCharsets

/** Builds the single-use script and the owner-thread accessor for its settled JSON document. */
object JsAbiAssembly {
    /** IIFE parameter that receives the host-encoded input literal. */
    const val INPUT_PARAM_NAME: String = "__helixInputJson"

    /**
     * Prefix of every user-code error surfaced through the wrapper. The prefix is
     * guaranteed non-blank (the wrapper rethrows a string, never a blank), which is
     * what eliminates the raw-mode empty-message OOM ambiguity.
     */
    const val ERROR_PREFIX: String = "helixMain threw: "

    /**
     * Stable marker the service recognizes to reclassify a JS error as
     * [JsExecutionStatus.OUTPUT_LIMIT] (the wrapper's own bound check).
     */
    const val OUTPUT_LIMIT_MARKER: String = "helix output limit exceeded: "

    /**
     * Engine marker for a circular result: `JSON.stringify` of a cyclic structure
     * throws this TypeError at the wrapper's stringify step (outside the user-error
     * try/catch, so it is NOT prefixed). The service reclassifies it as
     * [JsExecutionStatus.OUTPUT_LIMIT], preserving the HXA-051 "result not
     * JSON-encodable" semantics.
     *
     * Device-pinned by HXA-054 against the Zipline 1.27.0 / QuickJS 2021-03-27
     * build (both API 29 and API 36): the engine message is the bare `circular
     * reference` — the V8 phrasing "Converting circular structure to JSON" does
     * NOT exist in the QuickJS binary (verified by binary string inspection and by
     * the instrumented circular-result test). HXA-052's V8-phrased constant was a
     * never-device-verified assumption; this is the pinned fact.
     */
    const val CIRCULAR_RESULT_MARKER: String = "circular reference"

    /**
     * The IIFE argument literal: the unquoted JS literal `null` when there is no
     * input (`JSON.parse(null)` coerces to the string `"null"` and parses to JSON
     * null), otherwise the host-encoded string literal of the validated JSON text.
     * Callers must have validated [inputJsonUtf8] as a JSON document already.
     */
    fun inputLiteral(inputJsonUtf8: ByteArray?): String =
        if (inputJsonUtf8 == null || inputJsonUtf8.isEmpty()) {
            "null"
        } else {
            JsInputLiteral.encode(String(inputJsonUtf8, StandardCharsets.UTF_8))
        }

    /**
     * Assembles the full program: wrapper skeleton + [userSource] (verbatim, as the
     * `helixMain` body) + [inputLiteral] + the numeric output threshold
     * [maxOutputBytes].
     *
     * [userSource] is inserted between its own newline boundaries, so a trailing
     * `// comment` without a newline cannot swallow the closing brace (the body is
     * newline-delimited on both sides). A source whose syntax breaks the assembly
     * (unterminated literal, stray brace, backslash continuation) fails CLOSED as a
     * JS syntax error at parse time — nothing executes.
     */
    fun build(
        userSource: String,
        inputLiteral: String,
        maxOutputBytes: Int,
    ): String {
        val prefix =
            "const __helixReadResult = ((task, arg) => {\n" +
                "  let document = null, failed = false, failure;\n" +
                "  (async () => {\n" +
                "    try { document = await task(arg); }\n" +
                "    catch (e) { failed = true; failure = e; }\n" +
                "  })();\n" +
                "  return () => { if (failed) throw failure; return document; };\n" +
                "})(async ($INPUT_PARAM_NAME) => {\n" +
                "  \"use strict\";\n" +
                "  const stringify = JSON.stringify;\n" +
                "  const input = JSON.parse(${INPUT_PARAM_NAME});\n" +
                "\n" +
                "  async function helixMain() {\n"
        val wrapperLines = prefix.count { it == '\n' }
        val sourceLines = userSource.lineSequence().count() + userSource.count { it == '\u2028' || it == '\u2029' }
        return prefix + userSource +
            "\n  }\n" +
            "\n" +
            "  let value;\n" +
            "  try {\n" +
            "    value = await helixMain();\n" +
            "  } catch (e) {\n" +
            "    if (e === null) throw e;\n" +
            "    let m;\n" +
            "    try {\n" +
            "      m = (e !== null && e !== undefined && e.message !== undefined && e.message !== \"\") ? " +
            "String(e.message) : String(e);\n" +
            "    } catch (_) {\n" +
            "      m = \"\";\n" +
            "    }\n" +
            "    if (m === \"\") throw e;\n" +
            "    try {\n" +
            "      const frame = typeof e.stack === 'string' && /\\(helix\\.js:(\\d+)\\)/.exec(e.stack);\n" +
            "      const line = frame && frame[1] - $wrapperLines;\n" +
            "      const name = e.name;\n" +
            "      if (typeof name === 'string' && /^[A-Za-z]+Error$|^Error$/.test(name) " +
            "&& name !== m) m = name + ': ' + m;\n" +
            "      if (line >= 1 && line <= $sourceLines) m = 'script line ' + line + ': ' + m;\n" +
            "    } catch (_) {}\n" +
            "    throw \"helixMain threw: \" + m;\n" +
            "  }\n" +
            "\n" +
            "  const out = stringify(value);\n" +
            "  if (out === undefined) return \"null\";\n" +
            "  if (out.length > $maxOutputBytes) throw \"${OUTPUT_LIMIT_MARKER}\" + out.length;\n" +
            "  return out;\n" +
            "}, $inputLiteral);\n"
    }

    /**
     * Bounded total size (UTF-8 bytes) of an assembled program, given the §4.1 limits:
     *
     * - user source ≤ `maxSourceBytes` bytes, and its decoded char count is ≤ its byte
     *   count (every UTF-8 char is ≥ 1 byte);
     * - input literal ≤ 6 chars per input char (worst-case `\uXXXX` escape expansion),
     *   and input chars ≤ input bytes — so ≤ `6 * maxInputBytes` chars;
     * - the wrapper skeleton, threshold digits and quotes are constant
     *   ([WRAPPER_OVERHEAD_BYTES] covers them with a wide margin).
     *
     * The service rejects an assembled program above this bound — a pure
     * defense-in-depth check that the limits keep the whole evaluated program under
     * control even after assembly (the client already rejected the user source above
     * `maxSourceBytes` BEFORE assembly).
     */
    fun maxWrappedBytes(
        maxSourceBytes: Int,
        maxInputBytes: Int,
    ): Int = maxSourceBytes + WRAPPER_OVERHEAD_BYTES + 6 * maxInputBytes
}

private const val WRAPPER_OVERHEAD_BYTES: Int = 8 * 1024
