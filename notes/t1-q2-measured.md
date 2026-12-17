# T1 Q2 Measurement: a smaller RAM (2097152 bytes)

- Prediction: `notes/t1-q2.md` (commit c7b5ae9)
- Run (in `1-single-cycle/`), stamp `head=c7b5ae9b3e26`:
  ```
  make verilator RAM_BYTES=2097152
  make sim RAM_BYTES=2097152 ELF=../build/sw/mycpu/rv32i/quicksort.elf SIM_ARGS=+retire-log=q2.log
  ```
- The fix: `software/runtime/link.ld` `LENGTH = 2M` (restored to `4M` afterwards), rebuilt with
  `make -C ../software quicksort BUILD=../build/q2fix`, then
  `make sim RAM_BYTES=2097152 ELF=../build/q2fix/sw/mycpu/rv32i/quicksort.elf SIM_ARGS=+retire-log=q2fix.log`

## Measured

- Before the fix: exit 69, `sim: halted: cause=5 (bad-address) pc=0x80000194 cycles=820 instret=819`
- After the fix: exit 0, cycles 31237

## Prediction against measurement

| | Prediction | Measurement |
|---|---|---|
| what fails | `BadAddress` (cause 5), exit 69, at `pc=0x80000194` accessing `0x803ffff4` | cause 5 (bad address) at `pc=0x80000194`, exit 69 |
| when | first stack store, `sw s1,20(sp)` in `main`; no cycle number predicted | cycle 820 |
| the fix | link the program for 2 MiB RAM so `__stack_top` is `0x80200000` | `LENGTH = 2M` in `link.ld` |

## Differences explained

The predicted failure, PC, and exit code match. The original linker script places the stack near `0x80400000`, beyond the model's 2 MiB RAM ending at `0x801fffff`; the first stack store therefore faults. Relinking with `LENGTH = 2M` moves the stack into RAM, and the rebuilt program exits successfully. The prediction identified the instruction but did not estimate its cycle, so cycle 820 is an observation rather than a prediction match.
