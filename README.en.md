# IP Monitor Overlay (IP 監測浮窗)

**Language / 語言**: [繁體中文](README.md) | English

A lightweight, backend-free mobile network status overlay with native **Android floating overlay** and **iOS Picture-in-Picture (PiP)** implementations. All external network checks are **disabled by default**; users opt in per session to monitor public IP, country/ISP, TCP connection latency, and local IP change history with redacted notifications while using other apps.

> **UI Language Note**: All in-app labels, notifications, and overlay status text are currently in Traditional Chinese (`zh_TW`).

## Purpose and Scope

- **Dual Overlay Styles**:
  - **Simple mode (default)**: Single-line summary `Connection · Public IP · Latency` (synthetic example: `Wi-Fi · 198.51.100.42 · 12 ms`).
  - **Full mode**: Displays public IP, country/ISP, connection type and VPN state, local IP, TCP latency, and last IP change timestamp.
- **Three-Color Status Indicator**:
  - **Green**: Online
  - **Amber**: Public IP changed within the last 60 seconds
  - **Red**: Offline (no default network, or 3 consecutive failed TCP probes when latency probing is enabled)
- **Local Network Info**: Once started, reads only local OS network APIs for connection type (Wi-Fi/Cellular/Wired/None), VPN status (`TRANSPORT_VPN` on Android; inferred from system proxy/interface names on iOS), and local IPv4 address.
- **Out of Scope**:
  - Not a VPN, proxy, encryption tool, or anonymizer—makes no guarantee of anonymity.
  - No user accounts, no backend servers, no ads, and no analytics/telemetry SDKs.
  - Not published on Google Play or the App Store; no pre-signed release binaries are distributed. Background overlay persistence and app store review compliance are unverified.

## Compatibility

| Platform | Toolchain & Minimum Requirements | Directory & Identifier |
| --- | --- | --- |
| **Android** | Android 8.0+ (`minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`), JDK 17, Gradle 8.14.9 (bin ZIP SHA-256 and CRC verified; existing Wrapper JAR retained), AGP 8.13.0, Kotlin 2.2.20 | `android/` (`io.github.ipmonitor`, version `0.2.0`) |
| **iOS** | iOS 17.0+ (iPhone), Xcode supporting project `objectVersion 77` and iOS 17 SDK or later (Swift 5; no specific minimum Xcode version verified), optional XcodeGen (when editing `project.yml`) | `ios/` (`io.github.ipmonitor`, version `0.2.0`) |

> iOS Simulator does not support full cross-app Picture-in-Picture; on physical devices, background updates are also subject to iOS scheduling and PiP lifecycle limits.

## Project Structure

```text
ip-status-overlay/
├── README.md                                  # Overview and cross-platform documentation
├── LICENSE                                    # MIT License
├── .gitignore                                 # Ignores build artifacts and signing keys
├── android/                                   # Native Android app (Gradle 8.14.9 / AGP 8.13.0 / Kotlin 2.2.20)
│   ├── README.md                              # Android-specific notes
│   ├── build.gradle.kts / settings.gradle.kts / gradle.properties
│   ├── gradlew / gradlew.bat / gradle/        # Gradle 8.14.9 Wrapper & version catalog (existing Wrapper JAR retained)
│   ├── signing/keystore.properties.example    # Reference template (not read automatically)
│   └── app/src/
│       ├── main/                              # AndroidManifest, Kotlin sources, resources
│       └── test/java/io/github/ipmonitor/     # JUnit 4 offline unit tests
└── ios/                                       # Native iOS app (SwiftUI + PiP)
    ├── README.md                              # iOS-specific notes
    ├── project.yml                            # XcodeGen spec (signing disabled by default)
    ├── IPMonitor.xcodeproj/                   # Xcode project
    ├── Generated/Info.plist                   # App Info.plist
    ├── PrivacyInfo.xcprivacy                  # Apple Privacy Manifest (UserDefaults CA92.1)
    ├── Sources/                               # Swift sources
    └── Tests/IPMonitorTests.swift             # XCTest offline unit tests
```

## Platform Permissions and Overlay Mechanisms

| Aspect | Android (`android/`) | iOS (`ios/`) |
| --- | --- | --- |
| **Overlay Mechanism** | Foreground service `OverlayService` (`foregroundServiceType="specialUse"`) attaches a `TYPE_APPLICATION_OVERLAY` view via `WindowManager`. Tap to expand/collapse in Full mode, drag to move, long-press to open settings | `PiPManager` drives `AVPictureInPictureController` + `AVSampleBufferDisplayLayer` with `PiPFrameRenderer` rendering status frames into `CVPixelBuffer`/`CMSampleBuffer`. Drag to corners, pinch to resize, or stash at screen edge |
| **Required Permissions / Capabilities** | `SYSTEM_ALERT_WINDOW` (Display over other apps), `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `INTERNET`, `ACCESS_NETWORK_STATE` | `UIBackgroundModes: [audio]` with `AVAudioSession(.playback, .mixWithOthers)` to sustain PiP in background (no audio output) |
| **Optional Permissions** | `POST_NOTIFICATIONS` (Android 13 / API 33+, for IP change alerts; denying does not affect overlay or local history) | `UNUserNotificationCenter` local notifications (denying does not affect PiP or local history) |
| **Lifecycle** | `START_NOT_STICKY`, no boot auto-start; stops automatically if overlay permission is revoked | User must tap Start Monitoring and Open PiP in-app; polling pauses if iOS suspends the app |

## Outbound Toggles, Data Flow, and Stopping

### 1. Opt-In External Checks (Zero Outbound by Default)

Both platforms start with **all external checks off**:

- The following four toggles **default to `false`** and are stored **in memory for the current session only** (never persisted to `SharedPreferences` or `UserDefaults`, so restarts or upgrades never treat display preferences as outbound consent):
  1. **Query Public IP** (`1.1.1.1`, `api.ipify.org`)
  2. **Query Country & ISP** (`ipinfo.io`, `ipwho.is`) — requires Query Public IP
  3. **Probe TCP Latency** (`1.1.1.1:443`, `8.8.8.8:443`)
  4. **IP Change Alerts & Local History** — requires Query Public IP
- Disabling Query Public IP automatically disables Country & ISP and IP Change Alerts & Local History.

### 2. Display Toggles vs. Stopping Monitoring

- **Hiding fields does not stop outbound checks**: Toggling visibility switches (public IP, connection info, latency) or closing the iOS PiP window only changes what is rendered; background monitoring and enabled queries continue.
- **Stopping individual checks**: Turning off any outbound toggle takes effect immediately, advancing an internal generation token so affected in-flight requests and stale post-network-switch results are canceled or discarded without updating the UI or firing new alerts (requests already sent, history commits already started, and delivered notifications cannot be recalled).
- **Stopping monitoring completely**:
  - **Android**: Tap Stop Overlay in the main screen or Stop on the persistent foreground notification to terminate `OverlayService` and remove the overlay (revoking `SYSTEM_ALERT_WINDOW` also stops the service automatically).
  - **iOS**: Tap Stop Monitoring in the main screen to cancel all loops and clear live state.
  - Note: Stopping monitoring while keeping the app process alive retains your current session's outbound toggle selections in memory until the process exits, after which all outbound toggles reset to off.

### 3. External Endpoints and Visible Data

Only when the corresponding toggle is enabled does the app contact these public endpoints:

| Purpose | Primary Endpoint | Fallback Endpoint | Visible Data & Response Hardening |
| --- | --- | --- | --- |
| Public IP | `https://1.1.1.1/cdn-cgi/trace` | `https://api.ipify.org` | Endpoint sees device egress public IP, timestamp, and standard HTTPS metadata (proxies, DNS, or ISPs may also observe destinations). Parses IPv4 and IPv6 (IPv6 temporary address rotation may trigger change alerts). Cache and HTTP redirects disabled (Android does not explicitly disable cookies; iOS sets `httpCookieStorage` to `nil`), 5 s timeout, 64 KiB max body, rejects NUL and control characters; country codes returned by IP endpoints are discarded when Country & ISP is off |
| Country & ISP | `https://ipinfo.io/json` | `https://ipwho.is/` | Same as above; no IP query parameter sent; metadata is merged only if returned IP matches step 1 (`ASxxxx` prefix stripped) |
| TCP Latency | `1.1.1.1:443` | `8.8.8.8:443` | Endpoint sees device egress public IP and TCP connect timing (2 s timeout; 3 consecutive failures mark offline, 1 success recovers) |

> **Privacy Boundary**: The app never sends history, local IP, or VPN state as request parameters, and attaches no account IDs or custom tracking parameters. However, third-party logging, quotas, terms, and retention policies are unverified and outside this project's control. Frequent polling and overlay updates consume battery and data. Do not rely on this tool for anonymity or anti-tracking.

## Notifications, Local History, and Backup Exclusion

- **Redacted Notifications**: IP change alerts display only a generic message (no raw IP address in notification banners or lock screens).
- **Local 50-Entry History**: When IP Change Alerts & Local History is enabled (even if system notification permission is denied), the app stores the last 50 full change records in the app sandbox (timestamp, old IP, new IP, country, ISP, connection type, VPN flag). Both platforms store plain JSON without additional application-layer encryption. History is collapsed by default in-app until the user toggles Reveal History (automatically collapsed when iOS leaves the foreground; hide sensitive fields and collapse history before screen sharing). Disabling alerts does not delete existing history, clearing only resets the current history file (never recalling notifications, screenshots, prior backups, or third-party logs), and a redacted notification may still be delivered if writing history fails.
- **Write Safety & Corrupt-File Protection**:
  - **Android**: Stored in app-private `filesDir/ip-history.json`, written via temp file + `fsync` + atomic rename. Corrupt files block appends and are preserved untouched until the user explicitly confirms Clear History.
  - **iOS**: Stored in `Application Support/IPMonitor/history.json`, written with `[.atomic, .completeFileProtection]`; the file may be inaccessible while the device is locked. **If initial read fails, the original file is preserved and both writes and clearing are locked** until the device is unlocked and Reload History succeeds. If corruption persists, preserve the original file for recovery.
- **Backup Exclusion**:
  - **Android**: `AndroidManifest.xml` sets `android:allowBackup="false"` and `android:usesCleartextTraffic="false"`, while `backup_rules.xml` and `data_extraction_rules.xml` exclude all cloud backup and device-transfer domains (behavior may vary by OEM).
  - **iOS**: Sets `isExcludedFromBackup = true` and `FileProtectionType.complete` on both the history directory and file; general display preferences in `UserDefaults` may still be included in system backups.
  - **Device Verification Notice**: Backup exclusion, lock-screen protection, and background stopping behavior on both platforms remain pending physical-device verification.

## Installation, Building, and Offline Tests

### Android Offline Unit Tests & Unsigned Build

See [android/README.md](android/README.md) for additional notes. Prepare JDK 17 and Android SDK 35 (`JAVA_HOME`, `ANDROID_HOME`).

- **Wrapper & Distribution Verification**: `android/gradle/wrapper/gradle-wrapper.properties` pins Gradle **8.14.9** with the official bin ZIP SHA-256 (`a74b0d619ee5e00f660528209c00d653b176ff2bdd98f449573c5817c74cb8ff`) and CRC verified; the existing launch scripts and Wrapper JAR are retained under Apache-2.0. Note that the distribution ZIP checksum does not cover unpacked caches or third-party dependencies, and no full dependency verification lockfile is included.
- **Build Limits & Untested Notice**: **A Gradle build has not been completed in this revision**, and full AGP 8.13.0, Kotlin 2.2.20, signing, and device behaviors remain to be verified independently. Only attempt the command below inside an isolated environment without signing keys and with trusted distribution archives and dependency caches already staged (`--offline` cannot prevent the wrapper from downloading the Gradle distribution on first run if missing locally):

```sh
cd android
sh gradlew --offline --no-daemon testDebugUnitTest assembleRelease
```

- **Intended Scope (Not Verified via Gradle Build in This Revision)**:
  - `testDebugUnitTest` targets `MonitorLogicTest.kt` (offline JUnit 4 unit tests with no external network calls), covering IP change detection, 3-failure offline/recovery logic, IPv4/IPv6 validation and response sanitization, fallback order, 50-entry cap, corrupt-file preservation, and overlay formatting.
  - `assembleRelease` produces an unsigned release APK (`app/build.gradle.kts` sets `signingConfig = null` and does not check or load `signing/keystore.properties`; release signing must be managed externally with your own keystore—never place or commit keystores in this directory).

### iOS Offline Unit Tests & Build

See [ios/README.md](ios/README.md) for additional notes. On macOS with an Xcode version supporting project `objectVersion 77` and iOS 17 SDK or later, run unsigned offline simulator tests:

```sh
cd ios
xcodebuild test -project IPMonitor.xcodeproj -scheme IPMonitor \
  -destination 'platform=iOS Simulator,name=iPhone 16' CODE_SIGNING_ALLOWED=NO
```

- **Expected Results**: Runs `Tests/IPMonitorTests.swift` (offline XCTest) covering response parsing, control-character/size-cap rejection, ISP/country mapping, IP change detection, 50-entry history and read-failure write lock, and 3-failure offline/recovery logic.
- **Device Installation**: `ios/project.yml` defaults to `CODE_SIGNING_ALLOWED: 'NO'` and `DEVELOPMENT_TEAM: ''`. Before running on a physical iPhone, open `ios/IPMonitor.xcodeproj` in Xcode, configure your Team and a unique Bundle Identifier under **Signing & Capabilities**. Run `xcodegen generate` if you modify `project.yml`.

### Synthetic Display Example

With outbound checks enabled and synthetic data (RFC 5737 documentation IP `198.51.100.42`):

- **Simple mode**: `Wi-Fi · 198.51.100.42 · 12 ms`
- **Full mode (expanded)**: Shows public IP `198.51.100.42`, country/ISP, connection type and VPN state, local IP, latency `12 ms`, and last change time.

## Troubleshooting

| Symptom | Likely Cause | Suggested Action |
| --- | --- | --- |
| Public IP or latency shows waiting / `-- ms` after starting | All outbound checks default to off | Enable Query Public IP, Country & ISP, or TCP Latency toggles as needed |
| Country & ISP or IP Change Alerts toggle is disabled | Both depend on Query Public IP | Enable Query Public IP first |
| Android overlay fails to start | Missing Display over other apps permission or OEM background restrictions | Grant `SYSTEM_ALERT_WINDOW` and check battery/background restrictions |
| iOS reports PiP unsupported or pauses in background | Running on Simulator, PiP disabled in Settings, or iOS suspended the app | Test on a physical iPhone with Settings → General → Picture in Picture enabled |
| History shows read/write error with original file preserved | Corrupt history JSON triggered write protection | On iOS, resolve the file issue and tap Reload History; on Android, confirm Clear History if old records are no longer needed |
| History still records changes after denying notifications | Notification permission only controls banners, not local logging | Turn off IP Change Alerts & Local History to stop recording |

## License

Project source code is licensed under the [MIT License](LICENSE).

The bundled Gradle wrapper scripts and JAR under `android/` are separately licensed under **Apache-2.0**; retain the script headers and `META-INF/LICENSE` inside the JAR when redistributing. Before publishing or redistributing, verify icon/vector asset rights, third-party service terms, third-party binary licenses, and package identifier ownership.
