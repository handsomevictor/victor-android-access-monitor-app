# Changelog

What changed in each version of Access Monitor. Newest first.

- Versions follow `major.minor.patch`. The git tag of a release is `v` plus the version.
- The section for a version is what the release page and the in-app update screen show as release notes.
- A section without a date has not been released yet.

## 0.2.0

- Setup: every setup page now says what the permission lets Access Monitor see, what it still can't do, what happens without it, and where to add it later. The access-records page says up front that it needs a computer and that the app works without it. The "Skip" button is now "Not now".
- Settings: the first group is now "Permissions & setup". Each row opens the page that explains that permission, and a new "Setup guide" row shows the setup pages again from the start.
- Updates: the access-token field is gone. The app never needed it to update from the public releases page.
- Activity: the tab now lists what changed on the phone, newest first and grouped by day: apps installed, updated or removed, permissions requested, granted or revoked, special access turned on or off, signature changes (a replaced signature is marked) and the first background access to each kind of data. Filter by kind of change or show a single app; tap a change to open that app. The Overview and Capture tabs, which are not ready yet, now say so in the middle of the page.

## 0.1.1 - 2026-12-26

- Setup: on Android 15 and newer, the system does not let apps that were installed from a downloaded file turn on usage access until you choose "Allow restricted settings" on the app's info page. The usage access step now explains this and has a button that opens the app's info page.

## 0.1.0 - 2026-12-26

First release. Access Monitor only observes other apps and never changes them.

- Apps: every installed app with its permissions, special access (accessibility, notification access, device admin and others), install source and signing certificate. Search, filter by category, sort.
- App details: a short summary on top, then permissions grouped by category with the last recorded use of the camera, microphone, location and other sensitive data.
- Alerts: rules flag things worth a look, for example a permission that is off while access was still recorded, or a changed signing certificate. Each alert shows the evidence it is based on and can be marked as trusted.
- Data that cannot be read is shown as "can't read" with the reason. It is never shown as empty.
- Snapshots: the app records the state when it is opened and in a background job every 6 hours (only when the device is idle and the battery is not low), so that changes show up over time. No foreground service, no wake locks, no alarms.
- Setup: a four-step guide for the two grants the app needs (usage access, and one read-only permission granted once over ADB) and optional notifications. Every step can be skipped.
- Settings: grant status, scheduled snapshots on or off, data retention, storage used, trusted alerts, theme, language (English and Simplified Chinese), diagnostics, about.
- Updates: the app can check GitHub for a newer version, download it, verify it (SHA-256, package name, version and signing certificate) and hand it to the system installer, which asks for confirmation. Checking happens when you ask, or when the app is opened at most once every 24 hours; that automatic check can be turned off. No account or token is needed. A read-only access token can optionally be stored, encrypted on the phone; it only matters for a private repository.
- Everything the app records stays on the phone. It goes online only to check for and download its own updates. No analytics, no crash reporting, no ads.
