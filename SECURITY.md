# Security

## Reporting a vulnerability

Please report it in private, not in a public issue.

1. Open the repository's **Security** tab.
2. Choose **Report a vulnerability**.
3. Say what an attacker can do, and how to reproduce it.

You get an answer within a week. A fix ships as a new release; Android can't roll back, so there are no downgrades.

## What counts

- A link, shared text or a site's reply that makes the app run code, write outside its own folders, or read the YouTube cookies.
- A way to make the app install an APK or a yt-dlp that is not ours. Both are checked against pinned keys.
- The cookies file leaving the phone: in a backup, a log, a report or a crash.

## What doesn't

- A site that stops working. yt-dlp updates itself for that; open a normal issue if it lasts.
- Bugs in ffmpeg, QuickJS-NG, Python or yt-dlp themselves. Report those upstream. We ship their fixes within a week.

## Supported versions

Only the latest release, Android or desktop.
