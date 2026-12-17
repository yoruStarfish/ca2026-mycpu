# T5 Q3 Measurement: a device access (PUTC)

- Prediction: `notes/t5-q3.md` (commit 3b7904c)
- Program: `software/programs/t5q3/`; PUTC loop `0x80000058`–`0x80000070`, RAM loop `0x8000008c`–`0x800000a4`
- Run (in `5-soc/`, `Forward`, `RAM_WAIT` 0), stamp `head=3b7904c`:
  ```
  make sim ELF=../build/sw/mycpu/rv32im_zicsr/t5q3.elf SIM_ARGS="+retire-log=../build/t5-q3/t5q3.log +trace=../build/t5-q3/t5q3.fst"
  ```

## Measured

- Output `AAAA`, cycles 195, instret 113

| | RAM store | `PUTC` store |
|---|---:|---:|
| `idle` before each store (D-side wait) | 1 | 2 |
| `idle` after a taken `bnez` | 3 | 3 |
| loop cycles (28 records + idle) | 41 | 45 |
| cycles per store | 10.25 | 11.25 |

### One PUTC store (second iteration), from the waveform

| Cycle | MEM | retire | `core.req.ready` | master AW v/r | master W v/r | master B v/r | shell AW v/r | shell B v | device req v/r | device resp v | `putc` |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 0 | `sw` | 0 | 1 | 1/1 | 1/1 | 0/1 | 1/1 | 0 | 0/1 | 0 | 0 |
| 1 | `sw` | 0 | 0 | 0/0 | 0/0 | 0/1 | 0/0 | 0 | 1/1 | 1 | 1 |
| 2 | `sw` | 1 | 1 | 0/0 | 0/0 | 1/1 | 0/1 | 1 | 0/1 | 0 | 0 |

- RAM store: AW and W transfer in cycle 0, B valid in cycle 1

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| D-side wait per store, RAM / PUTC | 1 / 2 | 1 / 2 | 0 |
| loop cycles, RAM / PUTC | 41 / 45 | 41 / 45 | 0 |
| cycles per store, RAM / PUTC | 10.25 / 11.25 | 10.25 / 11.25 | 0 |
| AW/W `READY` in cycles 1 and 2 | unspecified while `VALID=0` | master AW and W: 0/0 in both cycles; shell AW: 0/0, then 0/1 | no handshake in either cycle; `READY` was not predicted |

## Differences explained

The observed RAM and PUTC waits, loop costs, and per-store difference all match the prediction. In the PUTC waveform, AW and W transfer in cycle 0. The shell presents the buffered request to SimCtrl in cycle 1 and registers the B response for cycle 2; the store retires then. The extra device cycle comes from `MemPortSlave`, while the crossbar adds no registered delay. AW/W `READY` was deliberately unspecified in cycles 1 and 2 because their `VALID` is low, so the measured low master `READY` values do not change the handshake prediction.
