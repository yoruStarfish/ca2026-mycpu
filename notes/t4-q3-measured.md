# T4 Q3 Measurement: serializing a counter read

- Prediction: `notes/t4-q3.md` (commit 3b7904c)
- Program: `software/programs/t4q3/`, loop `0x80000054`–`0x80000070`, 8 iterations
- Run (in `4-pipeline/`), stamp `head=3b7904c`:
  ```
  make sim VARIANT=<Stall|Forward|EarlyBranch> ELF=../build/sw/mycpu/rv32im_zicsr/t4q3.elf SIM_ARGS=+retire-log=../build/t4-q3/t4q3-<variant>.log
  ```

## Measured

| | `Stall` | `Forward` | `EarlyBranch` |
|---|---:|---:|---:|
| loop records | 64 | 64 | 64 |
| loop `idle` | 46 | 46 | 39 |
| `idle` before each `csrr` | 2 | 2 | 2 |
| `idle` before each `add` | 2 | 2 | 2 |
| `idle` after a taken `bnez` | 2 | 2 | 1 |
| **loop cycles** | **110** | **110** | **103** |
| **loop CPI** | **1.71875** | **1.71875** | **1.609375** |
| whole program cycles (instret 206) | 406 | 354 | 317 |

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| loop CPI, `Stall` | 1.71875 | 1.71875 | 0 |
| loop CPI, `Forward` | 1.71875 | 1.71875 | 0 |
| loop CPI, `EarlyBranch` | 1.609375 | 1.609375 | 0 |
| other cycles per `csrr` | 4 | 4 | 0 |

## Differences explained

- The "other" cycles of each `csrr`: Two `idle` cycles occur before each `csrr` while it waits in ID for older instructions to leave EX and MEM. Two more occur before the following `add` while the CSR instruction proceeds to commit. The serialization rule classifies all four nonretiring cycles as event 8, "other", in every variant.
- What the `add` waits for, and why it is not a load-use stall: The younger `add` cannot leave ID before the older `csrr` commits. Once serialization ends, the CSR result is available through the register file's same-cycle WB-to-ID visibility, so there is no additional RAW bubble. The delay is caused by CSR serialization rather than a load result arriving late.
