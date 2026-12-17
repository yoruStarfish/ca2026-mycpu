# T1 Q1 Prediction: A second UART divider

- First divider: 51 (prediction in `notes/t1-q1.md`, commit 8e1f952)
- First measurement (UART_DIVIDER = 51): cycles = 127093, instret = 127093
- SimCtrl console baseline: cycles = 33624, instret = 33624
- Second divider: 52
- Why this divider: It is one step above my assigned value, so the UART frame interval changes from 511 to 521 cycles while the program and its long computation gaps remain the same.

## Derivation

- **What the first measurement shows (from its `+retire-log`):**

  There are **232 TXDATA writes**, from cycle **54** to cycle **126,980**, followed by **113 cycles** to exit. The first nine writes are 20 cycles apart; the tenth is at cycle 577 after the FIFO fills. The program reads `STATUS` **13,187** times: 232 successful first-or-later reads and **12,955 unsuccessful polls**. Each unsuccessful poll executes seven more instructions. The count checks exactly: **33,624 + 232 × (16 − 4) + 12,955 × 7 = 33,624 + 2,784 + 90,685 = 127,093** cycles and retired instructions.

- **Why the first prediction was off by about 12,000 cycles:**

  My first estimate was about 115,000 cycles; the measurement is **12,093 cycles higher**. The approximation of `223 × 511` assumed a continuously busy transmitter. The measured gaps before characters 156, 183, 188, 197, and 212 are **2,508, 750, 750, 5,409, and 16,729 cycles**. During these formatting and computation intervals the FIFO can drain and the transmitter may become idle, so the program's work does not always overlap UART transmission. A single continuously busy interval therefore misses part of the run.

- **My model: which parts of the run depend on the divider and which do not:**

  From the d=51 log, I recorded for each character the fixed instruction gap from the preceding `TXDATA` write to its first `STATUS` read. These gaps include the program's string and number formatting and do not change when only the UART divider changes. A failed `STATUS` read repeats the seven-instruction polling loop; a successful read reaches the `TXDATA` write seven cycles later. The UART keeps one character in the transmitter and eight in the FIFO. If character `i` is written in cycle `w_i`, its frame starts no earlier than `w_i + 2`; if the previous frame started in `s_(i−1)`, the next start is also no earlier than `s_(i−1) + (10d + 1)`. I check FIFO room at each possible `STATUS` read, seven cycles apart. At d=51 this model reproduces **all 232 write cycles**, the **12,955 failed polls**, and the final **127,093 cycles** from the existing log.

- **Applying the model to the second divider:**

  At d=52 a frame lasts **10 × 52 = 520 cycles**, and the idle cycle between frames makes the start-to-start interval **521 cycles**, ten more than at d=51. The first nine writes remain at cycles **54, 74, ..., 214**; the tenth moves from cycle 577 to **584**. Replaying the fixed program gaps against the 521-cycle transmitter schedule predicts **13,248 failed polls**, **293 more** than at d=51. The five long computation gaps still reach a ready `STATUS` on their first read in this model. The last `TXDATA` write moves to cycle **129,031**; adding the unchanged 113-cycle tail gives **129,144 cycles**. Equivalently, **33,624 + 2,784 + 13,248 × 7 = 129,144**.

- **Does the core wait in the README's sense (cycles vs. instret)?**

  I predict **no hardware wait**. `uart_putc` polls `STATUS` until the FIFO has room before writing `TXDATA`, so the write should not be held by the UART. Polling is software work: every extra cycle in this single-cycle core retires an instruction.

## Prediction

- **Predicted cycles:** **129,144**.
- **Predicted instret:** **129,144**.
- **Is cycles still equal to instret?** **Yes**. The predicted additional 2,051 cycles over d=51 are exactly **293 × 7** extra retired polling instructions.
