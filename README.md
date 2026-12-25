# S7-200 Monitor — Android PPI read-only development

Android application for Samsung Galaxy A35 / Android 16 and Siemens S7-200 CPU 226 with SIMATIC PC Adapter USB `6ES7 972-0CB20-0XA0`.

## Version 0.3.0 — experimental PPI/S7 read test

### Included
- USB Host enumeration for the exact adapter ID `0908:0004`.
- Android USB permission and Bulk IN/OUT interface claim.
- PPI SD1/SD2 frame handling.
- Read-only S7 Setup Communication request and response validation.
- Read-only S7 READ AREA requests for the input area (I) and output area (Q).
- Initial 16-byte read windows for I0–I15 and Q0–Q15.
- Live refresh target: 1 second.
- Change history (up to 5,000 change records) and CSV export.
- French / English labels and explicit connection/error reporting.
- No PLC write, force, stop/start, clock change, or program upload/download code.

### Important hardware-validation status

This is an **experimental implementation, not a verified working PLC monitor**. It compiles the PPI/S7 request path, but has not yet been validated on the user's physical CPU 226. The USB interface test alone is not proof of PPI communication.

The code currently assumes:
- PLC PPI station address 2 (the usual S7-200 default).
- Local programming station address 0.
- The adapter can pass the PPI serial byte stream through its USB bulk endpoints.

**Baud-rate limitation:** the Android implementation does not yet configure the adapter's serial baud rate or parity through a verified adapter-specific API. PPI commonly uses 8 data bits, even parity, one stop bit; supported S7-200 PPI rates depend on CPU/adapter configuration. Do not interpret the current code as having successfully auto-detected 9.6 / 19.2 / 187.5 kbit/s. This needs hardware testing and, if necessary, a verified serial configuration path for this exact Siemens adapter firmware.

### CPU RUN/STOP

RUN/STOP is intentionally shown as unavailable. No unverified CPU-state query is sent, and no state is fabricated. A supported, validated S7-200 diagnostic method still needs to be implemented.

### I/O interpretation

The app requests 16 bytes from each I/Q area. A successful S7 response will be required before displaying those bits as PLC values. A failed/invalid response must remain an error, never be replaced with sample values. The actual valid I/O span depends on the CPU configuration and installed expansion modules.

### Build APK

GitHub Actions builds the Android project from `android-source/` on pushes to `main`.

1. Open the Actions tab.
2. Select **Build Android APK**.
3. Open the latest successful run.
4. Download artifact `S7-200-Monitor-debug-apk`.

The debug APK is not a production-signed release. A successful build proves compilation only, not live PLC communication.

## Build configuration
- JDK 17
- Android SDK platform 35
- Gradle 8.9
- Application ID: `com.s7monitor.usb`
- Version: `0.3.0-ppi-read-test`

The full Android Studio project archive remains in the repository as `S7-200-Monitor-Android-Project.zip`.
