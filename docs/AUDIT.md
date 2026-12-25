# Audit of version 0.3.2

Audited commit: `aa9d5c8`. The audit covers the source, the build workflow and the build configuration. The published APK itself was not inspected.

## Why 0.3.2 cannot read the PLC

| # | Finding | Effect | 0.4.0 |
|---|---|---|---|
| 1 | `SiemensPpiTransport` sent PPI telegrams (`68 .. 68 ..`) straight to the USB endpoint. The PC Adapter USB is not a serial cable: it expects its own framed messages and builds the bus telegrams itself. | No request could reach the PLC. | Replaced by `PcAdapterSession` |
| 2 | Nothing configured the bus speed or the station address in the adapter. | The adapter never joined the network. | Sent in the configuration message |
| 3 | `readPpiFrame` asked for 1 byte per USB transfer. USB delivers whole packets, and the rest of the packet is lost. | Any answer would be destroyed. | Full packets, then reassembly |

## Other defects

| # | Finding | 0.4.0 |
|---|---|---|
| 4 | The answer's reference number was not compared with the request, so a late answer could be shown as a new value. | Checked on every answer |
| 5 | An S7 error answer shorter than expected was reported as an invalid message, which hid the PLC's reason. | Error code decoded and shown |
| 6 | Closing the interface on the main thread waited for the running exchange and could freeze the screen. | One communication thread |
| 7 | Rotating the phone or leaving the screen ended monitoring. | Connection held by the application, with a foreground service |
| 8 | No reaction to unplugging the cable, and no automatic reconnection. | Both added |
| 9 | CSV export was limited to 5000 rows without saying so. | Complete export |
| 10 | History had no PLC name, category or previous value. | New `event` table |
| 11 | Each GitHub build created a new signing key, so a new APK could not be installed over the old one. Uninstalling deletes the history. | Fixed debug key |
| 12 | The workflow unpacked a ZIP, copied sources over it and patched the build file, and it ran no tests. | Builds `android-source` directly, with tests and lint |
| 13 | README said 0.3.1 while the application said 0.3.2. | Updated |

## Kept

The application ID, the existing database file and its `io_history` table, the original project ZIP, and the PPI codec (now used only for tests and captures).

## Installing 0.4.0 for the first time

Because of finding 11, Android refuses to install 0.4.0 over 0.3.2. Export any history you want to keep, uninstall 0.3.2, then install 0.4.0. Later versions install over it normally.
