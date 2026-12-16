// SPDX-License-Identifier: MIT
// quiz-enc: write the instruction builders of Problem A of the quiz here, in RV32I
// assembly. The contracts are in quiz-enc.h; the checks in main.c say what each
// routine must return, and `make -C <task> quiz` prints what it costs.
//
// Rules: base RV32I only (no M, no CSR, no ecall: scripts/quiz-check.py reads this
// object file); the arguments are in a0, a1, ... and the word comes back in a0; s0 to
// s11 and sp must come back as they were; a routine may call another one of this file.
// Every routine below returns zero, so every check fails until you replace it.

    .text

    .globl quiz_mk_i
    .type quiz_mk_i, @function
quiz_mk_i:
    andi    a0, a0, 0x7f        # Keep the 7-bit opcode.

    andi    a1, a1, 0x07        # Keep the 3-bit funct3 field.
    slli    a1, a1, 12          # Place funct3 in bits 14:12.

    andi    a2, a2, 0x1f        # Keep the 5-bit destination register.
    slli    a2, a2, 7           # Place rd in bits 11:7.

    andi    a3, a3, 0x1f        # Keep the 5-bit source register.
    slli    a3, a3, 15          # Place rs1 in bits 19:15.

    slli    a4, a4, 20          # Place the low 12 immediate bits in bits 31:20.

    or      a0, a0, a1
    or      a0, a0, a2
    or      a0, a0, a3
    or      a0, a0, a4          # Return the assembled instruction word.
    ret
    .size quiz_mk_i, .-quiz_mk_i

    .globl quiz_mk_s
    .type quiz_mk_s, @function
quiz_mk_s:
    andi    a0, a0, 7           # Keep funct3 and place it in bits 14:12.
    slli    a0, a0, 12

    andi    a1, a1, 31          # Place rs1 in bits 19:15.
    slli    a1, a1, 15

    andi    a2, a2, 31          # Place rs2 in bits 24:20.
    slli    a2, a2, 20

    andi    t0, a3, 31          # Extract imm[4:0].
    slli    t0, t0, 7           # Place it in bits 11:7.

    srli    t1, a3, 5           # Extract imm[11:5].
    andi    t1, t1, 127
    slli    t1, t1, 25          # Place it in bits 31:25.

    or      a0, a0, a1
    or      a0, a0, a2
    or      a0, a0, t0
    or      a0, a0, t1
    ori     a0, a0, 0x23        # Insert the fixed store opcode.
    ret
    .size quiz_mk_s, .-quiz_mk_s

    .globl quiz_mk_b
    .type quiz_mk_b, @function
quiz_mk_b:
    andi    a0, a0, 7           # Place funct3 in bits 14:12.
    slli    a0, a0, 12

    andi    a1, a1, 31          # Place rs1 in bits 19:15.
    slli    a1, a1, 15
    or      a0, a0, a1

    andi    a2, a2, 31          # Place rs2 in bits 24:20.
    slli    a2, a2, 20
    or      a0, a0, a2

    srli    t0, a3, 12          # Place off[12] in bit 31.
    andi    t0, t0, 1
    slli    t0, t0, 31
    or      a0, a0, t0

    srli    t0, a3, 5           # Place off[10:5] in bits 30:25.
    andi    t0, t0, 63
    slli    t0, t0, 25
    or      a0, a0, t0

    srli    t0, a3, 1           # Place off[4:1] in bits 11:8.
    andi    t0, t0, 15
    slli    t0, t0, 8
    or      a0, a0, t0

    srli    t0, a3, 11          # Place off[11] in bit 7.
    andi    t0, t0, 1
    slli    t0, t0, 7
    or      a0, a0, t0

    ori     a0, a0, 0x63        # Insert the fixed branch opcode.
    ret
    .size quiz_mk_b, .-quiz_mk_b

    .globl quiz_mk_j
    .type quiz_mk_j, @function
quiz_mk_j:
    andi    a0, a0, 31          # Place rd in bits 11:7.
    slli    a0, a0, 7

    srli    t0, a1, 20          # Place off[20] in bit 31.
    andi    t0, t0, 1
    slli    t0, t0, 31
    or      a0, a0, t0

    srli    t0, a1, 1           # Place off[10:1] in bits 30:21.
    andi    t0, t0, 1023
    slli    t0, t0, 21
    or      a0, a0, t0

    srli    t0, a1, 11          # Place off[11] in bit 20.
    andi    t0, t0, 1
    slli    t0, t0, 20
    or      a0, a0, t0

    srli    t0, a1, 12          # Place off[19:12] in bits 19:12.
    andi    t0, t0, 255
    slli    t0, t0, 12
    or      a0, a0, t0

    ori     a0, a0, 0x6f        # Insert the fixed JAL opcode.
    ret
    .size quiz_mk_j, .-quiz_mk_j

    .globl quiz_mk_u
    .type quiz_mk_u, @function
quiz_mk_u:
    andi    a0, a0, 0x7f        # Keep the 7-bit opcode.

    andi    a1, a1, 0x1f        # Keep the 5-bit destination register.
    slli    a1, a1, 7           # Place rd in instruction bits 11:7.

    slli    a2, a2, 12          # Place imm20 in instruction bits 31:12.

    or      a0, a0, a1          # Combine opcode and rd.
    or      a0, a0, a2          # Add the immediate field.
    ret
    .size quiz_mk_u, .-quiz_mk_u