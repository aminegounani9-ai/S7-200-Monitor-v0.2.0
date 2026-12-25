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
