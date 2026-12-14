---
name: browser
description: Read and interact with authorized webpages in the Helix browser
---
# Browser workflow

1. Identify the session tab with browser_tabs or open the authorized target. browser_search opens a search page using the saved browser engine; omit engine unless a specific website is requested (google, bing, baidu or duckduckgo).
2. Read browser_snapshot after loading. Check text/textTruncated for prose and nodes/truncated for controls. browser_find matches nodes. browser_wait can also match body text. Ordinary _blank web links use the current tab. After a click, observe the resulting URL and content before claiming navigation succeeded.
3. Act on a unique current target. Use bounded PRESENT/ABSENT waits on settled pages. Re-observe after navigation and inspect unknown outcomes before any further action.
4. Verify the requested result and saved artifacts. For screenshots, check pixelsAttached and inspect the actual image.

For forms, file transfers, visual evidence or recovery, consult references/browser-workflow.md with skills_read using the current browser Skill selector.
