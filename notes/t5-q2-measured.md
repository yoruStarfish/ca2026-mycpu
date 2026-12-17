# T5 Q2 Measurement: wait states (RAM_WAIT 4, duremark)

- Prediction: `notes/t5-q2.md` (commit 326bf7f)
- Run (in `5-soc/`), stamp `head=263eea979a37` for the benchmark measurement (`head=326bf7fe52e2` for the later trace):
  ```
  make bench-one RAM_WAIT=4 BENCH_OUT=../build/measure/t5q2.csv
  make sim RAM_WAIT=4 ELF=../build/sw/mycpu/rv32im_zicsr/duremark.elf SIM_ARGS="+trace=../build/measure/t5q2-duremark.fst +trace-start=400000 +max-cycles=400300"
  ```

## Measured

- cycles 5435725, instret 921133, CPI 5.901
- hpm region: cycles 5436400, instret 921147

| Event | `RAM_WAIT` 0 | `RAM_WAIT` 4 |
|---|---:|---:|
| 1 divider busy | 0 | 0 |
| 2 taken branch or jump | 142033 | 142033 |
| 3 trap taken | 0 | 0 |
| 4 load-use stall | 59183 | 59183 |
| 5 flush bubble | 284066 | 284066 |
| 6 I-side wait | 142033 | 2521329 |
| 7 D-side wait | 330135 | 1650675 |
| 8 other | 52 | 0 |

- Default run: hpm cycles 1736616, 256236 loads, 73899 stores
- Extra cycles per record against the default run (`build/measure/t5q2-compare.txt`):
  non-memory 2.05, non-memory after a redirect 5.96, load 5.79, load after a redirect 10.39,
  store 5.43, store after a redirect 10

## Prediction against measurement

| | Prediction | Measurement | Difference |
|---|---:|---:|---:|
| cycles | ≈ 5315900 | 5435725 | ≈ +119825 (different measurement windows) |
| CPI | ≈ 5.77 | 5.901 | ≈ +0.131 |
| hpm6 | ≈ 2459960 | 2521329 | ≈ +61369 |
| hpm7 | 1650675 | 1650675 | 0 |
| hpm4 | ≈ 0 | 59183 | ≈ +59183 |
| hpm8 | ≈ 52 | 0 | ≈ −52 |

## Differences explained

The D-side prediction is exact: `(256236 loads + 73899 stores) × 5 = 1650675` wait cycles. The fetch estimate assumed roughly one discarded request per redirect; the actual I-side wait is 61369 cycles higher. It also assumed slower fetch would eliminate most load-use stalls, but hpm4 remains 59183 because queued fetches and MEM holds still let consumers encounter the same hazard. The 52 former "other" cycles disappear under the changed timing and event priority. In the HPM interval, these differences reconcile exactly: `61369 + 59183 − 52 = 120500`, so measured HPM cycles are `5436400` rather than the predicted `5315900`. The printed benchmark cycles in the table use a slightly shorter interval, hence their difference is 119825 instead.
