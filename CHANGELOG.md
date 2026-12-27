# Changelog

What changed in each version of Watchful (called Access Monitor up to 0.1.1). Newest first.

- Versions follow `major.minor.patch`. The git tag of a release is `v` plus the version.
- The section for a version is what the release page and the in-app update screen show as release notes.
- A section without a date has not been released yet.

## 0.2.0

- New name and icon: the app is now called Watchful (it was Access Monitor, which did not fit under the icon on the home screen). The icon is a shield around four apps. The Chinese name, the package name and the download file name stay the same, so the app updates in place.
- Setup: every setup page now says what the permission lets Watchful see, what it still can't do, what happens without it, and where to add it later. The access-records page says up front that it needs a computer and that the app works without it. The "Skip" button is now "Not now".
- Settings: the first group is now "Permissions & setup". Each row opens the page that explains that permission, and a new "Setup guide" row shows the setup pages again from the start.
- Updates: the access-token field is gone. The app never needed it to update from the public releases page.
- Activity: the tab now lists what changed on the phone, newest first and grouped by day: apps installed, updated or removed, permissions requested, granted or revoked, special access turned on or off, signature changes (a replaced signature is marked) and the first background access to each kind of data. Filter by kind of change or show a single app; tap a change to open that app. The Capture tab, which is not ready yet, now says so in the middle of the page.
- Overview: the first tab now shows what deserves a look. On top, how many apps are watched and when they were last checked. Below, four cards: the alerts that need attention, most serious first (five, or all of them); how many apps used each kind of sensitive data in the last 24 hours, where a tap opens the list of those apps; the five apps that used the most data in the background over 24 hours, 7 days or 30 days, each with the share of its own data; and the five latest changes. A card whose data can't be read says so and offers to set up the missing permission; it never shows zero instead.
- App details: three new sections with charts. The access timeline shows when the app used your location, camera, microphone and other sensitive data over 24 hours, 7 days or 30 days, with foreground and background access drawn as different shapes. Data usage shows the total, the share used in the background and a bar for each day, split by foreground and background or by Wi-Fi and mobile data. Time in use shows how long the app was on screen each day. Tap a mark or a bar to read its time and value, tap a legend entry to hide or show that series, pinch or use the zoom buttons to zoom, and double-tap or tap "Reset" to go back. Days without a record are marked as such and are not drawn as zero, and a section whose data can't be read says why and offers to set up the missing permission.
- Notifications: after a scheduled snapshot, Watchful now sends at most one summary notification when it finds one of six things: access recorded while a permission is off, an SMS sent by an app that is not the default SMS app, a replaced signature, accessibility, notification access, device admin or a keyboard newly turned on, a sensitive permission newly granted, or the first background access to a kind of sensitive data. Tapping it opens the Activity tab; on the lock screen it only says how many changes there are. Alerts you marked as trusted, system core components and things already notified once are left out. Notifications are not instant: they can wait until the next snapshot, about every 6 hours while the phone is idle, and nothing new runs in the background for them. Settings has a new "Notifications" group with a switch and a choice of which kinds to hear about.
- Export: Settings → "Export data" saves everything Watchful has recorded, plus your settings, as one JSON file in a place you pick with the system file picker. The app asks for no storage permission and writes nowhere else. The file lists your apps, their permissions and how they are used, so keep it somewhere safe.
- Clear all data: Settings → "Clear all data" deletes everything Watchful has recorded on the phone after a confirmation. Other apps, the permissions you gave Watchful and your settings are left alone. The next check starts again from scratch and does not list the apps already on the phone as newly installed.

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
