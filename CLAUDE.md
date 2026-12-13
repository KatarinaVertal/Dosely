# CLAUDE.md

Dosely is an offline Android app for daily medication and supplement doses (Kotlin, Jetpack Compose, Room). Package `com.dosely.app`, single `app` module.

## Documents

| File | Holds |
|---|---|
| [PROJECT.md](PROJECT.md) | Problem, scope, non-goals, user stories, technology list |
| [SPEC.md](SPEC.md) | Behaviour and acceptance criteria; governs observable behaviour |
| [WIREFRAMES.md](WIREFRAMES.md) | Screen layouts, mockups and the exact user-facing texts |
| [DESIGN.md](DESIGN.md) | Architecture, data, visual styles, verification (section 9) and implementation steps (section 10) |

Define each thing in one place and link to it. Keep the existing structure of the documents and change only what is needed.

## Commands

Set the JDK first; the system default may be too old:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
```

| Purpose | Command | Last known success |
|---|---|---|
| Debug APK | `.\gradlew.bat :app:assembleDebug` | 2026-12-13 |
| Unit tests | `.\gradlew.bat :app:testDebugUnitTest` | 2026-12-13, 115 tests |
| Instrumented tests (emulator or device) | `.\gradlew.bat :app:connectedDebugAndroidTest` | 2026-12-07, stored result covers only `ItemManagementUiTest` (23 tests) |

Update a date only after you have run the command and seen it succeed. A build with `--offline` failed on 2026-12-13 because a plugin was not in the Gradle cache.

## Environment rules

- Do not update the Android SDK, the Compose BOM (`2026.09.00`) or `compileSdk` (37) unless the user asks.
- If the system drive is full, `GRADLE_USER_HOME` may point to another drive. Do not delete the existing Gradle cache.

## Working rules

- Before changing code, check the implementation status in DESIGN.md section 10: the documents describe approved changes that may not be implemented yet.
- Change application code only when asked. Implement DESIGN.md section 10 one step at a time, for example with `/implement DESIGN.md 14`, which needs a clean Git tree.
- Do not commit, push or merge unless asked.
- Use the texts in WIREFRAMES.md; change the table together with the code.
- A requirement is implemented or verified only with evidence. Record runs in DESIGN.md section 9.3 with date, commit or build, method and result. A mockup is not evidence.
- Fix failing tests; do not disable or delete them.
- The repository is public: no personal data, secrets or local user paths in files.
