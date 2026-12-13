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

            AutomationTools.SET_TEXT -> {
                "Replace text directly in a fresh editable node token; " +
                    "no preliminary click or keyboard opening is needed. " +
                    "Omit submit for ordinary filling (default false); text insertion does not need IME submission. " +
                    "Set submit=true only when canImeEnter=true " +
                    "and the task requests a keyboard action. Read the returned observation for fresh tokens; " +
                    "editableValue is the exposed value. When isShowingHintText=true, text and editableValue " +
                    "are empty; hintText is only the placeholder. An empty editableValue is not a failed clear. " +
                    "The host briefly checks stability; UNSETTLED may include fresh state that is still changing. " +
                    "Inspect it before deciding what to do."
            }

            AutomationTools.IME_ENTER -> {
                "Submit the keyboard action for a fresh node token with canImeEnter=true; does not insert text."
            }

            AutomationTools.SET_PROGRESS -> {
                "Set a fresh node token's numeric range value; use the observed range and canSetProgress capability."
            }

            AutomationTools.SCROLL -> {
                SCROLL_DESCRIPTION
            }

            AutomationTools.BACK -> {
                "Navigate back once in the authorized phone session. " +
                    "Observe where navigation ends."
            }

            AutomationTools.HOME -> {
                "Go to Android Home in the authorized session. " +
                    "This does not finish the user's task."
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
    "Scroll a fresh scrollable node token using its advertised scrollDirections. " +
        "Copy one of that node's scrollDirections exactly; orientation alone does not make a direction available. " +
        "Directions navigate the viewport through content, not the finger: a " +
        "leftward swipe may require right or forward. " +
        "At an edge the opposite direction may be absent. Forward/backward follow the widget's axis. " +
        "read the returned observation for new controls/tokens. " +
        "Use a token from the latest observation or mobile_find with selector.state.scrollable=true, " +
        "not the offscreen button's " +
        "token or clickTargetToken. A later observation invalidates the earlier container token. " +
        "UNSETTLED may include fresh state that is still changing; query again if needed. " +
        "For coordinate/canvas gestures use mobile_screen(view=image) and ui_gesture instead."

private const val WAIT_DESCRIPTION =
    "With packageName alone, present waits for its window. Timeout alone is invalid; use mobile_screen. " +
        "FOUND does not prove task success. With a selector or other condition, a different package stops the wait: " +
        "status and waitStatus are PACKAGE_MISMATCH; no screen content or actions. " +
        "Use present/absent with an expected selector. changed/stable may use the whole screen; on dynamic pages " +
        "scope stable to a selector. changed compares to this wait's first read, not the pre-action screen. " +
        "Set timeoutMillis (max 60000); normally omit pollMillis (default 100, range 50..1000). " +
        "Stability does not prove success; TIMED_OUT does not prove failure. Do not repeat unchanged waits. " +
        "matchCount counts all captured matches. maxResults defaults to 20; at most 50 nodes are returned. " +
        "captureTruncated means incomplete capture; queryTruncated means limited returned nodes. " +
        "Narrow with mobile_find or inspect mobile_screen."
