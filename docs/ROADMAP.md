# Roadmap

"Written" means implemented and tested without hardware. Nothing is finished until the last column of [VALIDATION.md](VALIDATION.md) says so.

| Phase | Content | Status |
|---|---|---|
| 1. Communication | Adapter protocol, S7 reads, read-only guard, reconnection, diagnostics | Written. **Needs the CPU.** |
| 2. Monitoring | I/Q/M, watch list, CPU mode, foreground service | Written. Needs the CPU. |
| 3. History | Changes, interruptions, filters, timeline, CSV, Excel, PDF | Written. Needs the CPU. |
| 4. Backup | Partial data export, project file archive, SHA-256, ZIP, comparison | Written. Program backup and restore not started: they depend on phase 1. |
| 5. Program | AWL import, blocks, networks, cross references | Written. Upload from the CPU not started: it depends on phase 1. |
| 6. Interface | Twelve modules, French and English | First version. Arabic not started. |
| 7. Hardware validation | Procedure in VALIDATION.md | To do |

## Next

1. Run the first hardware test and study its log.
2. Depending on the result: tune MPI mode, or capture PPI mode from Micro/WIN.
3. Validate each memory area against Micro/WIN, then the timer and counter layout.
4. Look for event logs, counters and timestamps in the PLC program, from its AWL export.
5. Study program upload on a CPU outside production.

## CPU event history

An S7-200 does not record when its inputs and outputs switched. Those times exist only if the PLC program stores them, or from the moment this app starts recording.

Some CPUs do keep a short time-stamped list of their own events: power-up, change to RUN, fatal errors. Micro/WIN shows it as "Event History". This comes from user reports ([PLCtalk](https://www.plctalk.net/threads/seimens-s7-200-history-log-after-power-loss.102088/), [Industrial Monitor Direct](https://industrialmonitordirect.com/blogs/knowledgebase/resolving-s7-200-history-log-unavailable-after-power-cycle)), which describe it on a CPU 226 with firmware 2.01 and not on 1.23. The dates are right only if the CPU clock is set.

No published request reads this list, so the app does not try. A capture of Micro/WIN opening Event History would be the first step.
