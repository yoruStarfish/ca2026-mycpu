// SPDX-License-Identifier: MIT
// T5 Q3: compare a SimCtrl PUTC store with a RAM store in equal-length loops.

#include <mmio.h>
#include <stdint.h>

static volatile uint32_t ram_word;

int main(void)
{
    volatile uint32_t *putc =
        (volatile uint32_t *) (SIMCTRL_BASE + SIMCTRL_PUTC);
    volatile uint32_t *ram = &ram_word;

    __asm__ volatile(
        "mv t2, %[base]\n\t"
        "li t1, 65\n\t"
        "li t0, 4\n\t"
        "1:\n\t"
        "nop\n\t"
        "sw t1, 0(t2)\n\t"
        "nop\n\t"
        "addi t0, t0, -1\n\t"
        "nop\n\t"
        "nop\n\t"
        "bnez t0, 1b\n\t"
        :
        : [base] "r"(putc)
        : "t0", "t1", "t2", "memory");

    __asm__ volatile(
        "mv t2, %[base]\n\t"
        "li t1, 0x1234\n\t"
        "li t0, 4\n\t"
        "2:\n\t"
        "nop\n\t"
        "sw t1, 0(t2)\n\t"
        "nop\n\t"
        "addi t0, t0, -1\n\t"
        "nop\n\t"
        "nop\n\t"
        "bnez t0, 2b\n\t"
        :
        : [base] "r"(ram)
        : "t0", "t1", "t2", "memory");

    *putc = '\n';
    return ram_word == 0x1234u ? 0 : 1;
}
