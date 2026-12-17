// SPDX-License-Identifier: MIT
// Measure the wait for one ordinary DIVU and one division-by-zero DIVU.

    .text
    .globl main
    .type main, @function
main:
    li      t0, 6
    li      t1, 10
    divu    t2, t0, t1      // Ordinary division: 6 / 10 = 0.
    divu    t3, t0, zero    // Special case: 6 / 0 = 0xffffffff.

    bnez    t2, fail
    li      t4, -1
    bne     t3, t4, fail
    li      a0, 0
    ret

fail:
    li      a0, 1
    ret
    .size main, . - main
