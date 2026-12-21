# Privacy Policy for Usage Guard

*Last updated: December 21, 2026*

Usage Guard is an Android app that limits how long you stay in the apps you choose. This policy explains what the app reads, where it keeps that information, and how to delete it.

**In short:** everything stays on your phone. Usage Guard has no internet permission, no account, no ads and no analytics. It does not collect, sell or share any of your data.

## What the app reads, and why

| Information | Why it's needed | Where it stays |
|---|---|---|
| **Which app is open and for how long** (Android's Usage access) | To time the apps you chose to limit, lock them when the limit is reached, and show your usage on the Today screen | On your phone only |
| **The list of apps installed on your phone** | So you can pick which apps to limit | On your phone only |
| **Videos you pick from your gallery** (optional) | To play them on the lock screen | The app keeps a reference to the videos you picked. It doesn't copy or upload them, and it can't see any other photos or videos. |
| **NFC stickers you set up** (optional) | To recognize your stickers and keep a scan history | Tag names, sticker serial numbers and scan times stay on your phone only |
| **Your settings** (limits, groups, cooldowns) | To remember your choices | On your phone only |
| **Pauses** (when, how long, and the reason you typed) | To enforce the daily pause budget and show how often you paused | On your phone only |
| **Crash and health reports** (only if the developer's Sentinel app is installed) | So the developer can see if Usage Guard crashed or stopped running: crash stack traces, the reason the app last closed, warning and error messages from the app's own log, the app version, and whether the guard is running | Passed to the Sentinel app **on the same phone**, never off it. On a phone without Sentinel (signed by the developer), nothing is sent. Contains none of your usage data, apps, pauses, videos or tags. |

## Permissions

- **Usage access.** Lets the app see which app is in front and for how long.
- **Display over other apps.** Lets the app show the cooldown lock on top of a limited app.
- **Notifications** (optional). Shows the "Guard on" notice that keeps tracking running.
- **NFC.** Lets the app read and write the NFC stickers you set up.
- **Run at startup.** Restarts the guard after your phone reboots.

Usage Guard does **not** request internet access, so it has no way to send anything off your phone.

## Sharing

None. No data is collected by the developer or shared with third parties. The crash and health reports above stay on the same phone and only go to the developer's own monitoring app, if it is installed there.

## Children

Usage Guard is intended for adults and is not directed at children.

## Deleting your data

All data is stored inside the app on your phone. To delete it, either:
- go to Settings → Apps → Usage Guard → Storage → **Clear storage**, or
- uninstall the app.

Removing a video or a tag inside the app also removes it from the app's storage.

## Changes to this policy

If this policy changes, the new version will be published at this address with a new "Last updated" date.

## Contact

Questions about this policy: [open an issue on GitHub](https://github.com/nishithdev/usage-guard-android/issues).
