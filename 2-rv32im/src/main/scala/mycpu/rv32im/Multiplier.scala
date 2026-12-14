// SPDX-License-Identifier: MIT
// MyCPU is freely redistributable under the MIT License. See the file
// "LICENSE" for information on usage and redistribution of this file.

package mycpu.rv32im

import chisel3._
import chisel3.util._

/** The four multiplications of the M extension. The values are in the order of funct3: an
  * instruction's `MulOp` is the low two bits of its funct3 (Unprivileged spec, "M" extension).
  */
object MulOp extends ChiselEnum {
  val Mul, Mulh, Mulhsu, Mulhu = Value
}

/** The single-cycle multiplier (T2-02): `result` is the half of the 64-bit product `a` x `b` that
  * `op` asks for. `Mul` gives the low half; `Mulh`, `Mulhsu` and `Mulhu` give the high half, with
  * the operands read as signed x signed, signed x unsigned and unsigned x unsigned.
  *
  * It is combinational (a `RawModule`: there is no clock and no state), built around one signed
  * multiplier of 33 x 33 bits, which the four instructions share. The whole product is formed in
  * the cycle of the instruction, so this is one of the longest paths of a core that uses it:
  * an FPGA maps it to its hard multipliers, and elsewhere it is the first candidate for a
  * register stage. T2-02 asks for one cycle.
  */
class Multiplier extends RawModule {
  val io = IO(new Bundle {
    val op     = Input(MulOp())
    val a      = Input(UInt(32.W))
    val b      = Input(UInt(32.W))
    val result = Output(UInt(32.W))
  })

  // [CA26: Exercise 2.2] One signed multiplier for four instructions
  // Contract: `product` is the 64-bit product of `a` and `b` as the instruction reads them, each
  // operand as a two's complement number or as an unsigned one, from the one signed multiplier
  // of this class; `result` is the half the instruction returns (Unprivileged spec, "M"
  // extension, multiplication operations; bootcamp 2.4 and 2.7 for widths and signed
  // arithmetic; handout §T2.2).

  // The four M-extension multiply instructions share a 32 x 32 -> 64-bit product.
  // They differ in operand signedness and which half of the product they return.
  // mul mulh mulhsu(signed, unsigned) mulhu

  // Extend each operand by one bit so one signed multiplier also handles unsigned operands.
  /*
  Treatment of a          33rd bit       Example: a = 0xFFFFFFFF
  Signed                  copy bit 31    1_FFFFFFFF represents -1 as a signed 33-bit number.
  Unsigned                zero           0_FFFFFFFF represents 4294967295 as a signed 33-bit number.

  Extend a with io.a(31) for Mulh and Mulhsu; otherwise extend it with zero.
  Extend b with io.b(31) only for Mulh; otherwise extend it with zero.
  Convert both 33-bit values to SInt, multiply them, and take the low 64 bits.
  */
  val a_signed = io.op === MulOp.Mulh || io.op === MulOp.Mulhsu  // whether a is signed
  val b_signed = io.op === MulOp.Mulh          // whether b is signed

  val a33 = Mux(a_signed, io.a(31) ## io.a, 0.U(1.W) ## io.a)
  val b33 = Mux(b_signed, io.b(31) ## io.b, 0.U(1.W) ## io.b)
  val product = (a33.asSInt * b33.asSInt)(63,0)       // multiply and take the low 64 bits
  // [CA26: Exercise 2.2] One signed multiplier for four instructions
  // Contract: the half of `product` that `op` returns.

  /*
  MulOp.Mul returns the low 32 bits of product: product(31, 0).
  The other three operations return the high 32 bits: product(63, 32).
  */
  io.result := Mux(io.op === MulOp.Mul, product(31, 0), product(63, 32))
}
