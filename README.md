# S7-200 Monitor

Read-only Android monitoring application for a Siemens S7-200 CPU 226, connected through the SIMATIC PC Adapter USB `6ES7 972-0CB20-0XA0` and USB OTG. It works offline.

**Version 0.4.0-alpha10. It connects to a real CPU 226 and reads it. Three totals in V memory agree with the machine's panel; inputs and outputs are not checked against the machine yet.** Test it only with the machine stopped and made safe. See [the validation status](docs/VALIDATION.md).

## What it does

- Reads inputs, outputs, markers, V memory, special memory, analog values, timers and counters.
- Records each change with its time, previous value and new value, and each connection loss.
- Calculates running time per day, starts and faults from the signals you name on each machine, counting only the time the PLC was really being read.
- Reads counters the PLC program keeps, such as total output, and shows what was produced between two visits, with an estimated running time if you give the machine's rate.
- Imports the running hours, starts, stops and power cuts that a small PLC program keeps while the phone is away. You load that program yourself with Micro/WIN: see [plc-program](plc-program/README.md).
- Reads dates, counters and running hours that the PLC program itself stores in memory, and keeps each record once.
- Filters the history, draws signal timelines, and exports to CSV, Excel and PDF.
- Exports data memory and archives Micro/WIN project files, with SHA-256 checks.
- Opens Micro/WIN AWL exports and builds cross references, and points to the instructions that keep a history.
- Copies the compiled program block out of the CPU to archive it and detect changes. Never tried on a real CPU yet.
- Runs a guided test that finds the bus speed, tries every read once and saves one report.
- Reports which layer failed (USB, adapter, PLC link, PLC answer) and exports the raw frames.
- Manages several PLCs. French and English.

## What it does not do

- It never writes to the PLC. Write, force, RUN/STOP control and program download do not exist in the code, and a guard refuses any request that is not a read.
- It cannot restore a PLC, turn compiled code into readable networks, or get past a CPU password.
- It cannot recover events from before monitoring started, unless the PLC program stores them itself. The CPU's own event history (see the [roadmap](docs/ROADMAP.md#cpu-event-history)) is not read yet.
- It can miss a change shorter than the refresh interval.
- The CPU RUN/STOP mode, when the CPU provides it, does not tell whether the machine is running.

## Install

Download the APK from the latest run of **Build Android APK** in the Actions tab, or from Releases.

Coming from 0.3.x: export your history, uninstall the old version, then install this one ([why](docs/AUDIT.md#installing-040-for-the-first-time)).

## Build

JDK 17, Gradle 8.9, Android SDK 35:

    cd android-source
    gradle :plc-core:test :app:testDebugUnitTest :app:assembleDebug

`plc-core` holds the protocol, the history rules and the exports, without any Android dependency. `app` holds USB access, the database and the screens.

## Documentation

- [Audit of 0.3.2](docs/AUDIT.md)
- [Protocol and sources](docs/PROTOCOL.md)
- [Tests and validation status](docs/VALIDATION.md)
- [Roadmap](docs/ROADMAP.md)

`S7-200-Monitor-Android-Project.zip` is the original 0.2.0 project, kept for reference.
