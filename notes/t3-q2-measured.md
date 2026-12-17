# T3 Q2 Measurement: the tick divisor (21)

- Prediction: `notes/t3-q2.md` (commit 8e1f952)
- Run (in `3-csr-trap/`), stamp `head=8e1f95282df8`:
  ```
  make verilator TICK_DIVISOR=21
  make sim TICK_DIVISOR=21 ELF=../build/sw/mycpu/rv32im_zicsr/irqtrap.elf SIM_ARGS=+retire-log=../build/measure/t3q2-irqtrap-tick21.retire
  make sim TICK_DIVISOR=21 ELF=../build/sw/mycpu/rv32im_zicsr/perf.elf
  make sim ELF=../build/sw/mycpu/rv32im_zicsr/perf.elf
  make cosim-programs TICK_DIVISOR=21
  ```

## Measured

- `irqtrap`: cycles 256122, instret 192178, `perf: 0 of 8 ticks landed in the checksum`
- Checksum done at cycle 27083; first `ticks < 6` check at cycle 28172
- Interrupts at cycles 31543, 63064, 94585, 126106, 157627, 189148, 221091, 252612
- WFI waits: `idle 31468`, `idle 31448`
- `perf`: output identical with `TICK_DIVISOR` 1 and 21
- `cosim-programs`: PASS (`irqtrap: 192186 records in 256122 cycles (63936 without a record)`)

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| cycles | ≈ 256000 | 256122 | +122 |
| ticks in the checksum | 0 of 8 | 0 of 8 | 0 |
| first interrupt | ≈ 31500 | 31543 | +43 |
| sixth interrupt | ≈ 189000 | 189148 | +148 |
| WFI waits | ≈ 31485, 31465 | 31468, 31448 | −17, −17 |

## Differences explained

The predicted change in timing and checksum tick count was correct: the checksum finishes before the first interrupt, so no tick lands in it. The estimates rounded the first timer deadline to 1500 × 21 cycles and the sixth to six such intervals; the actual initial setup and handler rearming at an `mtime` read shift the trap cycles to 31543 and 189148. The WFI waits are 17 cycles shorter than the approximate values because the exact instruction and timer phases differ. These small timing offsets account for the 122-cycle error in the whole-run estimate. `perf` is unchanged because it does not arm the timer, and co-simulation passes with the new interrupt timing.
