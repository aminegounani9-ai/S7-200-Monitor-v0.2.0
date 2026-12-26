# Tests and validation status

A successful build or a passing simulation is not proof of PLC communication.

## Levels

1. **Unit tests**: `gradle :plc-core:test :app:testDebugUnitTest`. Frames, checksums, addresses, history rules and database, exports, backup integrity, AWL parsing.
2. **Protocol simulation**: same command. `SimulatedAdapter` answers as libnodave describes. It is a test fixture and is not part of the APK.
3. **USB hardware**: the phone and the adapter.
4. **Real PLC**: the CPU 226.

## Status

0.4.0-alpha10 passes 84 automated tests and lint with the official Android SDK 35.

**First successful connection, 2026-12-26, alpha7.** Galaxy A35, adapter version V00.85, bench "CPU 226 CN", firmware 02.01, Port 0, station 2, 9.6 kbit/s. 169 requests, 169 answers, no error, about 0.29 s per request.

- The CPU identifies itself, and the special memory agrees with the S7-200 manual: the model code in SMB6 is that of a CPU 226, SM0.0 is on, both ports are idle and the scan time is 1 ms.
- Inputs, outputs, markers and all 10240 bytes of V memory were read, all 0. Nothing was wired, so **no changing value has been seen yet**.
- RUN/STOP: refused (`8104`). The S7-300 request does not exist on this CPU.
- Program copy: refused (`D209`, block not found). **Explained by alpha8 the same day** (179 requests, 179 answers): the CPU lists 0 OB, 1 DB and 2 system blocks. This bench CPU holds no user program, so there is nothing to copy. To test on a CPU that runs a machine.
- SMB0 in RUN: bit 7 stays at 1, bits 5 and 6 change, SMW22 is 1. The same samples in STOP are needed before a mode can be deduced.

**First test on a wired machine, 2026-12-26, alpha8** (machine stopped, CPU 226 CN, firmware 02.01, 9.6 kbit/s): 201 requests, 201 answers, no error.

- Inputs, outputs and markers return values other than 0. They have not been compared with the lights yet.
- The program block was copied: 5044 bytes, exactly the length written in the block's own header. Not yet compared with a Micro/WIN upload.
- No input or output changed during the 20 seconds, so change detection is still not proven on hardware.
- No date is stored in V memory by this program.
- V memory agrees with the machine's operator panel, photographed about 5 minutes later: its three production totals were each found at exactly one place, as 32-bit values. This is the first check of values read from V memory against another source.
- alpha9 can mark such a stored value as a counter and shows what it counted between two readings. Tested without hardware only: no second reading of the machine exists yet. Running time from a counter is an estimate from a rate the user gives, never a measurement.

**Memory program (alpha10).** `plc-program/memorisation-s7-200.awl` was run in a small interpreter in the tests: runs, power cuts, the circular journal, and no write outside VB9000 to VB10099. It has not been imported in Micro/WIN or run in a real CPU yet.

**Earlier failures the same day** (alpha3 to alpha6): the adapter confirmed the bus configuration but never answered it. The application used the S7-300 settings and did not confirm frames. Fixed in alpha7 with the settings published by mpi-s7.

| Function | Unit | Simulation | USB hardware | Real PLC |
|---|---|---|---|---|
| Adapter detection and permission | - | - | Confirmed by the owner on 0.3.x | - |
| USB interface opening (new code) | - | - | Passed 2026-12-26 | - |
| Adapter wake-up | Passed | Passed | Passed 2026-12-26 | - |
| Adapter bus configuration | Passed | Passed | Passed 2026-12-26, 9.6 kbit/s | - |
| Connection to the CPU | - | Passed | - | Passed 2026-12-26 |
| Reading I, Q, M, V, SM | Passed | Passed | - | Real values received on a machine. To compare with the lights. |
| Reading AI, T, C | Passed | Passed | - | Answers received, all 0. Layout of T and C unknown. |
| Reading AQ | Passed | Passed | - | To do |
| CPU RUN/STOP | - | Passed | - | Refused by the CPU 226 CN. Shown as "not provided". |
| Change detection | Passed | - | - | To do |
| Reconnection | - | Passed | To do | To do |
| History database, upgrade from 0.3.x | Passed | - | - | - |
| CSV, Excel | Passed | - | - | - |
| PDF | - | - | - | - |
| Backup SHA-256 | Passed | - | - | - |
| AWL import, cross references | Passed on a written sample | - | - | To do with a real export |
| On and off periods | Passed | Passed | - | To do |
| History stored by the PLC program | Passed | Passed | - | To do with the real program |
| Copy of the program block | Passed | Passed | - | Copied on a machine, length matches the block header. To compare with Micro/WIN. |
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
