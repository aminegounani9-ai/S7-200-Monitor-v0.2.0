# S7-200 Monitor — Android USB / PPI development

Android diagnostic starter for a Samsung Galaxy A35 and Siemens SIMATIC PC Adapter USB `6ES7 972-0CB20-0XA0`, intended for a Siemens S7-200 CPU 226.

## Version 0.2.1 — USB interface diagnostic

- Android USB Host device enumeration.
- Matches the exact Siemens adapter USB identity `0908:0004`.
- Requests Android USB permission.
- Displays Product ID, interfaces, interface class/subclass/protocol and endpoint details.
- Opens/claims the Bulk IN/OUT USB interface on request and reports success/failure.\n- Releases the USB interface when closed or the activity is destroyed.\n- Copies the diagnostic report to the clipboard.
- French / English interface.
- Clearly separates USB detection from PLC/PPI connection status.

## Important limitations

**This version still does not establish a validated Siemens PPI/S7 session and does not read PLC data.** The new interface test only proves that Android can claim the USB Bulk IN/OUT interface. It does not read actual CPU RUN/STOP, I/Q states, memory, firmware, or PLC program. Any I/O values shown as unavailable are placeholders, not live data.

USB enumeration does not prove PPI compatibility. The adapter's PPI communication path, baud/profile setup, token handling, and S7 read request/response must still be validated. The Siemens PC Adapter USB is normally used with Siemens Windows drivers and STEP 7 Micro/WIN.

The app is intended as read-only diagnostics. Do not use Write, Force, output control, or program download/upload.

## Build APK\n\nGitHub Actions now builds on changes to the maintained `android-source/` project as well as other pushes to `main`.

1. Open the **Actions** tab.
2. Select **Build Android APK**.
3. Press **Run workflow** (or push a commit to `main`).
4. Open the completed workflow run and download artifact `S7-200-Monitor-debug-apk`.

The APK is a debug build. It has not yet been validated against a physical S7-200 / PC Adapter PPI connection.

## Build configuration

- JDK 17
- Android SDK platform 35
- Gradle 8.9
- Application ID: `com.s7monitor.usb`
- Version: `0.2.1-usb-interface-test`

The complete Android Studio project is stored in `S7-200-Monitor-Android-Project.zip`.


## Experimental PPI transport development

The Android source now includes an experimental USB bulk transport and PPI SD1/SD2 framing/exchange layer. It is not yet validated against a physical CPU 226. Adapter baud-rate/profile configuration and S7 read-PDU construction/decoding remain unverified; live RUN/STOP and I/Q values are not claimed. The implementation remains read-only at the application feature level.
