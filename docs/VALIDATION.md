# Tests and validation status

A successful build or a passing simulation is not proof of PLC communication.

## Levels

1. **Unit tests**: `gradle :plc-core:test :app:testDebugUnitTest`. Frames, checksums, addresses, history rules and database, exports, backup integrity, AWL parsing.
2. **Protocol simulation**: same command. `SimulatedAdapter` answers as libnodave describes. It is a test fixture and is not part of the APK.
3. **USB hardware**: the phone and the adapter.
4. **Real PLC**: the CPU 226.

## Status

0.4.0-alpha5 passes 74 automated tests and lint with the official Android SDK 35. No PLC value has been read on real hardware yet.

**First hardware result, 2026-12-26** (owner's phone, adapter and S7-200 CN). The adapter opened and answered the wake-up message, so USB transfer, framing and checksum work. It did not answer the bus configuration within 1 second, then answered later wake-ups with `89`, which the application did not know. Nothing reached the PLC. alpha4 handles `89`, waits longer, repeats the configuration and reports the bytes received.

**Second result, 2026-12-26, alpha4**: `CE`, then `89` three times in 3 seconds, all with valid checksums, and still no answer to the configuration. The adapter receives the message and confirms it, then does not carry it out. Possible causes, none proven: no 24 V or firmware on its bus side, a compatible copy with a different configuration message, or an answer slower than 3 seconds. alpha5 adds an adapter check to the guided test to tell these apart: a version request and a 15 second wait. The test used Port 0, and the owner says this adapter has worked with Micro/WIN on a PC, which makes a dead bus side less likely. The adapter may be a compatible copy: the photos do not settle it.

| Function | Unit | Simulation | USB hardware | Real PLC |
|---|---|---|---|---|
| Adapter detection and permission | - | - | Confirmed by the owner on 0.3.x | - |
| USB interface opening (new code) | - | - | Passed 2026-12-26 | - |
| Adapter wake-up | Passed | Passed | Answered 2026-12-26, `89` handled since alpha4 | - |
| Adapter bus configuration | Passed | Passed | **Failed** 2026-12-26: no answer | - |
| Connection to the CPU | - | Passed | - | To do |
| Reading I, Q, M, V, SM | Passed | Passed | - | To do |
| Reading AI, AQ, T, C | Passed | Passed | - | To do |
| CPU RUN/STOP | - | Passed | - | To do, may be refused |
| Change detection | Passed | - | - | To do |
| Reconnection | - | Passed | To do | To do |
| History database, upgrade from 0.3.x | Passed | - | - | - |
| CSV, Excel | Passed | - | - | - |
| PDF | - | - | - | - |
| Backup SHA-256 | Passed | - | - | - |
| AWL import, cross references | Passed on a written sample | - | - | To do with a real export |
| On and off periods | Passed | Passed | - | To do |
| History stored by the PLC program | Passed | Passed | - | To do with the real program |
| Copy of the program block | Passed | Passed | - | To do, refused if a password is set |
| Decoding the program block, restore | Not implemented | | | |

## First hardware test

Do this with the machine stopped and made safe, and with no other master on the cable.

1. Plug the adapter into the CPU port. Its POWER light must be on: the CPU port feeds it.
2. Plug the adapter into the phone and allow USB access.
3. Open **Guided test** and start it. It tries the configured speed, then the others, and keeps the one that works.
4. When asked, operate a harmless sensor or button by hand for 20 seconds.
5. Compare the inputs and outputs shown with the lights on the CPU.
6. Save the report, whatever the result. It holds each step and the raw frames.

The test only reads. If the CPU does not use station 2, set its address in Communication settings first.

How to read the result:

| Reported layer | Meaning |
|---|---|
| USB | Cable, OTG or permission |
| Adapter | The adapter does not understand our messages |
| PLC link | The adapter works but the CPU does not answer: speed, station or bus mode |
| PLC answer | The CPU answers and refuses a request |
