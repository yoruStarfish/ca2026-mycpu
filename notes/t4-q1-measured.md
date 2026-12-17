# T4 Q1 Measurement: wait states (I_WAIT 2, D_WAIT 4, Stall)

- Prediction: `notes/t4-q1.md` (commit 8e1f952)
- Run (in `4-pipeline/`), stamp `head=263eea979a37`:
  ```
  make bench-one I_WAIT=2 D_WAIT=4 VARIANT=Stall BENCH_OUT=../build/measure/t4q1.csv
  ```

## Measured

- Dhrystone: cycles 921057, instret 243020, CPI 3.790
- hpm region: cycles 921117, instret 243041

| Event | Count |
|---|---:|
| 1 divider busy | 0 |
| 2 taken branch or jump | 43509 |
| 3 trap taken | 0 |
| 4 load-use stall | 118000 |
| 5 flush bubble | 87018 |
| 6 I-side wait | 87018 |
| 7 D-side wait | 386012 |
| 8 other | 28 |

- Region: 58000 loads, 38503 stores
- hpm4 is 1500 lower than predicted: 500 each at three sites, each a distance-2 RAW with a
  RAM access in the middle: `0x80000750`/`754`/`758`, `0x80000688`/`68c`/`690`, `0x80000464`/`468`/`46c`

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| hpm7 | 386012 | 386012 | 0 |
| hpm6 | 87018 | 87018 | 0 |
| hpm4 | 119500 | 118000 | −1500 |
| CPI | ≈ 3.796 | 3.790 | −0.006 |

## Differences explained

The predicted wait counts match: 96503 RAM accesses × 4 added cycles give hpm7 = 386012, and 43509 redirects × 2 added cycles give hpm6 = 87018. The original prediction added every old Stall hazard bubble to the new D-side waits. At three distance-2 load dependencies, each repeated 500 times, a four-cycle MEM hold covers the old one-cycle hazard instead. Thus hpm4 is 1500 lower, explaining the 1500-cycle HPM difference (`922617` predicted versus `921117` measured) and the approximately 0.006 lower CPI. The printed benchmark interval has different boundaries from the HPM interval.
