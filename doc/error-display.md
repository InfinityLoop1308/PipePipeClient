# Error display decisions

Classify the outcome of the requested operation, not the exception type or widget.
Finish loading and release retry guards independently of displaying a message.
Changing the debug setting must not change content, navigation or retry state.

| Outcome | Examples | Response |
| --- | --- | --- |
| No failure to act on | Cancelled suggestion, end of pagination, successful fallback | Silent. End pagination without clearing earlier pages. |
| Auxiliary failure | Search suggestions, thumbnail, kiosk title, detached cache write after a successful fetch | Warning. Only show when enabled. |
| Partial extraction | Loaded stream details, visible list items, search hits or streams for a feed channel | Attached errors are warnings. Judge each page or channel independently, regardless of exception type or cause. |
| No usable items and errors | Empty page or channel with reportable errors | Keep errors visible even if earlier pages or other channels succeeded. Normal empty results are not failures. |
| Failed user action | Save, rename, bookmark, remove watched, delete history, subscribe, share, open link, download, import or export | Error. Keep useful content and unsaved edits. Use a local message or snackbar. |
| Failed next page | Search, channel search, ordinary lists | Error when earlier items remain. Stop the spinner. Preserve the continuation for retry unless exhausted. |
| Unusable page | Initial stream, list, channel, search, feed, subscriptions, history or playlist load | Blocking. Show the page error and its recovery action. |
| Uncertain or final background failure | Playback, feed refresh, scheduled backup, notification worker, version checks, writes required by stream processing | Keep visible until the caller can establish recovery. Do not infer success from a retry attempt. |

For a direct toast or dialog, keep specific validation, restrictions and recovery actions.
Only route unexpected failures through reporting. Do not show both a generic report and a
specific message for the same failure. Explicit reports, crash handling and diagnostic
settings actions are not automatic warnings.
