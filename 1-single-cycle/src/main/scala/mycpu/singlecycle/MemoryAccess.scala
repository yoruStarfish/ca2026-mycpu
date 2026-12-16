// SPDX-License-Identifier: MIT
// MyCPU is freely redistributable under the MIT License. See the file
// "LICENSE" for information on usage and redistribution of this file.

package mycpu.singlecycle

import chisel3._
import chisel3.util._

/** Memory access: turns a load or store into a request on the data port and takes the answer.
  *
  * The data port is the bootcamp's `riscv.MemPort`: word-aligned addresses, one write strobe per
  * byte of the word, little-endian. A device may answer in the cycle of the request (the RAM
  * does) or later (the UART holds a write while its transmit FIFO is full); the request must be
  * held, unchanged, until `resp.valid`. A device acts on every request it answers, so a request
  * that should not be on the port writes memory, pops a FIFO or ends the simulation.
  *
  *   - `enable`: the core is running and has an instruction in this cycle.
  *   - `load`, `store`, `funct3`: from decode; `funct3` gives the size and, for loads, the
  *     extension.
  *   - `addr`: the byte address (from the ALU); `store_data`: register rs2.
  *   - `misaligned`: the instruction raises the ISA's address-misaligned exception of a load or
  *     store. This core halts on it (from T3 on it is a trap), and the access is not made.
  *   - `access`: the instruction has an access to make on the data port.
  *   - `done`: the instruction has nothing left to wait for on the data port.
  *   - `fault`: the access was answered, with an error (no device at that address).
  *   - `load_value`: the loaded value, extended to 32 bits (`riscv.LoadExtend`, bootcamp 5.4).
  *   - `access_bytes`, `access_data`: the retire record's view of the access (`TrapRetire.mem`):
  *     its size in bytes, and just the bytes of the access, starting at bit 0 with zeros above
  *     them: the bytes of rs2 that a store writes, or the bytes a load reads.
  */
class MemoryAccess extends Module {
  val io = IO(new Bundle {
    val enable       = Input(Bool()) // core is running, and cycle has instructions
    val load         = Input(Bool()) // wheteher it is load
    val store        = Input(Bool()) // whether it is store
    val funct3       = Input(UInt(3.W))
    val addr         = Input(UInt(32.W))
    val store_data   = Input(UInt(32.W))
    val dmem         = new riscv.MemPort
    val misaligned   = Output(Bool())
    val access       = Output(Bool())
    val done         = Output(Bool())
    val fault        = Output(Bool())
    val load_value   = Output(UInt(32.W))
    val access_bytes = Output(UInt(3.W))
    val access_data  = Output(UInt(32.W))
  })

  val size   = io.funct3(1, 0)     // 0: a byte, 1: a halfword, 2: a word

  // Number of bytes to access.
  val bytes  = (1.U << size)(2, 0) // 1, 2 or 4

  // The address's low two bits identify the first byte lane (2 for address 0x1002).
  val offset = io.addr(1, 0)       // the byte lane of the first byte

  // The four byte lanes of the data port, lane 0 at bits 7..0: whether a store writes the lane,
  // and the byte it puts there.

  // Byte j of rs2; j = 0 is the least significant byte.
  // rs2 0x12345678 -> 12 34 56 78 (4 lanes)
  val rs2_bytes   = VecInit.tabulate(4)(i => io.store_data(8 * i + 7, 8 * i))
  val lane_strobe = Wire(Vec(4, Bool()))
  val lane_data   = Wire(Vec(4, UInt(8.W)))
  // Memory handles one 4-byte word at a time, at a word-aligned address.
  // Clearing the low two address bits selects the word containing the four byte lanes.
  io.dmem.req.bits.addr  := io.addr(31, 2) ## 0.U(2.W)
  io.dmem.req.bits.wstrb := lane_strobe.asUInt // one write-strobe bit per lane; 1 means write
  io.dmem.req.bits.wdata := lane_data.asUInt // one byte of write data per lane
  /*
  lane_strobe(i): whether to write lane i (Bool).
  lane_data(i): the 8-bit value written to lane i.
  */

  // [CA26: Exercise 1.5] Alignment, and the byte lanes of a store
  // Contract: `misaligned` as the Unprivileged spec defines it for the address and size of a load
  // or store ("Load and Store Instructions"). A store writes its 1, 2 or 4 bytes, the low byte of
  // rs2 first, to consecutive byte addresses from `addr` on, all in the word that the port
  // addresses: `lane_strobe(i)` says whether lane i of that word is written, and `lane_data(i)`
  // is the byte that goes there. A lane that is not written may carry anything. A load writes no
  // lane, which is what makes its request a read (`riscv.MemReq`; bootcamp 2.8; handout §T1.4).

  // Check load/store alignment and determine which bytes a store writes in the word.

  // Alignment depends on access size.
  // Byte accesses allow any address.
  // Halfword accesses require bit 0 = 0.
  // Word accesses require bits 1:0 = 00.
  // The low bits of bytes - 1 form alignment masks 0, 1, or 3.
  // The access is misaligned when an address bit selected by that mask is set.
  io.misaligned := (io.load || io.store) &&  (offset & (bytes - 1.U)(1, 0)) =/= 0.U

  // The offset identifies the first lane within a four-byte word.
  // For example, addresses 0x1004 through 0x1007 select lanes 0 through 3.

  // lane_strobe(0..3) records which lanes the store writes.
  // Select the bytes to write, then move them to the address offset.
  val baseMask = MuxLookup(size, 0.U(4.W))(
    Seq(
      0.U -> "b0001".U(4.W), // byte
      1.U -> "b0011".U(4.W), // half
      2.U -> "b1111".U(4.W) // word
    )
  )

  // For sh at 0x1006, shifting baseMask 0011 by offset 2 yields 1100.
  // Thus lanes 2 and 3 are written, while lanes 0 and 1 are unchanged.
  val shiftedMask = (baseMask << offset)(3, 0)

  // Move the low bytes of rs2 to their destination lanes.
  for (i <- 0 until 4) {
    lane_strobe(i) := io.store && shiftedMask(i)
    val sourceIndex = (i.U(2.W) - offset)(1, 0)
    // lane = offset + j   →   j = lane − offset   →   sourceIndex = i − offset
    // Select the byte of rs2 that belongs in this lane.
    lane_data(i) := rs2_bytes(sourceIndex) // one write-data byte for each lane
  }

  val extend = Module(new riscv.LoadExtend)
  extend.io.funct3 := io.funct3
  extend.io.offset := offset
  extend.io.rdata  := io.dmem.resp.bits.rdata
  io.load_value    := extend.io.value
  io.access_bytes  := bytes
  // an answer says something only while it is valid (`riscv.MemPort`)
  io.fault := io.access && io.dmem.resp.valid && io.dmem.resp.bits.error

  // the word that the port answers with, moved so that the first byte of the access is at bit 0
  val read_bytes = io.dmem.resp.bits.rdata >> (offset ## 0.U(3.W))

  // [CA26: Exercise 1.6] Sending the request, waiting for the answer, and what the access moved
  // Contract: the port carries a request in exactly the cycles in which this instruction has an
  // access to make; see the note on stray requests above this class. `access`, `done` and
  // `access_data` are as the header of this class describes them; `access_data` is taken before
  // any sign extension (`TrapRetire` in common/Sim.scala; bootcamp 5.4; handout §T1.4, §T1.5).

  /*
  Decide whether to request memory, when the access finishes, and which data it moved.
  */
  // io.enable: cpu can request the memory in this cycle
  // io.access: the core is an aligned load or store.
  io.access :=  (io.load || io.store) && !io.misaligned
  // Send a memory request for a valid access.
  io.dmem.req.valid := io.enable && io.access
  // The instruction is done when there is no access or the port has responded.
  io.done := !io.access || io.dmem.resp.valid
  val accessMask = MuxLookup(size, 0.U(32.W))(
    Seq(
      0.U -> "h000000ff".U(32.W),
      1.U -> "h0000ffff".U(32.W),
      2.U -> "hffffffff".U(32.W)
    )
  )
  // Record accessed bytes from bit 0 upward, zero-filled above: store data or load data before sign extension.
  io.access_data := Mux(io.store, io.store_data, read_bytes) & accessMask
}
