# T1 Q1 Measurement: UART divider 51

- Prediction: `notes/t1-q1.md` (commit `8e1f952`)
- Run (in `1-single-cycle/`), stamp `head=8e1f95282df8`:
  ```
  make verilator UART_DIVIDER=51
  make -C ../software strings CONSOLE_UART=1 BUILD=../build/uart
  make sim UART_DIVIDER=51 ELF=../build/uart/sw/mycpu/rv32i/strings.elf SIM_ARGS=+retire-log=../build/measure/t1q1-strings-uart51.retire
  ```

## Measured

- cycles = instret = **127093**
- `TXDATA` writes: 232; the first at cycle 54, the last at cycle 126980, then 113 more cycles to the end
- `STATUS` reads: 13187, of which 12955 found the FIFO full
- Accounting: 33624 + 2784 + 12955 × 7 = 127093
- Longest gaps between writes: 2508, 750, 750, 5409, 16729 cycles

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| cycles | ≈ 115000 | 127093 | +12093 |
| instret | ≈ 115000 | 127093 | +12093 |
| cycles − instret | 0 | 0 | 0 |

## Differences explained

The 115000-cycle estimate assumed that UART transmission remained continuously busy. The retire log instead shows long gaps between some writes while the program formats output; the FIFO can drain during those gaps, so the estimate misses part of the elapsed time. The measured 12955 unsuccessful `STATUS` polls each add seven retired instructions. Thus `33624 + 232 × 12 + 12955 × 7 = 127093`. Polling accounts for the extra cycles, and `cycles = instret` confirms there was no hardware wait without retirement.
