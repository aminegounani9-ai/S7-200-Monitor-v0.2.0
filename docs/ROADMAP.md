# Roadmap

"Written" means implemented and tested without hardware. Nothing is finished until the last column of [VALIDATION.md](VALIDATION.md) says so.

| Phase | Content | Status |
|---|---|---|
| 1. Communication | Adapter protocol, S7 reads, read-only guard, reconnection, diagnostics | Works on a real CPU 226 CN. |
| 2. Monitoring | I/Q/M, watch list, CPU mode, foreground service | Written. Needs the CPU. |
| 3. History | Changes, interruptions, on/off periods, history stored by the PLC program, filters, timeline, CSV, Excel, PDF | Written. Needs the CPU. |
| 4. Backup | Partial data export, project file archive, SHA-256, ZIP, comparison | Written. Full backup and restore not started. |
| 5. Program | AWL import, blocks, networks, cross references | Written. A copy of the compiled block can be read; needs the CPU. Decoding it not started. |
| 6. Interface | Fourteen modules, French and English | First version. Arabic not started. |
| 7. Hardware validation | Procedure in VALIDATION.md | To do |

## Next

1. See a real input or output change and compare it with the lights.
2. Find the signal that means "running" on the first machine, from the changes recorded during one start and stop.
3. Validate each memory area against Micro/WIN, then the timer and counter layout.
4. Set up the machine history from the AWL export of the real program.
5. Copy the program block, then compare it with the AWL of the same program to study its decoding.

## CPU event history

An S7-200 does not record when its inputs and outputs switched. Those times exist only if the PLC program stores them, or from the moment this app starts recording.

Some CPUs do keep a short time-stamped list of their own events: power-up, change to RUN, fatal errors. Micro/WIN shows it as "Event History". A [presentation of Micro/WIN V4](https://www.slideserve.com/heinz/diagnostic-possibilities-with-micro-win-v4-and-s7-200-plc-s) gives 8 entries for a CPU 226. The rest comes from user reports ([PLCtalk](https://www.plctalk.net/threads/seimens-s7-200-history-log-after-power-loss.102088/), [Industrial Monitor Direct](https://industrialmonitordirect.com/blogs/knowledgebase/resolving-s7-200-history-log-unavailable-after-power-cycle)), which describe it on a CPU 226 with firmware 2.01 and not on 1.23. The dates are right only if the CPU clock is set.

No published request reads this list, so the app does not try. A capture of Micro/WIN opening Event History would be the first step.
