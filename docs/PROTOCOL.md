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

1. Wake-up `FC`, which agrees the frame number.
2. Bus configuration `01 03 02 17 ..`, with the speed and the local station.
3. Adapter start `01 08 02`.
4. Connection request to the PLC station (`E0`), then confirmation (`D0`).
5. S7 setup, then read requests. Each answer is acknowledged with `B0`.
6. Release of the connection (`80`) and of the bus (`01 04 02`).

## Bus mode

This configuration puts the adapter in **MPI** mode. The configuration bytes for PPI mode are not published. If the CPU does not answer in MPI mode, they have to be captured: record the USB traffic with Wireshark and USBPcap on a Windows PC while Micro/WIN connects to the CPU through this adapter.

## Read-only protection

`S7ReadOnlyGuard` checks each S7 request just before it is sent. It lets three requests through: setup (`F0`), read variable (`04`) and read status list. Everything else is refused, including write, force, RUN, STOP, clock and program transfer. The code contains no builder for those requests.

The adapter still takes part in the bus as a station, so it can disturb another master even though it writes nothing.

## Program upload

libnodave uploads blocks with the S7 services `1D`, `1E` and `1F`. These services read, but they open a session in the CPU and are not validated with this adapter and CPU. They are not implemented and the guard refuses them.

An S7-200 stores compiled code. Symbol names and comments exist only in the original project. If the CPU has a password, upload may be refused.
