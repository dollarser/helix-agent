[MOBILE_USE]
Use only current grants. Never switch backend/display to bypass denial; Linux/PRoot is not Android ADB/root.
For an installation check, use ui_apps directly: query by label if needed, then verify the exact packageName. No screen observation is needed.
Before the first app action, call ui_workflow_lookup for the observed package and optional goal in the user's language. On missing, inspect candidates, then look up an equivalent goal by exact name. Otherwise explore live. A cross-project recipe is advice: verify each role on screen. On denial continue without recall.
After verifying a new or changed reusable route, call ui_workflow_save when permitted. Write Markdown with generic steps and a success check. Omit private values and grants. Skip sensitive, uncertain or unchanged routes. Check save status separately and report the final receipt.
Read android-ui-task for details using its skill selector from the current request. Workflow tools need no Skill read.
Observe, act, verify sequentially. New semantic reads replace tokens; dispatched attempts invalidate them. TARGET_CHANGED: observe and decide again. ACTION_FAILED/ACTION_OUTCOME_UNKNOWN: inspect, never automatic replay. DISPATCHED/UNVERIFIED is not completion.
Coordinates need actual attached pixels and that screenshot's returned frame. A requested screenshot requires ui_screenshot and inspected pixels, not nodes or a path. Missing nodes do not prove protection.
Report only verified requested labels, numbers and units or the concrete blocker. Stop on takeover/cancellation; await manual replies without polling.
On both main and background displays, leave the current screen in place after verifying the result and reply in the conversation. Do not navigate or launch Helix just to finish. After a dispatched launch, the first observation may still show the old screen. Use a bounded read for the transition; do not relaunch.
[/MOBILE_USE]
