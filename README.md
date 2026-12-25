# S7-200 Monitor — Android PPI read-only development

Android application for Samsung Galaxy A35 / Android 16 and Siemens S7-200 CPU 226 with SIMATIC PC Adapter USB `6ES7 972-0CB20-0XA0`.

## Version 0.3.1 — persistent I/O history

### Included in source
- USB Host enumeration for exact adapter ID `0908:0004`.
- Android USB permission and Bulk IN/OUT interface claim.
- PPI SD1/SD2 frame handling.
- Experimental S7 Setup Communication and READ AREA request path.
- Read-only input (I) and output (Q) area read requests.
- Initial 16-byte read windows for I0–I15 and Q0–Q15.
- One-second polling target after a successful connection.
- Local SQLite history stored on the Android phone.
- History viewer (latest 500 records, total count) and CSV export (latest 5,000 records).
- History records are written only for the first valid sample and subsequent I/Q changes; unchanged polling cycles are not duplicated.
- History survives app close/restart because it is stored in the app database.
- French / English labels and explicit connection/error reporting.
- No PLC write, force, stop/start, clock change, or program-transfer functions.

### Historical data limitation

This app cannot recover events that happened before monitoring began unless the PLC program already stores those events in an accessible memory area or data log. The new local history begins when the app first receives a valid I/Q sample. It records only changes observed while the phone is connected and monitoring.

The PLC's existing program/data blocks are not automatically scanned or decoded as a machine-event log. Reading arbitrary PLC memory requires knowing the actual program's data layout and validating supported S7-200 PPI memory access. No PLC program is modified by this app.

### Hardware-validation status — NOT YET VERIFIED

This is an **experimental implementation, not a verified working PLC monitor**. The PPI/S7 request path has not yet been validated on the user's physical CPU 226. USB interface detection alone does not prove PPI communication.

Current assumptions and limitations:
- PLC PPI station address 2 (usual default) and local PG address 0.
- The adapter passes a PPI serial byte stream through USB bulk endpoints.
- Android does not yet configure the adapter's baud rate/parity through a verified adapter-specific API.
- Do not interpret the current code as having successfully auto-detected 9.6 / 19.2 / 187.5 kbit/s.
- CPU RUN/STOP status is not implemented and must not be inferred from I/Q values.
- Actual I/O span depends on CPU configuration and installed expansion modules.

PPI commonly uses 8 data bits, even parity, one stop bit. Supported rates depend on CPU and adapter configuration. This still needs physical testing and a verified serial configuration path for this exact Siemens adapter firmware.

### Build APK

GitHub Actions builds the Android project from `android-source/` on pushes to `main`.

1. Open the Actions tab.
2. Select **Build Android APK**.
3. Open the latest successful run.
4. Download the APK artifact shown by that run.

The debug APK is not a production-signed release. A successful build proves compilation only, not live PLC communication.

## Build configuration
- JDK 17
- Android SDK platform 35
- Gradle 8.9
- Application ID: `com.s7monitor.usb`
- Version: `0.3.1-persistent-history`

The full Android Studio project archive remains in the repository as `S7-200-Monitor-Android-Project.zip`.
