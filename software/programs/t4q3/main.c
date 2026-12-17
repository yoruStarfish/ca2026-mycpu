// SPDX-License-Identifier: MIT
// T4 Q3: a counter read and an immediate consumer in a short loop.

#include <stdint.h>
#include <stdio.h>

static volatile uint32_t observed;

int main(void)
{
#if defined(__riscv_zicsr)
    uint32_t sum;

    __asm__ volatile(
        "li t0, 8\n\t"
        "li t3, 0\n\t"
        "1:\n\t"
        "nop\n\t"
        "nop\n\t"
        "csrr t1, mhpmcounter3\n\t"
        "add t3, t3, t1\n\t"
        "addi t0, t0, -1\n\t"
        "nop\n\t"
        "nop\n\t"
        "bnez t0, 1b\n\t"
        "mv %[sum], t3\n\t"
        : [sum] "=r"(sum)
        :
        : "t0", "t1", "t3", "memory");
    observed = sum;
#else
    // The rv32i build cannot read machine counters without Zicsr.
    observed = 0;
#endif

    puts("t4q3: done");
    return 0;
}
