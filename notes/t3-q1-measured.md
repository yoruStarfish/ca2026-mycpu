# T3 Q1 Measurement: where the timer lands

- Prediction: `notes/t3-q1.md` (commit dd3d814)
- Program: `software/programs/irqdiv/` (`PERIOD` 1800, one `divu` in the checksum loop)
- Run (in `3-csr-trap/`, `TICK_DIVISOR` 1), stamp `head=dd3d814`:
  ```
  make -C ../software irqdiv ARCH=rv32im_zicsr
  make verilator
  make sim ELF=../build/sw/mycpu/rv32im_zicsr/irqdiv.elf SIM_ARGS=+retire-log=../build/t3-q1/irqdiv.log
  ```
- Cycle numbering: the first record of the log is cycle 0; a record takes 1 cycle, `idle N` N cycles.
  In this numbering the handler's `mtime` reads equal the cycle.

## Measured

- Output: `checksum: a8b4081c`, `perf: 6 of 8 ticks landed in the checksum`
- cycles = 150311, instret = 43550, cycles − instret = 106761

| # | `mtimecmp` | trap record cycle | log line | interrupted pc | `idle` before the trap | `mret` cycle |
|---|---:|---:|---:|---|---:|---:|
| 1 | 1855 | 1855 | 608 | `8000024c divu` | 28 | 1923 |
| 2 | 3694 | 3694 | 1196 | `8000024c divu` | 31 | 3762 |
| 3 | 5533 | 5533 | 1784 | `8000024c divu` | 31 | 5601 |
| 4 | 7372 | 7372 | 2372 | `8000024c divu` | 31 | 7440 |
| 5 | 9211 | 9211 | 2960 | `8000024c divu` | 31 | 9279 |
| 6 | 11050 | 11050 | 3548 | `8000024c divu` | 31 | 11109 |
| 7 | 144960 | 144962 | 43408 | `800002f0` (after `wfi`) | 0 | 145027 |
| 8 | 146798 | 146800 | 43482 | `800002f0` | 0 | 146856 |

- Interrupt 1: 28 cycles of the division lost; after `mret` (cycle 1923) `idle 34`, `divu` retires at cycle 1958
- Checksum loop: first instruction at cycle 80, `computing = 0` at cycle 141670

| Event | Count | Cycles each | Total |
|---|---:|---:|---:|
| `divu` in the checksum (6 restarts included) | 3000 | 34 | 102000 |
| divisions in `printf` | 30 | 34 | 1020 |
| interrupted divisions (lost) | 6 | 28, 31 × 5 | 183 |
| WFI waits | 2 | 1785, 1765 | 3550 |
| trap entries | 8 | 1 | 8 |
| **total** | | | **106761** |

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| cycles | ≈ 150200 | 150311 | +111 |
| instret | ≈ 43550 | 43550 | 0 |
| `cycles − instret` | ≈ 106650 | 106761 | +111 |
| ticks in the checksum | 6 of 8 | 6 of 8 | 0 |
| interrupts on a `divu` | ≈ 4 of 6 | 6 of 6 | +2 |
| cycles lost per interrupted division | ≈ 17 | 28, then 31 | +11 for the first; +14 for each later one |
| division after `mret` | 34 + 1 | 34 + 1 | 0 |
| WFI waits | ≈ 1785, 1765 | 1785, 1765 | 0 |

## Differences explained

- Why all six landed on a `divu`, and why interrupts 2 to 6 lost the same 31 cycles: The first six trap records all name `pc=8000024c`, the `divu` instruction. The handler rearms the timer from its `mtime` read, so these traps are exactly 1839 cycles apart. After the first restart, the same instruction and handler timing repeats before the next compare, bringing each later interrupt to the same point within a division. Each of interrupts 2–6 therefore discards 31 busy cycles. The original estimate treated interrupt phase as roughly uniform; the repeated timing explains why all six hit a division.
- Why interrupts 7 and 8 are taken 2 cycles after `mtime` reached `mtimecmp`: Both arrive while WFI is waiting. At the compare cycle, the pending interrupt wakes WFI, which retires. The following `csrs mstatus,a3` instruction enables global interrupts one cycle later. The core takes the interrupt at the next instruction boundary, before `csrc mstatus,a3`, so the trap record is two cycles after the compare.
