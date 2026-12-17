# T1 Q1 Measurement: the second UART divider (52)

- Prediction: `notes/t1-q1-second.md` (commit 263eea9)
- Run (in `1-single-cycle/`), stamp `head=263eea979a37`:
  ```
  make verilator UART_DIVIDER=52
  make sim UART_DIVIDER=52 ELF=../build/uart/sw/mycpu/rv32i/strings.elf SIM_ARGS=+retire-log=../build/measure/t1q1-strings-uart52.retire
  ```

## Measured

- cycles = instret = **129144**
- 10th `TXDATA` write at cycle 584; the last at cycle 129031
- `STATUS` reads that found the FIFO full: 13248

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| cycles | 129144 | 129144 | 0 |
| failed polls | 13248 | 13248 | 0 |
| instret | 129144 | 129144 | 0 |

## Differences explained

The measured counts match the replay model exactly. Increasing the divider from 51 to 52 adds 10 cycles to each UART frame interval; the program makes 293 more unsuccessful polls than at divider 51. Those polls add `293 × 7 = 2051` retired instructions and cycles, giving `127093 + 2051 = 129144`. The guarded TXDATA stores still cause no nonretiring hardware wait.
