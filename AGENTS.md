# Repository Guidelines

## Project Structure & Module Organization

OPIc IH Coach is a single-module Android app built with Kotlin, Jetpack Compose, Room, and DataStore. Production code lives in `app/src/main/java/com/opicih/coach/`. Compose screens and navigation live in `ui/`, persistence in `data/`, and practice rules in `analysis/`, `learning/`, and `importer/`. `App.kt` wires dependencies through `AppContainer`.

Android resources live in `app/src/main/res/` and bundled practice content in `app/src/main/assets/seed/`. JVM tests live in `app/src/test/java/`, test fixtures in `app/src/test/resources/`, and exported Room schemas in `app/schemas/`. See [the architecture guide](docs/ARCHITECTURE.md) for data flows.

## Build, Test, and Development Commands

Use JDK 17 and Android SDK 36. Set `sdk.dir` in your local `local.properties`. Run commands from the repository root. On Windows PowerShell, use `.\gradlew.bat` in place of `./gradlew`.

- `./gradlew :app:assembleDebug` builds the debug APK.
- `./gradlew :app:installDebug` installs it on a connected emulator or device.
- `./gradlew :app:testDebugUnitTest` runs the JVM test suite.
- `./gradlew :app:lintDebug` runs Android Lint for the debug variant.
- `./gradlew :app:assembleRelease` builds the debug-signed APK for personal sideloading.

## Coding Style & Naming Conventions

Use four-space indentation, `PascalCase` for types and composables, and `lowerCamelCase` for other functions and properties. Keep practice rules in plain Kotlin so JVM tests can exercise them. Reuse shared Compose components and follow [the UI copy guide](docs/UX_COPY.md) for Korean interface text. Keep API keys out of source, fixtures, and logs.

## Testing Guidelines

Use JUnit 4 and name test classes `*Test` with descriptive method names. To run one class, append `--tests 'com.opicih.coach.OfficialRetakeBoundaryTest'` to the unit test command. Cover changed behavior and edge cases. For Room changes, commit the exported schema and update `MigrationTest` to verify the upgrade and preservation of existing data. Verify UI flows on the Android 16 `opic_verify` emulator.

## Commit & Pull Request Guidelines

Follow the history’s short, action-oriented subjects, such as `feat: add sentence frame practice` or `fix(alarm): preserve pending snooze`. In the PR, explain what changed and why, link the relevant issue when available, and list the checks you ran. Include screenshots for visible UI changes.
