# T4 Q2 Measurement: one hazard, three variants

- Prediction: `notes/t4-q2.md` (commit a8061c0)
- Program: `software/programs/t4q2/`, loop `0x80000064`–`0x80000080`, 4 iterations
- Run (in `4-pipeline/`), stamp `head=a8061c0`:
  ```
  make sim VARIANT=<Stall|Forward|EarlyBranch> ELF=../build/sw/mycpu/rv32im_zicsr/t4q2.elf SIM_ARGS=+retire-log=../build/t4-q2/t4q2-<variant>.log
  make sim VARIANT=Stall ELF=../build/sw/mycpu/rv32im_zicsr/t4q2.elf SIM_ARGS=+trace=../build/t4-q2/t4q2-Stall.fst
  ```

## Measured

| | `Stall` | `Forward` | `EarlyBranch` |
|---|---:|---:|---:|
| `idle` before each `sw` (`0x8000006c`) | 2 | 0 | 0 |
| `idle` before the next `nop` (`0x80000064`), 3 times | 2 | 2 | 1 |
| `idle` before `0x80000084` (not taken) | 0 | 0 | 0 |
| stalls / flush cycles over 4 iterations | 8 / 6 | 0 / 6 | 0 / 3 |
| whole program cycles (instret 410) | 840 | 720 | 670 |

- Outside the loop, `Stall` only: `idle 2` before `0x80000048`, `idle 1` before `0x80000054`, `idle 2` before `0x80000058`
- Waveform, `Stall`, first iteration: `sw` in ID in cycles 72–74, `decode_stall` = 1 in 72 and 73
  (`mul` in EX, then MEM); `mul` writes `a1` in WB in cycle 74; no retire in cycles 74 and 75

## Prediction against measurement

| | Prediction | Measurement |
|---|---|---|
| `mul` → `sw` stall per iteration | 2 / 0 / 0 | 2 / 0 / 0 |
| back-edge flush | 2 / 2 / 1 | 2 / 2 / 1 |
| cycles per taken iteration | 12 / 10 / 9 | 12 / 10 / 9 |

## Differences explained

The loop measurements match the prediction. Each iteration retires eight instructions. A taken back-edge adds two flush cycles in Stall and Forward, or one in EarlyBranch. Stall also adds two cycles before `sw` because `mul` writes `a1` in WB; Forward and EarlyBranch pass the EX result to the store and add none. Therefore taken iterations cost 8 + 2 + 2 = 12, 8 + 0 + 2 = 10, and 8 + 0 + 1 = 9 cycles. The final branch is not taken, so its iteration has no flush (10 / 8 / 8 cycles). Whole-program cycle counts also include setup and output outside this loop.
