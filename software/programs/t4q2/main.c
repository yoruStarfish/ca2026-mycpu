// SPDX-License-Identifier: MIT
// T4 Q2: a multiply immediately followed by a store of its result.

#include <stdint.h>
#include <stdio.h>

static volatile uint32_t words[2];

int main(void)
{
#if defined(__riscv_m)
    volatile uint32_t *base = words;

    __asm__ volatile(
        "mv t2, %[base]\n\t"
        "li t1, 7\n\t"
        "li t0, 4\n\t"
        "1:\n\t"
        "nop\n\t"
        "mul a1, t1, t1\n\t"
        "sw a1, 4(t2)\n\t"
        "nop\n\t"
        "addi t0, t0, -1\n\t"
        "nop\n\t"
        "nop\n\t"
        "bnez t0, 1b\n\t"
        :
        : [base] "r"(base)
        : "t0", "t1", "t2", "a1", "memory");
#else
    // The rv32i build is checked as a user program and has no M instruction.
    words[1] = 7u * 7u;
#endif

    printf("t4q2: %u\n", (unsigned) words[1]);
    return words[1] == 49u ? 0 : 1;
}
