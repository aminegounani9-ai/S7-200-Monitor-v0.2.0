# Communication protocol

## Layers

| Layer | Code | Role |
|---|---|---|
| USB | `app: link/AndroidUsbPort` | Bulk transfers with adapter 0908:0004 |
| Adapter | `plc-core: adapter/` | Frames, bus configuration, connection to one station |
| S7 | `plc-core: s7/` | Setup, read variable, read status list |
| PLC memory | `plc-core: plc/` | Areas and addresses |

## Sources and confidence

| Subject | Source | Confidence |
|---|---|---|
| Adapter frames and messages | [mpi-s7](https://github.com/st-one-io/mpi-s7), written for this USB adapter (0908:0004), and [libnodave](https://github.com/netdata-be/libnodave) ("MPI3" functions) | Two published open source projects that agree on the frames. Not Siemens documentation. |
| Bus settings for an S7-200 (PPI) | mpi-s7: `src/mpi-adapter/mpiAdapter.js`, `plcType: 's7-200'` | One published source. **Confirmed on 2026-12-26** with a CPU 226 CN and adapter V00.85: `C9` gives `E=031A`, then `C0` is accepted. |
| S7 read requests to an S7-200 | libnodave `testPPI.c`, and published PPI captures | Good. The request for VB100 is compared byte for byte in the tests. |
| PPI support of the adapter | [Siemens manual](https://support.industry.siemens.com/cs/attachments/16983464/PC_Adapter_USB_e.pdf) | Firmware V1.1 or later. The host commands are not described. |
| CPU mode (status list 0x0424) | S7-300/400 | Refused by the CPU 226 CN (`8104`). Shown as "not provided". |
| Timer and counter layout | None | Shown as raw bytes |

## Adapter frame

    7E  control  length  (255 - length)  payload  crcLo crcHi  7E
    7E  control  crcLo crcHi  7E

The checksum is CRC-16/X.25 between the flags. libnodave computes it with a longer formula; both were compared for every length from 1 to 254 and give the same result.

## Frame numbers

A data frame carries its own number in bits 4 to 6 and the number expected from the other side in bits 0 to 2. `88` to `8F` confirms a frame: "I expect number 0 to 7". Each data frame must be confirmed. The same confirmation received twice is a keep-alive and is sent back.

## Connection sequence

1. Wake-up `FC`. `CE` means ready, numbers start at 0. Any other answer is a leftover of an earlier session, which is ended with `CA` first.
2. Version request `01 0D 02`.
3. Bus configuration `01 03 02 ..`, 35 bytes, with the speed, the local station and the S7-200 settings. An answer `E=....` is an error. `E=031A` (no station found) is tried once more with the second flag value of mpi-s7.
4. Connection request to the PLC station (`E0`), then confirmation (`D0`, `05`).
5. S7 setup, then read requests. Each answer is acknowledged with `B0`.
6. Release of the connection (`80`), of the bus (`01 04 02`), then end of the session (`CA`).

Up to 0.4.0-alpha6 the application sent libnodave's 23-byte configuration for the S7-300 and did not confirm frames. The real adapter confirmed that configuration but never answered it (log of 2026-12-26).

The protocol facts come from these projects. No code was copied from them.

## Read-only protection

`S7ReadOnlyGuard` checks each S7 request just before it is sent. It lets through setup (`F0`), read variable (`04`), read status list, list blocks (types, then the numbers of `08` or `0A` only), and the upload steps below for two blocks. Everything else is refused, including write, force, RUN, STOP, clock, block delete and program download. The code contains no builder for those requests.

The adapter still takes part in the bus as a station, so it can disturb another master even though it writes nothing.

## Copy of the program block

Three S7 services copy a block out of the CPU: start `1D`, next part `1E`, end `1F`. Block names on an S7-200 are `_0800001A` for the program and `_0A00001A` for the data block.

| Point | Source |
|---|---|
| Requests and answer layout | libnodave: `initUpload`, `doUpload`, `endUpload`, used by its S7-200 test `testPPI.c` |
| Same requests and block names, reported on CPU 214 and 222 | [open-ppi-bridge](https://github.com/humbertogamez23/open-ppi-bridge). It keeps one header byte as data; libnodave's layout is used here. |
| Through this adapter, on a CPU 226 CN | The request is understood. The first CPU answered `D209`, block not found, and its block list shows it holds no program block. |

The guard accepts only these exact names. The system block `_0B00000A` is refused because it holds the password settings. The end request is always sent, even after an error. A CPU protected by a password refuses, and nothing here works around that.

The result is compiled code, without symbol names or comments. No reliable published decoder was found, so the application archives the block and compares copies, but does not show it as a program.

## History stored by the PLC program

The program can store the result of `READ_RTC`: year, month, day, hour, minute, second in BCD, a reserved byte, then the day of the week (1 is Sunday). "Find dates" searches V memory for that pattern, with a matching day of the week. It suggests places; it does not know what they mean. Journals are read twice, and only records present in both readings are kept, because the PLC can write during a reading.
