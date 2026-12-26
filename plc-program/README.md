# Memory program for the S7-200

`memorisation-s7-200.awl` makes a CPU 226 keep running hours, starts, stops and power cuts without the phone. The application only reads the result. It never loads or changes a PLC program.

**Status:** its logic passes a simulation. It has not been imported in Micro/WIN or run in a real CPU yet. Test it on a spare CPU first.

## Memory used

Everything is in VB9000 to VB10099. The first start erases that range, so no other program may use it.

| Address | Content |
|---|---|
| VD9000 | Running time in seconds |
| VD9004 | Number of starts |
| VW9008 | Next journal line, 0 to 99 |
| VW9010 | 16#5337, shows that this program is present |
| VB9012 | PLC clock, 8 bytes, then the event code in VW9020 |
| V9022.0, V9022.1 | Machine was running, machine is running |
| VB9030 | Clock at the last second seen running |
| VB9100 | Journal: 100 lines of 10 bytes, a date (8 bytes) then a code (2 bytes) |

Codes: 1 start, 2 stop, 3 stop by a power cut or a change to STOP.

## Limits

- The signal is read once per second, so each run is right to about one second. Pulses shorter than a second can be missed.
- After 100 lines (about 50 runs) the oldest are replaced. The total hours and starts are never lost that way.
- V memory lasts a limited time without power unless a battery cartridge is fitted.
- Dates come from the PLC clock. Set it with Micro/WIN.

## Use on a spare CPU

Import the file in a new Micro/WIN project, compile, set the clock, load it, and switch to RUN. Wire a volt-free "machine running" contact to I0.0, or change I0.0 in network 1 of SBR0.

## Use in a machine's own CPU

Do not load this file as it is: it would replace the machine's program. First upload the original project and keep a copy of it. Then check in the cross reference that VB9000 to VB10099 and the subroutine numbers are free, add these blocks to the original program, and use the machine's real running signal. Load the program block only: loading the data block can erase the machine's settings and counters. The machine must be stopped and made safe.
