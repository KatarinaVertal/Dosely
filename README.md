# Dosely

Dosely is an offline Android app for keeping a daily routine of medications and supplements. It shows which doses are due today, sends a reminder for each one, records what you took, and tracks how many doses you have left.

> **Status:** MVP, version 0.1.0. All 50 acceptance criteria pass on the API 37 emulator used for testing. Behaviour on Android 8.0 to 13 (API 26–33) has **not** been verified yet.

Dosely does not give medical advice. You enter your own items and times, and the app only reminds you and keeps count.

## Download

**[Dosely v0.1.0 Preview – debug APK](https://github.com/KatarinaVertal/Dosely/releases/download/v0.1.0-preview/dosely-v0.1.0-preview-debug.apk)** (pre-release: [release page](https://github.com/KatarinaVertal/Dosely/releases/tag/v0.1.0-preview))

This is a **test debug build**, not a store release. It was verified on an emulator with API 37 (Android 17). Compatibility with Android 8.0 to 13 (API 26–33) has **not been verified yet**.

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
- **Refills:** optional supply tracking with a count of remaining doses and a low stock threshold. Each **Taken** deducts one dose, never below zero. A notification appears when an item newly reaches **Low stock**.
- **Reliable reminders:** reminders are restored after a restart, follow time zone changes (with a one-time notice on Today) and skip doses that came due while the phone was off.
- **Local only:** no account, no cloud, no internet connection. Everything is stored on the device.

## Tech stack

- Kotlin and Jetpack Compose (Material 3)
- Room (SQLite) for local storage
- `AlarmManager`, notifications and broadcast receivers for reminders
- Android Gradle Plugin 9.5, Gradle 9.9 (wrapper included)
- `minSdk` 26, `targetSdk` and `compileSdk` 37

## Build and run

Requirements: Android Studio with a JDK (the bundled JetBrains runtime works) and the Android SDK platform 37.

```powershell
.\gradlew.bat :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/`. You can also open the project in Android Studio and run the `app` configuration on an emulator or a device.

On Android 13 and later, Dosely asks for the notification permission when you first save a scheduled item. For exact reminder times, allow **Alarms & reminders** for the app in the system settings; without it Android may deliver reminders a few minutes late.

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
| [WIREFRAMES.md](WIREFRAMES.md) | Screens and navigation |
| [DESIGN.md](DESIGN.md) | Data model, alarms and notifications, verification strategy, implementation order, accepted trade-offs |

## Not in the MVP

Accounts and login, cloud sync, iOS, pharmacy or healthcare integrations, dose history and statistics, flexible schedules (specific weekdays, every other day), custom dose sizes, estimated refill dates, package photos and other interface languages. See [PROJECT.md](PROJECT.md) for the full list.

## Known limitations

- Android 8.0 to 13 (API 26–33) has not been tested, so this condition for calling the MVP complete is still open.
- Inexact reminder timing without the exact-alarm permission has not been measured on a real phone.
- A reminder that came due more than 60 minutes ago, or while the phone was off, is not delivered late. The dose stays in Today as Overdue.

## License

No license has been chosen yet.
