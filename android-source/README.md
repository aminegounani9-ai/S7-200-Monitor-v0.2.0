# S7-200 Monitor – Android USB Diagnostic

Android diagnostic starter for a Samsung Galaxy A35 and Siemens SIMATIC PC Adapter USB `6ES7 972-0CB20-0XA0`, intended for a Siemens S7-200 CPU 226.

## Current, verified scope

- Enumerates USB devices through Android USB Host.
- Identifies a device by USB Vendor ID `0x0908` (decimal 2312), as reported by the user.
- Requests Android USB permission.
- Displays the Product ID supplied by Android, interfaces, interface class/subclass/protocol, and endpoint direction/type/address/packet size.
- Copies the diagnostic report to the clipboard.
- French/English UI.

## Not implemented / not verified

This build does **not** implement Siemens PPI, does not establish a PLC session, and does not read actual CPU RUN/STOP, I/Q bits, memory, firmware, or PLC program. USB enumeration is not proof of PPI compatibility. Do not treat any placeholder as live PLC data.

The Siemens PC Adapter USB is normally used with Siemens Windows drivers and STEP 7 Micro/WIN. An Android USB Host driver and a validated PPI implementation are still required. Do not attempt write, force, output control, or program download/upload until a safe and supported read-only communication path has been proven.

## Build APK with GitHub Actions

1. Push this folder's contents to a GitHub repository (root must contain `settings.gradle.kts`).
2. Open **Actions** → **Build Android APK** → **Run workflow**.
3. Download artifact `S7-200-Monitor-debug-apk` from the completed run.
4. Install the debug APK on Android and grant USB access when prompted.

## Build requirements

- JDK 17
- Android SDK platform 35 and build-tools 35.0.0
- Gradle 8.9 (provided by the GitHub Actions workflow)

Package: `com.s7monitor.usb`
Version: `0.2.0-usb-diagnostic`
