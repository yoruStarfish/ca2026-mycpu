// SPDX-License-Identifier: MIT
// quiz-sine: write the routines of Problem D of the quiz here, in RV32I
// assembly. The contracts are in quiz-sine.h; the checks in main.c say what each
// routine must compute, and `make -C <task> quiz` prints what it costs.
//
// Rules: base RV32I only (no M, no CSR, no ecall: scripts/quiz-check.py reads this
// object file); a0 and a1 carry the arguments and the results; s0 to s11 and sp
// must come back as they were; a routine may call another one of this file.
// The harness gives no table: the coefficients A, B and C of quiz_sinq are yours
// to derive and to place (quiz-sine.h says how), and so is Q = 1024.
// Every routine below returns zeros, so every check fails until you replace it.

    .text

    .globl quiz_f32_to_bf16
    .type quiz_f32_to_bf16, @function
quiz_f32_to_bf16:               # a0 = the BF16 pattern of the binary32 pattern a0 (no NaN)
    srli    t0, a0, 16          # Extract the upper 16 bits to retain.
    andi    t0, t0, 1           # Get their least significant bit for ties to even.

    li      t1, 0x7fff
    add     a0, a0, t1          # Add the base rounding bias.
    add     a0, a0, t0          # Adjust the bias for ties to even.

    srli    a0, a0, 16          # Return the BF16 bits with the upper half zeroed.
    ret
    .size quiz_f32_to_bf16, .-quiz_f32_to_bf16

    .globl quiz_fold
    .type quiz_fold, @function
quiz_fold:
    srli    a1, a0, 11          # Extract the half-turn bit from the original angle.
    andi    a1, a1, 1           # Return neg as either 0 or 1.

    andi    a0, a0, 0x7ff       # Get p in the range 0..2047.
    li      t0, 1024
    bgeu    t0, a0, .Lfold_done # Keep p when p <= Q.

    li      t0, 2048
    sub     a0, t0, a0          # Otherwise, reflect p: r = 2Q - p.

.Lfold_done:
    ret
    .size quiz_fold, .-quiz_fold

    .globl quiz_mulq15
    .type quiz_mulq15, @function
quiz_mulq15:
    li      t0, 0               # Initialize the product accumulator.
    beqz    a1, .Lmulq15_done    # A zero multiplier gives a zero product.

.Lmulq15_loop:
    andi    t1, a1, 1           # Check the current multiplier bit.
    beqz    t1, .Lmulq15_next
    add     t0, t0, a0          # Add the shifted multiplicand if the bit is set.

.Lmulq15_next:
    slli    a0, a0, 1           # Prepare the next multiplicand weight.
    srli    a1, a1, 1           # Advance to the next multiplier bit.
    bnez    a1, .Lmulq15_loop

.Lmulq15_done:
    srli    a0, t0, 15          # Divide the complete unsigned product by 2^15.
    ret
    .size quiz_mulq15, .-quiz_mulq15

    .globl quiz_sinq
    .type quiz_sinq, @function
quiz_sinq:
    addi    sp, sp, -16
    sw      ra, 12(sp)          # Preserve the return address.
    sw      s0, 8(sp)           # Preserve the caller's saved registers.
    sw      s1, 4(sp)

    slli    s0, a0, 5           # u = x * 32768 / 1024.

    mv      a0, s0
    mv      a1, s0
    call    quiz_mulq15        # u2 = floor(u * u / 32768).
    mv      s1, a0             # Keep u2 across subsequent calls.

    mv      a0, s1
    li      a1, 2269
    call    quiz_mulq15        # Compute floor(C * u2 / 32768).

    li      t0, 20922
    sub     a1, t0, a0         # t = B - floor(C * u2 / 32768).
    mv      a0, s1
    call    quiz_mulq15        # Compute floor(u2 * t / 32768).

    li      t0, 51421
    sub     a1, t0, a0         # t = A - floor(u2 * t / 32768).
    mv      a0, s0
    call    quiz_mulq15        # Return p = floor(u * t / 32768).

    lw      s1, 4(sp)
    lw      s0, 8(sp)
    lw      ra, 12(sp)
    addi    sp, sp, 16         # Restore the caller's stack pointer.
    ret
    .size quiz_sinq, .-quiz_sinq
