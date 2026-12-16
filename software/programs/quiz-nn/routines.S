// SPDX-License-Identifier: MIT
// quiz-nn: write the routines of Problem E of the quiz here, in RV32I assembly.
// The contracts are in quiz-nn.h; the checks in main.c say what each routine
// must compute, and `make -C <task> quiz` prints what it costs.
//
// Rules: base RV32I only (no M, no CSR, no ecall: scripts/quiz-check.py reads this
// object file); a0 and a1 carry the arguments and the results; s0 to s11 and sp
// must come back as they were; a routine may call another one of this file.
// quiz_states (the array of states) is defined by main.c: use
// lui/addi with %hi(quiz_states) and %lo(quiz_states). The tables of the network
// come in through the pointer in a1 of quiz_net.
// Every routine below returns zeros, so every check fails until you replace it.

    .text

    .globl quiz_rank
    .type quiz_rank, @function
quiz_rank:
    slli    t0, a0, 3           # t0 = 8 * p.
    add     t0, t0, a0          # t0 = 9 * p.

    slli    t1, t0, 5           # t1 = 32 * (9 * p).
    add     t1, t1, t0          # t1 = 297 * p.

    slli    t1, t1, 2           # t1 = 1188 * p.
    add     t0, t1, t0          # t0 = 1197 * p.

    add     a0, t0, a1          # Return 1197 * p + o modulo 2^32.
    ret
    .size quiz_rank, .-quiz_rank

    .globl quiz_slot
    .type quiz_slot, @function
quiz_slot:
    slli    t0, a0, 7           # t0 = 128 * i.
    slli    t1, a0, 1           # t1 = 2 * i.
    add     t0, t0, t1          # t0 = 130 * i.

    lui     t1, %hi(quiz_states)
    addi    t1, t1, %lo(quiz_states) # Get the array's base address.

    add     a0, t1, t0          # Return base + offset modulo 2^32.
    ret
    .size quiz_slot, .-quiz_slot

    .globl quiz_state_copy
    .type quiz_state_copy, @function
quiz_state_copy:
    slli    t0, a0, 7           # Compute 130 * dst = 128 * dst + 2 * dst.
    slli    a0, a0, 1
    add     t0, t0, a0

    slli    t1, a1, 7           # Compute 130 * src.
    slli    a1, a1, 1
    add     t1, t1, a1

    lui     t2, %hi(quiz_states)
    addi    t2, t2, %lo(quiz_states)
    add     t0, t2, t0          # t0 points to the destination element.
    add     t1, t2, t1          # t1 points to the source element.

    addi    t3, t1, 128         # Stop word copying after the first 128 bytes.

.Lstate_copy_loop:
    lw      t2, 0(t1)           # Copy one aligned 4-byte word.
    sw      t2, 0(t0)
    addi    t1, t1, 4
    addi    t0, t0, 4
    bne     t1, t3, .Lstate_copy_loop

    lhu     t2, 0(t1)           # Copy the final two bytes at offset 128.
    sh      t2, 0(t0)
    ret
    .size quiz_state_copy, .-quiz_state_copy

    .globl quiz_mul16
    .type quiz_mul16, @function
quiz_mul16:
    srai    t2, a1, 31          # Sign mask: 0 for nonnegative b, -1 for negative b.
    xor     a1, a1, t2
    sub     a1, a1, t2          # Convert b to its nonnegative magnitude.

    li      t0, 0              # Initialize the product accumulator.
    beqz    a1, .Lmul16_done

.Lmul16_loop:
    andi    t1, a1, 1           # Check the current multiplier bit.
    beqz    t1, .Lmul16_next
    add     t0, t0, a0          # Accumulate modulo 2^32.

.Lmul16_next:
    slli    a0, a0, 1           # Shift the multiplicand to the next weight.
    srli    a1, a1, 1           # Advance to the next multiplier bit.
    bnez    a1, .Lmul16_loop

.Lmul16_done:
    xor     t0, t0, t2
    sub     a0, t0, t2          # Negate the product if the original b was negative.
    ret
    .size quiz_mul16, .-quiz_mul16

    .globl quiz_net
    .type quiz_net, @function
quiz_net:
    addi    sp, sp, -32
    sw      ra, 28(sp)
    sw      s0, 24(sp)
    sw      s1, 20(sp)
    sw      s2, 16(sp)
    sw      s3, 12(sp)
    sw      s4, 8(sp)

    mv      s0, a0              # s0 = input u.
    mv      s1, a1              # s1 = parameter block address.
    li      s2, 0               # s2 = node byte offset, 2 * j.

    lh      s3, 48(s1)          # Load signed B2.
    slli    s3, s3, 12          # acc = B2 * 4096.

.Lnet_loop:
    # Compute z = ((W[j] * u) >> 12) + B[j].
    add     t0, s1, s2
    lh      a0, 0(t0)
    mv      a1, s0
    call    quiz_mul16

    srai    a0, a0, 12
    add     t0, s1, s2
    lh      t1, 16(t0)
    add     a0, a0, t1

    # Compute t = clamp(z + 16384, 0, 32767).
    li      t0, 16384
    add     a0, a0, t0
    blt     a0, zero, .Lnet_clamp_low

    li      t0, 32767
    bge     t0, a0, .Lnet_lookup
    mv      a0, t0
    j       .Lnet_lookup

.Lnet_clamp_low:
    li      a0, 0

.Lnet_lookup:
    # Split t into table index i and interpolation fraction f.
    andi    a1, a0, 1023        # a1 = f, in 0..1023.
    srli    t0, a0, 10          # t0 = i, in 0..31.
    slli    t0, t0, 1           # Convert the index to a byte offset.
    add     t0, s1, t0

    # Compute (TAB[i + 1] - TAB[i]) * f.
    lh      s4, 50(t0)          # Preserve signed TAB[i] across the call.
    lh      a0, 52(t0)
    sub     a0, a0, s4
    call    quiz_mul16

    # Compute activation = TAB[i] + (interpolation product >> 10).
    srai    a1, a0, 10
    add     a1, a1, s4

    # Accumulate V[j] * activation.
    add     t0, s1, s2
    lh      a0, 32(t0)
    call    quiz_mul16
    add     s3, s3, a0

    addi    s2, s2, 2
    li      t0, 16
    bne     s2, t0, .Lnet_loop

    srai    a0, s3, 12          # Return acc >> 12 using signed arithmetic.

    lw      s4, 8(sp)
    lw      s3, 12(sp)
    lw      s2, 16(sp)
    lw      s1, 20(sp)
    lw      s0, 24(sp)
    lw      ra, 28(sp)
    addi    sp, sp, 32
    ret
    .size quiz_net, .-quiz_net

    .globl quiz_dfs
    .type quiz_dfs, @function
quiz_dfs:
    beqz    a0, .Ldfs_base      # Return x when n is zero.

    addi    sp, sp, -16         # Allocate an aligned stack frame.
    sw      ra, 12(sp)          # Save the return address.
    sw      a0, 8(sp)           # Save this level's n.
    sw      a1, 4(sp)           # Save this level's x.

    addi    a0, a0, -1          # Pass n - 1; a1 still contains x.
    call    quiz_dfs            # Compute dfs(n - 1, x).

    lw      t0, 8(sp)           # Restore this level's n.
    lw      t1, 4(sp)           # Restore this level's x.
    xor     t0, t1, t0          # Compute x XOR n.
    add     a0, a0, t0          # Add to the recursive result modulo 2^32.

    lw      ra, 12(sp)
    addi    sp, sp, 16          # Restore the caller's stack pointer.
    ret

.Ldfs_base:
    mv      a0, a1              # dfs(0, x) = x.
    ret
    .size quiz_dfs, .-quiz_dfs
