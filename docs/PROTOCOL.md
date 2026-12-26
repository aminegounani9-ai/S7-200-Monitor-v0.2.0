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
| Adapter frames and messages | [libnodave](https://github.com/netdata-be/libnodave): `nodave.c` ("MPI3" functions), `usbGlue.c`, `usb2mpi-Linux-2.6/readme` | Published open source, not Siemens documentation. Its readme says this is the only protocol the USB adapter understands. |
| Same protocol with an S7-200 | None found | **Unproven** |
| S7 read requests to an S7-200 | libnodave `testPPI.c`, and published PPI captures | Good. The request for VB100 is compared byte for byte in the tests. |
| PPI support of the adapter | [Siemens manual](https://support.industry.siemens.com/cs/attachments/16983464/PC_Adapter_USB_e.pdf) | Firmware V1.1 or later. The host commands are not described. |
| CPU mode (status list 0x0424) | S7-300/400 | Unknown on an S7-200. Shown as "not provided" if refused. |
| Timer and counter layout | None | Shown as raw bytes |

## Adapter frame

    7E  control  length  (255 - length)  payload  crcLo crcHi  7E
    7E  control  crcLo crcHi  7E

The checksum is CRC-16/X.25 between the flags. libnodave computes it with a longer formula; both were compared for every length from 1 to 254 and give the same result.

## Connection sequence

1. Wake-up `FC`, which agrees the frame number. Answers: `CE` start at 0, `88` to `8F` "I expect frame 0 to 7", `F8` reset first with `CA`. libnodave lists only `8A` to `8D`. The general rule is our deduction from its comments and from the `89` seen on the real adapter on 2026-12-26.
   When the configuration gets no answer, the guided test also sends the version request `01 0D 02`. libnodave uses it with the serial PC adapters of the same family. Its use on the USB adapter is an assumption. It stays inside the adapter.
2. Bus configuration `01 03 02 17 ..`, with the speed and the local station.
3. Adapter start `01 08 02`.
4. Connection request to the PLC station (`E0`), then confirmation (`D0`).
5. S7 setup, then read requests. Each answer is acknowledged with `B0`.
6. Release of the connection (`80`) and of the bus (`01 04 02`).

## Bus mode

This configuration puts the adapter in **MPI** mode. The configuration bytes for PPI mode are not published. If the CPU does not answer in MPI mode, they have to be captured: record the USB traffic with Wireshark and USBPcap on a Windows PC while Micro/WIN connects to the CPU through this adapter.

## Read-only protection

`S7ReadOnlyGuard` checks each S7 request just before it is sent. It lets through setup (`F0`), read variable (`04`), read status list, and the upload steps below for two blocks. Everything else is refused, including write, force, RUN, STOP, clock, block delete and program download. The code contains no builder for those requests.

The adapter still takes part in the bus as a station, so it can disturb another master even though it writes nothing.

## Copy of the program block

Three S7 services copy a block out of the CPU: start `1D`, next part `1E`, end `1F`. Block names on an S7-200 are `_0800001A` for the program and `_0A00001A` for the data block.

| Point | Source |
|---|---|
| Requests and answer layout | libnodave: `initUpload`, `doUpload`, `endUpload`, used by its S7-200 test `testPPI.c` |
| Same requests and block names, reported on CPU 214 and 222 | [open-ppi-bridge](https://github.com/humbertogamez23/open-ppi-bridge). It keeps one header byte as data; libnodave's layout is used here. |
| Through this adapter, on a CPU 226 | **Unproven** |

The guard accepts only these exact names. The system block `_0B00000A` is refused because it holds the password settings. The end request is always sent, even after an error. A CPU protected by a password refuses, and nothing here works around that.

The result is compiled code, without symbol names or comments. No reliable published decoder was found, so the application archives the block and compares copies, but does not show it as a program.

## History stored by the PLC program

The program can store the result of `READ_RTC`: year, month, day, hour, minute, second in BCD, a reserved byte, then the day of the week (1 is Sunday). "Find dates" searches V memory for that pattern, with a matching day of the week. It suggests places; it does not know what they mean. Journals are read twice, and only records present in both readings are kept, because the PLC can write during a reading.
