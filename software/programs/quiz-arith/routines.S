// SPDX-License-Identifier: MIT
// quiz-arith: write the routines of Problem C of the quiz here, in RV32I
// assembly. The contracts are in quiz-arith.h; the checks in main.c say what each
// routine must compute, and `make -C <task> quiz` prints what it costs.
//
// Rules: base RV32I only (no M, no CSR, no ecall: scripts/quiz-check.py reads this
// object file); a0 and a1 carry the arguments and the results; s0 to s11 and sp
// must come back as they were; a routine may call another one of this file.
// The remaining zero-return routines are placeholders until implemented.

    .text

    .globl quiz_mulu
    .type quiz_mulu, @function
quiz_mulu:                      # a0 = a * b modulo 2^32, a = a0, b = a1
    mv      t0, a0
    mv      t1, a1
    li      a0, 0
1:
    andi    t2, t1, 1
    beqz    t2, 2f
    add     a0, a0, t0
2:
    slli    t0, t0, 1
    srli    t1, t1, 1
    bnez    t1, 1b
    ret
    .size quiz_mulu, .-quiz_mulu

    .globl quiz_qmul15
    .type quiz_qmul15, @function
quiz_qmul15:                    # a0 = a * b in Q15, rounded, a tie away from zero
    xor     t3, a0, a1
    bgez    a0, 1f
    sub     a0, zero, a0
1:
    bgez    a1, 2f
    sub     a1, zero, a1
2:
    mv      t0, a0
    mv      t1, a1
    li      a0, 0
3:
    andi    t2, t1, 1
    beqz    t2, 4f
    add     a0, a0, t0
4:
    slli    t0, t0, 1
    srli    t1, t1, 1
    bnez    t1, 3b
    li      t2, 0x4000
    add     a0, a0, t2
    srli    a0, a0, 15
    bgez    t3, 5f
    sub     a0, zero, a0
5:
    ret
    .size quiz_qmul15, .-quiz_qmul15

    .globl quiz_udivmod
    .type quiz_udivmod, @function
quiz_udivmod:                   # a0 = n / d, a1 = n % d (unsigned, d != 0)
    mv      t0, a0
    mv      t1, a1
    li      a0, 0
    li      t2, 1
    bltu    t0, t1, 3f
1:
    srli    t3, t0, 1
    bltu    t3, t1, 2f
    slli    t1, t1, 1
    slli    t2, t2, 1
    j       1b
2:
    bltu    t0, t1, 4f
    sub     t0, t0, t1
    or      a0, a0, t2
4:
    srli    t1, t1, 1
    srli    t2, t2, 1
    bnez    t2, 2b
3:
    mv      a1, t0
    ret
    .size quiz_udivmod, .-quiz_udivmod

    .globl quiz_isqrt
    .type quiz_isqrt, @function
quiz_isqrt:                     # a0 = floor(sqrt(x)), a1 = x - a0 * a0
    mv      a1, a0
    li      a0, 0
    li      t0, 0x40000000
1:
    bgeu    a1, t0, 2f
    srli    t0, t0, 2
    bnez    t0, 1b
    ret
2:
    add     t1, a0, t0
    bltu    a1, t1, 3f
    sub     a1, a1, t1
    srli    a0, a0, 1
    add     a0, a0, t0
    j       4f
3:
    srli    a0, a0, 1
4:
    srli    t0, t0, 2
    bnez    t0, 2b
    ret
    .size quiz_isqrt, .-quiz_isqrt

    .globl quiz_smin
    .type quiz_smin, @function
quiz_smin:
    # If a0 < a1 (sign compare), save a0
    blt     a0, a1, .Lsmin_done
    mv      a0, a1

.Lsmin_done:
    ret
    .size quiz_smin, .-quiz_smin

    .globl quiz_clz5
    .type quiz_clz5, @function
quiz_clz5:
    li      t1, 0

    srli    t2, a0, 16
    bnez    t2, .Lclz5_check8
    addi    t1, t1, 16
    slli    a0, a0, 16

.Lclz5_check8:
    srli    t2, a0, 24
    bnez    t2, .Lclz5_check4
    addi    t1, t1, 8
    slli    a0, a0, 8

.Lclz5_check4:
    srli    t2, a0, 28
    bnez    t2, .Lclz5_check2
    addi    t1, t1, 4
    slli    a0, a0, 4

.Lclz5_check2:
    srli    t2, a0, 30
    bnez    t2, .Lclz5_check1
    addi    t1, t1, 2
    slli    a0, a0, 2

.Lclz5_check1:
    srli    t2, a0, 31
    bnez    t2, .Lclz5_done
    addi    t1, t1, 1

.Lclz5_done:
    mv      a0, t1
    ret
    .size quiz_clz5, .-quiz_clz5
