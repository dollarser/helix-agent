package com.hilex.extensions.mobileuse.tools

/** Task-specific tool guidance; execution and permission remain in AutomationTools. */
internal object AutomationToolDescriptions {
    fun description(name: String): String =
        when (name) {
            AutomationTools.SNAPSHOT -> {
                SNAPSHOT_DESCRIPTION
            }

            AutomationTools.FIND -> {
                FIND_DESCRIPTION
            }

            AutomationTools.WAIT -> {
                WAIT_DESCRIPTION
            }

            AutomationTools.CLICK_MATCH -> {
                CLICK_MATCH_DESCRIPTION
            }

            AutomationTools.CLICK -> {
                CLICK_DESCRIPTION
            }

            AutomationTools.LONG_CLICK -> {
                "Invoke the standard long-click action on a fresh node with longClickable=true; " +
                    "prefer this to a coordinate hold for selection or contextual actions. " +
                    "Use the observed longClick.token, which may identify the label's actionable ancestor. " +
                    "Observe the resulting screen."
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

private const val SNAPSHOT_DESCRIPTION =
    "Observe the current authorized Android screen without acting. Returns fresh node tokens, " +
        "labels, bounds and state; omitted flags mean false. " +
        "A node's longClick supplies ui_long_click and its fresh target token for selection/context actions. " +
        "Compare ancestorContexts for overlapping same-label controls; visibleToUser does not prove topmost. " +
        "Each new semantic observation replaces earlier tokens, even if the screen looks unchanged. " +
        "Inspect this result before another read; do not collect tokens across " +
        "observations. For scrolling choose a node with scrollable=true. " +
        "Offscreen nodes require scrolling before clicking. " +
        "Check truncated/recoveryHint before " +
        "concluding a control is absent."

private const val FIND_DESCRIPTION =
    "Find controls in a fresh authorized screen observation. Optional packageName must match the observed package " +
        "exactly or the result is PACKAGE_MISMATCH with no nodes. " +
        "Text is exact by default; use match=contains for a substring. For labels omit clickable=true: " +
        "a non-clickable label may return a clickTargetToken for a clickable ancestor. " +
        "Match the full name in its folder, not a substring. " +
        "Compare ancestorContexts for same-label overlapping controls; never pick the first arbitrarily. " +
        "A node's longClick gives the tool and token for selection/context actions. " +
        "For a known label/viewId without a current click target, use ui_click_match. " +
        "An actionable unique match supplies suggestedClickToken: if intended, call ui_click immediately. " +
        "This observation replaces all earlier node tokens. Offscreen matches are not clickable: " +
        "find a fresh container with scrollable=true, scroll its token and read the returned observation. " +
        "maxResults requests returned nodes (default 20); at most 50 are returned."

private const val SCROLL_DESCRIPTION =
    "Scroll a fresh scrollable node token using its advertised scrollDirections. " +
        "Copy one of that node's scrollDirections exactly; orientation alone does not make a direction available. " +
        "Directions navigate the viewport through content, not the finger: a " +
        "leftward swipe may require right or forward. " +
        "At an edge the opposite direction may be absent. Forward/backward follow the widget's axis. " +
        "read the returned observation for new controls/tokens. " +
        "Use a token from the latest observation or ui_find(scrollable=true), not the offscreen button's " +
        "token or clickTargetToken. A later observation invalidates the earlier container token. " +
        "UNSETTLED may include fresh state that is still changing; query again if needed. " +
        "For coordinate/canvas gestures use ui_device, ui_screenshot and ui_gesture instead."

private const val WAIT_DESCRIPTION =
    "With packageName alone, present waits for its window. Timeout alone is invalid; use ui_snapshot. " +
        "FOUND does not prove task success. With a selector or other condition, a different package stops the wait: " +
        "status and waitStatus are PACKAGE_MISMATCH; no screen content or actions. " +
        "Use present/absent with an expected selector. changed/stable may use the whole screen; on dynamic pages " +
        "scope stable to a selector. changed compares to this wait's first read, not the pre-action screen. " +
        "Set timeoutMillis (max 60000); normally omit pollMillis (default 100, range 50..1000). " +
        "Stability does not prove success; TIMED_OUT does not prove failure. Do not repeat unchanged waits. " +
        "matchCount counts all captured matches. maxResults defaults to 20; at most 50 nodes are returned. " +
        "captureTruncated means incomplete capture; queryTruncated means limited returned nodes. " +
        "Narrow with ui_find or inspect ui_snapshot. " +
        "For a unique intended match in a complete result, pass suggestedClickToken to ui_click."

private const val CLICK_MATCH_DESCRIPTION =
    "Use this tool for a known label or viewId when you have no current click target. " +
        "Scope to the observed packageName; use viewId for a resource ID, text for visible text, " +
        "or contentDescription for an icon label. Do not put a description in text. " +
        "If you already have its fresh clickTargetToken or suggestedClickToken, use ui_click. " +
        "All supplied filters must match the same node. For labels, omit clickable=true. " +
        "Checks immediately by default. timeoutMillis (max 60000) waits for presence only; " +
        "ambiguity stops the click. Normally omit pollMillis (default 100, range 50..1000). " +
        "An authorized system Install button is within task scope; " +
        "Android may still require manual confirmation. " +
        "Set observeAfter=true when the next step needs fresh semantic state; read its bounded observation " +
        "instead of taking a redundant snapshot. Omit for vision or no read. " +
        "Zero or ambiguous targets do not click; unknown outcomes must not be replayed."

private const val CLICK_DESCRIPTION =
    "Click the exact token from the latest ui_snapshot/find/wait or returned post-action observation. " +
        "For a file or note, check the row's full name and folder; a partial name is not identity. " +
        "Before confirming a move, check the picker is open in the requested destination. " +
        "Do not insert another observation between finding and clicking: it replaces old tokens. " +
        "Use clickTargetToken for a non-clickable child. Without a current token, use ui_click_match. " +
        "Set observeAfter=true when the next step needs screen state; read the returned bounded observation " +
        "and fresh tokens instead of a redundant snapshot. Omit for vision or no semantic read. " +
        "UNSETTLED may still be changing. DISPATCHED does not verify touch acceptance; verify the effect."
