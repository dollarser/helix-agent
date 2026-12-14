package com.hilex.extensions.mobileuse.tools

/** Task-specific tool guidance; execution and permission remain in AutomationTools. */
internal object AutomationToolDescriptions {
    fun description(name: String): String =
        when (name) {
            AutomationTools.FIND -> {
                FIND_DESCRIPTION
            }

            AutomationTools.WAIT -> {
                WAIT_DESCRIPTION
            }

            AutomationTools.CLICK -> {
                "Click once. $PRESS_DESCRIPTION"
            }

            AutomationTools.LONG_PRESS -> {
                "Long press once for selection or contextual actions. $PRESS_DESCRIPTION"
            }

            AutomationTools.TYPE -> {
                "Type text at the current cursor or replace the selection. Does not submit."
            }

            AutomationTools.SET_TEXT -> {
                "Replace an editable field's value (empty string clears it). Does not submit."
            }

            AutomationTools.IME_ACTION -> {
                "Invoke the target editor's advertised keyboard action. Verify the resulting page."
            }

            AutomationTools.SET_VALUE -> {
                "Set a numeric range control to a value within its observed min and max."
            }

            AutomationTools.SCROLL -> {
                SCROLL_DESCRIPTION
            }

            else -> {
                error("Unknown automation tool: $name")
            }
        }
}

private const val FIND_DESCRIPTION =
    "Inspect controls without acting. selector intersects exact package/resourceId/className, text, description and " +
        "exposed state; match=contains applies only to text/description. within accepts a container ref or selector. " +
        "limit is 1..50 (default 20). observedMatches counts captured matches before the output limit. " +
        "Check captureComplete and hasMoreResults before drawing conclusions; zero matches only " +
        "covers this observation."

private const val PRESS_DESCRIPTION =
    "target takes exactly one of point (x/y in original screen pixels), ref from the current " +
        "observation, or selector. " +
        "Use exact text by default; a label can resolve to an actionable ancestor. Ambiguous " +
        "selectors never pick the first. " +
        "Only a selector accepts timeoutMs (0..60000; default immediate). after=snapshot adds a bounded observation. " +
        "No automatic coordinate fallback or replay. Dispatch is not proof of the requested effect."

private const val SCROLL_DESCRIPTION =
    "Scroll one visible list in an advertised viewport direction. Specify container by " +
        "ref or selector when ambiguous. " +
        "With until, check visible matches before dispatch and after each bounded step; inspect steps and stopReason."

private const val WAIT_DESCRIPTION =
    "Wait for a present or absent selector; absent requires complete observation. With package alone, present " +
        "confirms only the visible window. Timeout is not evidence a previous action failed."
