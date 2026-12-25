# CallGuard POC (Call Duration & Snooze Control)

CallGuard POC is an Android default-dialer application built on the official Android Telecom framework (`RoleManager.ROLE_DIALER`, `InCallService`, `Call.disconnect()`, and `TelecomManager.placeCall()`). It helps prevent unintentionally long calls by prompting for presence confirmation after a configurable duration limit and automatically disconnecting unanswered calls.

> **Supported APIs only:** No `AccessibilityService`, root access, hidden APIs, or workarounds are used.

---

## Features

- **Keypad & Outgoing Calls**: 3×4 dialpad pinned to the bottom, backspace, live contact name & photo matching as digits are typed, and outgoing calls via `TelecomManager.placeCall()`. Handles `ACTION_DIAL`, `CALL_BUTTON`, and `tel:` links.
- **Home Tab (Contacts & Call History)**:
  - Live contact search by name or phone number (device and synced Google contacts).
  - Horizontal Favorites (starred contacts) list.
  - Local call history (up to 200 records) synced with the device `CallLog` provider when permitted.
- **Incoming & Ongoing Call Screen (`CallActivity`)**:
  - Displays over the lock screen (`showWhenLocked`, `turnScreenOn`) with caller name, number, photo, and live duration timer.
  - Incoming controls: **Answer** and **Decline**.
  - Ongoing controls: **Speakerphone** toggle, **DTMF in-call keypad**, **Call recording** (`.m4a` AAC via `MediaRecorder`), and **End Call**.
  - Active call banner on the main screen to jump back into an ongoing call.
- **Call Duration Limit & Recurring Snooze**:
  - Configurable initial call duration limit (10s–3h hard cap; presets: `30s`, `1m`, `5m`, `15m`, `30m`, `1h`, `3h`, or custom value).
  - Configurable recurring snooze interval (10s–1h; presets: `30s`, `1m`, `2m`, `5m`, `10m`, or custom value).
  - Configurable presence confirmation window (10s–120s; quick buttons: `15s`, `30s`, `45s`, `60s`).
  - Automatic call disconnect if presence is not confirmed before the window expires.
  - Vibration alerts and high-priority notifications with **I'm Here (Snooze)** and **End Call** actions.
- **Settings, Diagnostics & POC Verification**:
  - Dedicated `SettingsActivity` accessible from the `⋮` overflow menu.
  - In-app **Diagnostics & Logs** viewer (copy/share device info, `ROLE_DIALER` status, active policy, and recent logs).
  - Collapsible POC verification drawer inside `CallActivity` for manual disconnect testing and tracking remote-side confirmation (`PASS` / `FAIL` / `PENDING`).

---

## Requirements & Project Specs

| Item | Requirement / Value |
| --- | --- |
| **Application ID** | `com.example.callguard` |
| **Version** | `0.1-poc` (`versionCode = 1`) |
| **Minimum SDK** | API 29 (Android 10) — required for `RoleManager.ROLE_DIALER` |
| **Compile / Target SDK** | API 34 (Android 14) |
| **JDK** | Java 17 (e.g., Eclipse Temurin 17 or Android Studio bundled JBR 17) |
| **Gradle Wrapper** | Gradle `8.9` |
| **Android Gradle Plugin** | `8.5.2` |
| **Kotlin** | `1.9.24` |
| **Hardware** | Physical Android phone with telephony (`android.hardware.telephony` is required) recommended for real call testing |

### Tools Needed

- [Android Studio](https://developer.android.com/studio) (recommended) **or** standalone Android SDK Command-Line Tools with:
  - Android SDK Platform 34 (`platforms;android-34`)
  - Android SDK Build-Tools
  - Android SDK Platform-Tools (`adb`)
- JDK 17 (set `JAVA_HOME` if building from the terminal)
- Git

---

## Project Setup

### 1. Clone the repository

```bash
git clone <your-repo-url>
cd call-duration-poc
```

### 2. Configure the Android SDK location

- **Using Android Studio (recommended):**
  1. Open Android Studio and select **Open**.
  2. Choose the `call-duration-poc` folder.
  3. Android Studio will automatically generate `local.properties` (git-ignored) and sync Gradle dependencies.
  4. Verify the Gradle JDK is set to **17** under **Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK**.

- **Using the command line only:**
  Create a `local.properties` file in the project root pointing to your Android SDK directory:
  - **Windows:**
    ```properties
    sdk.dir=C\:\\Users\\<YourUsername>\\AppData\\Local\\Android\\Sdk
    ```
  - **macOS:**
    ```properties
    sdk.dir=/Users/<YourUsername>/Library/Android/sdk
    ```
  - **Linux:**
    ```properties
    sdk.dir=/home/<YourUsername>/Android/Sdk
    ```
  Alternatively, set the `ANDROID_HOME` or `ANDROID_SDK_ROOT` environment variable.

### 3. Verify your Gradle setup

- **Windows (PowerShell / CMD):**
  ```powershell
  .\gradlew.bat tasks
  ```
- **macOS / Linux:**
  ```bash
  chmod +x ./gradlew
  ./gradlew tasks
  ```

---

## Running the Project

### Option A: Run from Android Studio

1. Connect a physical Android device (Android 10+) with **USB debugging** enabled (or select a configured emulator — note that real carrier call tests require a physical SIM).
2. Select the `app` run configuration and your target device in the toolbar.
3. Click **Run** (`Shift+F10` on Windows/Linux, `Ctrl+R` on macOS).

### Option B: Build, install, and launch from the terminal

- **Windows (PowerShell):**
  ```powershell
  .\gradlew.bat installDebug
  adb shell am start -n com.example.callguard/.MainActivity
  ```
- **macOS / Linux:**
  ```bash
  ./gradlew installDebug
  adb shell am start -n com.example.callguard/.MainActivity
  ```

> **Verify device connection:** Run `adb devices` to confirm your phone appears as `device` (not `unauthorized` or `offline`).

### Post-Install Device Configuration

1. **Grant Runtime Permissions:** On first launch, grant Phone (`CALL_PHONE`), Contacts (`READ_CONTACTS`), Microphone (`RECORD_AUDIO`), and Notifications (`POST_NOTIFICATIONS` on Android 13+).
2. **Set as Default Phone App:** Tap the overflow menu **`⋮`** → **Set as Default Phone** and accept the system prompt to grant `ROLE_DIALER`.
   - Call interception, incoming/ongoing call UI, duration limits, and `Call.disconnect()` require CallGuard to hold `ROLE_DIALER`.
3. **Allow Restricted Settings (if blocked by Android):** If Android shows *"App was denied access / Restricted setting"* after sideloading an APK:
   - Go to **Settings → Apps → CallGuard POC → `⋮` (top right) → Allow restricted settings**.
4. **Configure Call Policy:** Open **`⋮` → Settings** to adjust the call limit, snooze interval, confirmation wait window, and vibration preference.

---

## Important Tasks & Commands

Use `.\gradlew.bat` on Windows or `./gradlew` on macOS/Linux.

### 1. Build Debug APK

```powershell
# Windows
.\gradlew.bat assembleDebug
```

```bash
# macOS / Linux
./gradlew assembleDebug
```

- **Output:** `app/build/outputs/apk/debug/app-debug.apk`
- Signed automatically with the default debug keystore — ready to sideload directly onto a test phone.

### 2. Build Release APK

> **Note:** `app/build.gradle.kts` currently sets `isMinifyEnabled = false` and does not define a `signingConfig`, so `assembleRelease` produces an **unsigned** APK.

```powershell
# Windows
.\gradlew.bat assembleRelease
```

```bash
# macOS / Linux
./gradlew assembleRelease
```

- **Output:** `app/build/outputs/apk/release/app-release-unsigned.apk`

To generate a **signed** release APK:

- **Via Android Studio (easiest):**
  1. Go to **Build → Generate Signed App Bundle / APK…**
  2. Choose **APK** and click **Next**.
  3. Select an existing keystore or click **Create new…** (keep the `.jks` file and passwords outside Git).
  4. Select the `release` build variant and click **Create**.
- **Via command line (`keytool` + `apksigner`):**
  1. Create a keystore (one time only):
     ```bash
     keytool -genkey -v -keystore callguard-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias callguard
     ```
  2. Sign the built APK (using `apksigner` from `<Android SDK>/build-tools/<version>/`):
     ```bash
     apksigner sign --ks callguard-release.jks --out app-release-signed.apk app/build/outputs/apk/release/app-release-unsigned.apk
     ```
  3. Verify the signature:
     ```bash
     apksigner verify --verbose app-release-signed.apk
     ```

### 3. Install / Uninstall APK via ADB

```bash
# Install or update debug APK
adb install -r app/build/outputs/apk/debug/app-debug.apk

# Uninstall app (resets permissions, preferences, and call history)
adb uninstall com.example.callguard
```

### 4. Run Unit Tests

```powershell
# Windows
.\gradlew.bat testDebugUnitTest
```

```bash
# macOS / Linux
./gradlew testDebugUnitTest
```

- **HTML Report:** `app/build/reports/tests/testDebugUnitTest/index.html`
- Test suites located in `app/src/test/java/com/example/callguard/`:
  - `CallPolicyTest.kt` — policy defaults, limit/snooze calculations, confirmation window expiry, and 10s–3h bounds enforcement.
  - `CallStateNamesTest.kt` — Telecom call state and direction label mapping.
  - `DisconnectEvaluationTest.kt` — disconnect timeout evaluation, verdict logic, and direction fallback.

### 5. Run Android Lint

Lint is configured with `abortOnError = false` in `app/build.gradle.kts` so reports are always generated without failing the build.

```powershell
# Windows
.\gradlew.bat lintDebug
```

```bash
# macOS / Linux
./gradlew lintDebug
```

- **HTML Report:** `app/build/reports/lint-results-debug.html`

### 6. Clean Build Outputs

```powershell
# Windows
.\gradlew.bat clean
```

```bash
# macOS / Linux
./gradlew clean
```

### 7. Debugging, Logs & Call Recordings

- **Live Logcat (app tag):**
  ```bash
  adb logcat -s CallGuardPOC
  ```
- **In-app Diagnostics:** Open **`⋮` → Diagnostics & Logs** to view, copy, or share device info, `ROLE_DIALER` status, current policy values, and the last 25 log lines (in-memory buffer holds up to 300 lines).
- **Pull Call Recordings from device:** Recordings are saved as `.m4a` files in app-specific external storage (`CallRecordings/`):
  ```bash
  adb shell ls /sdcard/Android/data/com.example.callguard/files/CallRecordings/
  adb pull /sdcard/Android/data/com.example.callguard/files/CallRecordings/ ./recordings
  ```

---

## CI/CD & GitHub Releases

The GitHub Actions workflow at [.github/workflows/build.yml](.github/workflows/build.yml) (**Build POC APK**) runs automatically on:
- Pushes to `main` or `master`
- Pull requests
- Pushes of version tags matching `v*`
- Manual triggers (`workflow_dispatch`)

### Pipeline Steps

1. Checks out the repository and sets up JDK 17 (Temurin) + Gradle caching.
2. Runs `./gradlew --no-daemon testDebugUnitTest`.
3. Builds the debug APK (`./gradlew --no-daemon assembleDebug`).
4. Runs `./gradlew --no-daemon lintDebug` (report only).
5. Uploads workflow artifacts:
   - `callguard-poc-debug-apk` (`app/build/outputs/apk/debug/app-debug.apk`)
   - `reports` (unit test reports and `lint-results-debug.html`)

### Publishing a GitHub Release APK

Tag a commit with a `v`-prefixed tag and push it. The workflow will automatically attach `app-debug.apk` to a GitHub Release:

```bash
git tag v0.1-poc
git push --tags
```

---

## Policy Defaults & Constraints

Defined in `CallPolicy.kt` (`CallPolicy` / `CallPolicyRepository`) and persisted in `SharedPreferences` (`callguard_policy_prefs`):

| Setting | Default | Allowed Range | Settings UI Presets |
| --- | --- | --- | --- |
| **Max call duration** | `60s` (1 min) | `10s` – `10,800s` (3 hrs) | `30s`, `1m`, `5m`, `15m`, `30m`, `1h`, `3h` |
| **Snooze interval** | `60s` (1 min) | `10s` – `3,600s` (1 hr) | `30s`, `1m`, `2m`, `5m`, `10m` |
| **Confirmation window** | `30s` | `10s` – `120s` | `15s`, `30s`, `45s`, `60s` |
| **Vibration alerts** | `true` | `true` / `false` | Toggle switch |

---

## Permissions Used

| Permission | Purpose |
| --- | --- |
| `CALL_PHONE` | Place outgoing calls via `TelecomManager.placeCall()` |
| `READ_CONTACTS` | Resolve caller names/photos, show Favorites, and search contacts |
| `RECORD_AUDIO` | Optional in-call audio recording via `MediaRecorder` |
| `POST_NOTIFICATIONS` | Incoming call and duration-limit alerts (runtime prompt on Android 13+) |
| `USE_FULL_SCREEN_INTENT` | Show incoming call & confirmation alerts over the lock screen |
| `VIBRATE` | Vibration alerts when a call limit threshold is reached |
| `BIND_INCALL_SERVICE` | System-only permission protecting `POCInCallService` |

---

## Project Structure

```text
call-duration-poc/
├── .github/workflows/
│   └── build.yml                                     # CI: unit tests, APK build, lint, releases
├── docs/
│   └── Android_Call_Duration_Control_System_Design-1.docx
├── app/
│   ├── build.gradle.kts                              # App SDK versions, dependencies, lint config
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml                   # Activities, InCallService, permissions
│       │   ├── java/com/example/callguard/
│       │   │   ├── MainActivity.kt                   # Keypad, Home tab (search/favorites/history), menu
│       │   │   ├── CallActivity.kt                   # Incoming/ongoing call UI, snooze alert, DTMF, POC drawer
│       │   │   ├── SettingsActivity.kt               # Call limit, snooze, wait window, and vibration settings
│       │   │   ├── POCInCallService.kt               # Telecom InCallService, notifications, speaker routing
│       │   │   ├── ActiveCallStore.kt                # Call session state machine & disconnect verdict logic
│       │   │   ├── CallPolicy.kt                     # Policy model & SharedPreferences repository
│       │   │   ├── CallRecord.kt                     # Call history data model
│       │   │   ├── CallHistoryRepository.kt          # Local call history & CallLog sync
│       │   │   ├── CallHistoryAdapter.kt             # RecyclerView adapter for call history
│       │   │   ├── ContactHelper.kt                  # Contact lookup, favorites, and search
│       │   │   ├── ContactSearchAdapter.kt           # RecyclerView adapter for contact search results
│       │   │   ├── FavoritesAdapter.kt               # RecyclerView adapter for starred contacts
│       │   │   ├── CallRecorder.kt                   # In-call audio recorder (MediaRecorder -> .m4a)
│       │   │   ├── CallVibrator.kt                   # Vibration alerts on threshold
│       │   │   ├── DialerRoleManager.kt              # ROLE_DIALER check and request helper
│       │   │   └── CallStateLogger.kt                # Call state names & in-memory/Logcat logger
│       │   └── res/                                  # Layouts, drawables, menus, strings, themes
│       └── test/java/com/example/callguard/
│           ├── CallPolicyTest.kt
│           ├── CallStateNamesTest.kt
│           └── DisconnectEvaluationTest.kt
├── build.gradle.kts                                  # Root Gradle plugin versions
├── settings.gradle.kts                               # Module & repository configuration
├── gradle.properties                                 # JVM args & AndroidX flags
├── gradle/wrapper/                                   # Gradle 8.9 wrapper config
├── gradlew / gradlew.bat                             # Gradle wrapper scripts
└── README.md
```

---

## Troubleshooting

- **Calls are not handled by CallGuard:** Verify **Set as Default Phone** is enabled (`⋮ → Diagnostics & Logs` should show `ROLE_DIALER: HELD (OK)`).
- ***"Restricted setting"* on install:** Go to **Settings → Apps → CallGuard POC → `⋮` → Allow restricted settings**.
- **No call-limit notifications appear:** Ensure Notifications are allowed for CallGuard POC in Android system app settings (required on Android 13+).
- **Call recording fails or captures only one side:** Ensure Microphone permission is granted. Android OEMs vary in how `VOICE_COMMUNICATION` captures remote call audio; `CallRecorder` falls back to `MIC` if unavailable.
- **Gradle build fails due to Java version:** Ensure `JAVA_HOME` (or Android Studio's Gradle JDK) points to **JDK 17**.
- **ADB shows `unauthorized`:** Unlock your phone and accept the *"Allow USB debugging?"* prompt, then re-run `adb devices`.
- **Dual-SIM phone asks which SIM to use:** `POCInCallService` automatically selects the first call-capable phone account when `STATE_SELECT_PHONE_ACCOUNT` occurs.
- **APK installation fails over an existing build:** If switching between debug/release or differently signed APKs, uninstall first with `adb uninstall com.example.callguard`.
