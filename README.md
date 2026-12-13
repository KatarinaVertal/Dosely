# Dosely

Dosely is an offline Android app for keeping a daily routine of medications and supplements. It shows which doses are due today, sends a reminder for each one, records what you took, and tracks how many doses you have left. It also works as a digital medicine cabinet: you can list what you have at home, including items you are not taking now.

> **Status:** Android test preview, version 0.1.0. Requires Android 8.0 (API 26) or newer. Version 0.1.0 was built against the first 50 acceptance criteria. Recorded evidence ([DESIGN.md](DESIGN.md) section 9.3): 115 JVM unit tests passed (2026-12-07, commit not recorded, and again 2026-12-13 at commit `cb06302`), the 23 instrumented tests of `ItemManagementUiTest` passed on an API 37 emulator (2026-12-07), a manual walkthrough on an API 37 emulator (2026-12-13) checked no criterion formally, and device trials on API 37 covered the notification group summary fix. The other instrumented tests and the device checks of reminders have no recorded result. Section 9.2 lists which tests cover each acceptance criterion and which checks still need a device. Other Android versions (API 26–36) have not been checked; compatibility is still **open**. The documentation revision of 13 December 2026 contains approved changes that are **not implemented yet** ([DESIGN.md](DESIGN.md) section 10, steps 14–19); it is not a new release of the app.

Dosely does not give medical advice. You enter your own items and times, and the app only reminds you and keeps count.

## Download

- **Release:** [Dosely v0.1.0 Preview](https://github.com/KatarinaVertal/Dosely/releases/tag/v0.1.0-preview) (GitHub pre-release, tag `v0.1.0-preview`)
- **APK:** [dosely-v0.1.0-preview-debug.apk](https://github.com/KatarinaVertal/Dosely/releases/download/v0.1.0-preview/dosely-v0.1.0-preview-debug.apk) (about 12 MB)

This is a **test version for Android**, built as a debug APK. It is not a store release.

- **Minimum Android version:** 8.0 (API 26).
- **Recorded runs:** unit tests, `ItemManagementUiTest` and a manual walkthrough on an API 37 emulator only (see the status above).
- **Not checked:** other Android versions (API 26–36). The app may behave differently there, especially notifications and exact alarms.

To install it on an Android phone:

1. Download the APK on the phone (or copy it there from a computer).
2. Open the file. If Android asks, allow your browser or file manager to **install unknown apps** for this one installation.
3. Tap **Install**, then open **Dosely**.
4. On Android 13 and later, allow notifications when asked. For on-time reminders, also allow **Alarms & reminders** for Dosely in the system settings.

The app is signed with a debug key, so installing a future release signed with a different key requires uninstalling this build first, which deletes its local data.

## Features

- **My Items:** add, edit and delete items with a name, a category (Medication, Supplement or Other) and optional notes. Search by name and filter by category. Items can be saved without a schedule.
- **Daily schedule:** one or more dose times that repeat every day. Each scheduled dose has its own reminder, which you can turn off per item.
- **Today:** the doses of the current day in time order, a strip with previews of the next days, and unanswered doses from yesterday. A pending dose turns **Overdue** once its time has passed.
- **Dose actions:** **Taken**, **Skip** (recorded as Missed) and **Remind later** (snooze for 15 minutes), from Today or from the notification. **Undo** works for 15 minutes after a response.
- **Refills:** optional supply tracking with a count of remaining doses and a low stock threshold. Each **Taken** deducts one dose, never below zero. A notification appears when an item newly reaches **Low stock**: tracking is on, the item has a schedule and its count reaches or falls below the threshold. It is sent even when dose reminders for that item are off. There is no separate switch for low stock alerts yet.
- **Reminders across restarts and time zone changes:** reminders are designed to be restored after a restart, to follow time zone changes (with a one-time notice on Today) and to skip doses that came due while the phone was off. No device result for these criteria is recorded yet ([DESIGN.md](DESIGN.md) section 9.3).
- **Local only:** no account, no cloud, no internet connection. Everything is stored on the device.

## Tech stack

- Kotlin and Jetpack Compose (Material 3)
- Room (SQLite) for local storage
- `AlarmManager`, notifications and broadcast receivers for reminders
- Android Gradle Plugin 9.5, Gradle 9.9 (wrapper included)
- `minSdk` 26, `targetSdk` and `compileSdk` 37

## Build and run

Requirements: Android Studio with a JDK (the bundled JetBrains runtime works) and the Android SDK platform 37.

1. Clone the repository and open the project folder in Android Studio.
2. Let Gradle sync finish.
3. Choose an emulator or a connected device and run the `app` configuration.

To build the debug APK from the command line instead:

```powershell
.\gradlew.bat :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

On Android 13 and later, Dosely asks for the notification permission, if it is missing, after you save an item with dose reminders on or with supply tracking. For exact reminder times, allow **Alarms & reminders** for the app in the system settings; without it Android may deliver reminders a few minutes late.

## Tests

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:connectedDebugAndroidTest
```

The first command runs the JVM unit tests. The second runs the instrumented tests and needs a running emulator or a connected device.

## Documentation

| File | Content |
|---|---|
| [PROJECT.md](PROJECT.md) | Problem, users, MVP scope, non-goals, epics and user stories |
| [SPEC.md](SPEC.md) | Acceptance criteria |
| [WIREFRAMES.md](WIREFRAMES.md) | Screens, navigation, mockups and user-facing texts |
| [DESIGN.md](DESIGN.md) | Data model, alarms and notifications, verification strategy, implementation order, accepted trade-offs |
| [CLAUDE.md](CLAUDE.md) | Commands and working rules for AI coding agents |

## Not in the MVP

Accounts and login, cloud sync, iOS, pharmacy or healthcare integrations, dose history and statistics, flexible schedules (specific weekdays, every other day), custom dose sizes, estimated refill dates, package photos and other interface languages. See [PROJECT.md](PROJECT.md) for the full list.

## Known limitations

- All recorded runs used an API 37 emulator or the JVM. API 26–36 have not been checked; verification on API 26–33 is still required to call the MVP complete.
- Inexact reminder timing without the exact-alarm permission has not been measured on a real phone.
- A reminder that came due more than 60 minutes ago, or while the phone was off, is not delivered late. The dose stays in Today as Overdue.

## License

No license has been chosen yet.
