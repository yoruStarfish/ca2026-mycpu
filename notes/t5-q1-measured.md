# T5 Q1 Measurement: the price of the bus (qrcode-table-L)

- Prediction: `notes/t5-q1.md` (commit 8e1f952)
- Run (in `5-soc/`), stamp `head=263eea979a37`:
  ```
  make bench-one VARIANT=Forward BENCH_OUT=../build/measure/t5q1-forward.csv
  make bench-one VARIANT=Stall BENCH_OUT=../build/measure/t5q1-stall.csv
  ```

## Measured

- `Forward`: cycles 1145992, CPI 1.819
- `Stall`: cycles 1489082, hpm4 386424
- The `Stall` hpm4 is 3984 lower than T4's 390408: distance-2 RAW hazards with a RAM access in
  the middle, at 8 three-instruction patterns; the largest is 2525 × `0x80000a70 lw a1` /
  `a74 lw t4` / `a78 slli a3,a1,1`
- Region: 96262 loads, 33820 stores, 83410 redirects; 2711 divisions, none right after a RAM access

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| `Forward` cycles | 1145992 | 1145992 | 0 |
| `Forward` CPI | 1.819 | 1.819 | 0 |
| `Stall` cycles | 1493066 | 1489082 | −3984 |
| `Stall` hpm4 | 390408 | 386424 | −3984 |

## Differences explained

The Forward prediction matches exactly. For Stall, the prediction assumed all 390408 T4 data-hazard cycles would remain and added one data wait per RAM access plus one instruction wait per redirect. In the T5 run, 3984 of those Stall bubbles are covered by RAM response waits at eight repeated distance-2 RAW patterns; the D-side wait is counted instead. The measured Stall hpm4 and cycles are therefore both 3984 below the prediction. The largest such pattern, `lw a1; lw t4; slli a3,a1,1`, occurs 2525 times.
