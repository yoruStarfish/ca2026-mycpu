# T3 Q3 Measurement: counters around my own code

- Prediction: `notes/t3-q3.md` (commit a8061c0)
- Program: `software/programs/t3q3/`
- Run (in `3-csr-trap/`), stamp `head=a8061c0`:
  ```
  make -C ../software t3q3 ARCH=rv32im_zicsr
  make sim ELF=../build/sw/mycpu/rv32im_zicsr/t3q3.elf SIM_ARGS=+retire-log=../build/t3-q3/t3q3.log
  ```
- Second run, freeze moved after `addi zero,zero,0` (`nop` at `0x80000140`, freeze at `0x80000144`):
  same commands, log `../build/t3-q3/t3q3-moved.log`

## Measured

| Counter | Freeze before the `nop` | Freeze after the `nop` |
|---|---:|---:|
| `mcycle` | 503 | 504 |
| `minstret` | 95 | 96 |
| event 1 (divider busy) | 408 | 408 |
| event 2 (taken branch or jump) | 13 | 13 |
| events 3 to 8 | 0 | 0 |
| partition | 503 − 95 = 408 ✓ | 504 − 96 = 408 ✓ |

- `work: 00000670`

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| event 2 | 13 | 13 | 0 |
| event 1 | 408 | 408 | 0 |
| `mcycle`, `minstret` after moving the freeze | +1, +1 | +1, +1 | 0 |
| events after moving the freeze | unchanged | unchanged | 0 |

## Differences explained

- The window holds 94 instructions between the release and freeze by the disassembly, but `minstret` is 95 because the freeze instruction itself is also counted. The release executes with the old `mcountinhibit` bits set, so it is excluded; the freeze executes with the old bits clear, so its cycle and retirement are included before the write takes effect.
- Moving the `nop` before the freeze adds one enabled retiring cycle: `mcycle` rises from 503 to 504 and `minstret` from 95 to 96. The `nop` does not use the divider, redirect, trap, or stall, so the selected event counts remain 408, 13, and zero for events 3–8. The partition remains `mcycle − minstret = 408`.
