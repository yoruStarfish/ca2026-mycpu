// SPDX-License-Identifier: MIT
// MyCPU is freely redistributable under the MIT License. See the file
// "LICENSE" for information on usage and redistribution of this file.

package mycpu.soc

import chisel3._
import chisel3.util._
import mycpu.common.MemMap

/** One row of the crossbar's region table: the window of a slave (`MemMap`). A window is
  * a power of two in size and aligned to it, as every window of `MemMap` is.
  *
  * @param base
  *   the first address of the window
  * @param size
  *   its size in bytes
  * @param perMaster
  *   the slave has a port of its own for each master (the dual-ported RAM), so the two masters
  *   never wait for each other there; otherwise the slave has one port, which the masters share
  */
case class Region(base: Long, size: Long, perMaster: Boolean = false) {
  require(base >= 0 && size > 0 && base + size <= (1L << 32), f"bad region 0x$base%x + 0x$size%x")
  // the slaves index their window with the low address bits only
  require(
    isPow2(size) && base % size == 0,
    f"region 0x$base%x + 0x$size%x: the size must be a power of two that divides the base"
  )
}

/** One master to `regions.size` slaves: the address decoder of the crossbar ([[Axi4LiteXbar]]).
  *
  * Reads and writes are decoded independently, each from its own address channel. The master may
  * have one read and one write outstanding; a further AR (AW, W) is not taken until the R (B)
  * transfer of the previous one, and may be taken in the very cycle of that transfer. W carries no
  * address, so it follows the AW of its write: it is passed on in a cycle in which `AWVALID` is
  * high or after the AW transfer, never earlier (a master that sends W first waits for its AW).
  *
  * An address in no region is answered here with `DECERR` (spec §A3.4.4): AR, or AW and W, are
  * taken at once, the response comes in the next cycle, read data is 0, and no slave sees
  * anything of it.
  *
  * `VALID`s to the slaves and `READY`s to the master are combinational in the master's `VALID`s
  * and the slaves' `READY`s; a new request also depends on the response transfer that makes room
  * for it. The slaves' `RVALID` and `BVALID` must therefore not depend combinationally on their
  * inputs.
  *
  * @param mutant
  *   a known bug for negative tests: `"no-decerr"` answers an unmapped address with `OKAY`
  */
class Axi4LiteDecoder(regions: Seq[Region], mutant: Option[String] = None) extends Module {
  require(regions.nonEmpty, "the decoder needs at least one region")
  val io = IO(new Bundle {
    val master = Flipped(new Axi4LiteIO)
    val slaves = Vec(regions.size, new Axi4LiteIO)
  })
  private val unmapped_resp = (if (mutant.contains("no-decerr")) Axi4Lite.Resp.Okay else Axi4Lite.Resp.DecErr).U

  /** One-hot: the region that holds `addr` (all low for an unmapped address). */
  private def decode(addr: UInt): Vec[Bool] = VecInit(regions.map(r => MemMap.in(addr, r.base, r.size)))

  // ---- reads
  val r_active = RegInit(false.B)               // an AR was taken and its R has not been
  val r_sel    = Reg(Vec(regions.size, Bool())) // the slave it went to, one-hot
  val r_none   = !r_sel.asUInt.orR              // it went to no slave: answer DECERR
  val ar_hit   = decode(io.master.ar.bits.addr)
  val ar_none  = !ar_hit.asUInt.orR
  val ar_open  = !r_active || io.master.r.fire  // room for a read
  for ((slave, k) <- io.slaves.zipWithIndex) {
    slave.ar.valid := io.master.ar.valid && ar_open && ar_hit(k)
    slave.ar.bits  := io.master.ar.bits
    slave.r.ready  := io.master.r.ready && r_active && r_sel(k)
  }
  when(io.master.ar.fire) {
    r_active := true.B
    r_sel    := ar_hit
  }.elsewhen(io.master.r.fire) {
    r_active := false.B
  }
  // [CA26: Exercise 5.3] The way back, and an address that no slave owns
  // Contract: the master's AR is taken when there is room (`ar_open`) and the slave it addresses
  // takes it. The master's R channel carries the response of the slave that took the outstanding
  // read (`r_active`, `r_sel`), with that slave's `valid` and payload. A read of an address in
  // no region (`ar_none`, remembered in `r_none`) is taken at once, reaches no slave, and is
  // answered here, a cycle later at the earliest, with data 0 and the response `unmapped_resp`
  // (AMBA AXI4-Lite spec §A3.4.4; bootcamp 2.3 for `Mux1H`; handout §T5.3).

  /*
  Usage: Mux1H(the row of select bits, the value for each position)
  Meaning: exactly one bit of that row is 1, and Mux1H returns the value for that position.
  */

  // The master's read request is taken: the decoder is free, and
  //   the address has no matching slave -> the decoder takes it itself at once
  //   the address has a matching slave  -> that slave took it
  io.master.ar.ready := ar_open && ( ar_none || Mux1H( ar_hit, io.slaves.map(_.ar.ready) ) ) // The decoder tells the master "I took the read request you sent this cycle".

  /*
  When the CPU executes lw t0, 0(a0), it only sends out an address, e.g. 0x1000_0000.
  It does not know, and does not care, whether this address is the RAM or the UART.
  So a piece of hardware in between looks at the address and decides which device to send it to. That is the decoder.
  Computer organization calls it address decoding: the high bits of the address decide which chip to select.
  */

  // io.master.r.valid: on the R channel, the decoder tells the master "the response to your read arrives this cycle"
  //   Direction: decoder -> master (R is a response channel, so the decoder gives valid, not the master)
  //
  //   Both conditions must hold:
  //   1. r_active = 1: a read has been taken and is still waiting for its response
  //      (r_active is a register that becomes 1 only in the cycle after AR is taken, so the response comes in the next cycle at the earliest)
  //   2. Look at where that read was sent (using the stored r_none and r_sel, not this cycle's ar_none and ar_hit):
  //      - r_none = 1: no device at the address, nothing was sent to a slave -> the decoder responds itself (DECERR), so it is simply 1
  //      - otherwise: r_sel remembers which slave it was sent to -> that slave must send R this cycle (its r.valid = 1)
  //
  //   Example: lw reads 0x1000_0000 (UART) -> the UART bit of r_sel = 1
  //         -> io.master.r.valid is 1 only in the cycle in which the UART's r.valid = 1

  // r_sel: a register, a row of bits; the bit of the slave that the read was sent to is 1
  io.master.r.valid := r_active && ( r_none || Mux1H( r_sel, io.slaves.map(_.r.valid) ) )

  // io.master.r.bits: the content of the R channel's response, data and resp given separately
  //   r_none = 1: no device at the address -> the decoder answers itself: data 0, response code unmapped_resp (DECERR, the code for an address with no device)
  //   otherwise: use r_sel to pick that slave, and pass on its data and response code
  io.master.r.bits.data := Mux( r_none, 0.U, Mux1H( r_sel, io.slaves.map(_.r.bits.data) ) )
  io.master.r.bits.resp := Mux( r_none, unmapped_resp, Mux1H( r_sel, io.slaves.map(_.r.bits.resp) ) )


  // ---- writes: the current write lasts from its first AW or W transfer to its B transfer
  val aw_sent = RegInit(false.B)               // its AW was taken
  val w_sent  = RegInit(false.B)               // its W was taken
  val w_sel   = Reg(Vec(regions.size, Bool())) // the slave its AW went to, one-hot
  val w_none  = !w_sel.asUInt.orR              // its AW went to no slave: answer DECERR
  val aw_hit  = decode(io.master.aw.bits.addr)
  val aw_none = !aw_hit.asUInt.orR
  val aw_open = !aw_sent || io.master.b.fire   // room for an AW
  val w_open  = !w_sent || io.master.b.fire    // room for a W
  // Where a W goes: to the slave of the AW already taken, else to the slave of the AW on offer.
  val routed  = aw_sent && !io.master.b.fire
  val w_known = routed || io.master.aw.valid
  val w_hit   = Mux(routed, w_sel, aw_hit)
  val w_lost  = !w_hit.asUInt.orR // the W goes to no slave
  val b_due   = aw_sent && w_sent
  for ((slave, k) <- io.slaves.zipWithIndex) {
    slave.aw.valid := io.master.aw.valid && aw_open && aw_hit(k)
    slave.aw.bits  := io.master.aw.bits
    slave.w.valid  := io.master.w.valid && w_open && w_known && w_hit(k)
    slave.w.bits   := io.master.w.bits
    slave.b.ready  := io.master.b.ready && b_due && w_sel(k)
  }
  aw_sent := (aw_sent && !io.master.b.fire) || io.master.aw.fire
  w_sent  := (w_sent && !io.master.b.fire) || io.master.w.fire
  when(io.master.aw.fire)(w_sel := aw_hit)
  // [CA26: Exercise 5.3] The way back, and an address that no slave owns
  // Contract: as for reads. AW is taken when there is room (`aw_open`) and its slave takes it; W
  // when there is room (`w_open`), its slave is known (`w_known`, `w_hit`) and that slave takes
  // it. B carries the response of the slave of the current write once both transfers are done
  // (`b_due`, `w_sel`). A write to an address in no region (`aw_none`, `w_lost`, `w_none`) has
  // its AW and W taken at once, reaches no slave, and is answered here with `unmapped_resp`
  // (AMBA AXI4-Lite spec §A3.3.1 and §A3.4.4; handout §T5.3).

  // io.master.aw.ready: the decoder tells the master "I took the write address you sent this cycle"
  //   the decoder is free (aw_open), and
  //   the address has no matching slave (aw_none) -> the decoder takes it itself at once
  //   the address has a matching slave -> use aw_hit to pick that slave, and see whether it took it
  io.master.aw.ready := aw_open && ( aw_none || Mux1H( aw_hit, io.slaves.map(_.aw.ready) ) )

  // io.master.w.ready: the decoder tells the master "I took the write data you sent this cycle"
  //   W has no address and follows the AW of the same write, so there is one more condition: where it goes must be known (w_known)
  //   free (w_open), destination known (w_known), and
  //   no matching slave (w_lost) -> the decoder takes it itself at once
  //   a matching slave -> use w_hit to pick that slave, and see whether it took it
  io.master.w.ready := w_open && w_known && ( w_lost || Mux1H( w_hit, io.slaves.map(_.w.ready) ) )

  // io.master.b.valid: on the B channel, the decoder tells the master "the response to your write arrives this cycle"
  //   Direction: decoder -> master
  //   AW and W have both been taken (b_due), and
  //   it was not sent to any slave (w_none) -> the decoder responds itself, so it is simply 1
  //   it was sent to a slave -> use w_sel to pick that slave, and see whether it has sent B
  io.master.b.valid := b_due && ( w_none || Mux1H( w_sel, io.slaves.map(_.b.valid) ) )

  // io.master.b.bits.resp: the response code of the B channel (B has only resp; a write returns no data)
  //   it was not sent to any slave (w_none) -> the decoder answers unmapped_resp (DECERR) itself
  //   otherwise: use w_sel to pick that slave, and pass on its response code
  io.master.b.bits.resp := Mux( w_none, unmapped_resp, Mux1H( w_sel, io.slaves.map(_.b.bits.resp) ) )

}

/** Two masters to one slave, with a fixed priority: `io.high` before `io.low` (the crossbar
  * connects the data master to `high` and the instruction master to `low`, T5-03).
  *
  * Reads and writes are arbitrated independently, so a read of one master and a write of the
  * other can be outstanding together. Per direction the slave has one transaction outstanding; the
  * next one may be passed on in the cycle the response of the previous one is transferred.
  *
  * '''Grant.''' When the slave is free in a direction and both masters ask, `high` gets it and
  * `low` waits; `low` is served when `high` does not ask. A grant is kept once it shows at the
  * slave: an `ARVALID` (or the `AWVALID`/`WVALID` of a write) that the slave has seen stays with
  * that master, payload unchanged, until the transfer (spec §A3.2.1), even if `high` starts to ask
  * in the meantime. A write keeps the slave from the cycle its `AWVALID` shows there to its B
  * transfer; its W is passed on only inside that span, which is what [[Axi4LiteDecoder]] delivers.
  *
  * Like the decoder, the arbiter is combinational from the masters' `VALID`s to the slave and from
  * the slave's `READY`s back, and a new grant depends on the response transfer that frees the
  * slave.
  */
class Axi4LiteArbiter extends Module {
  val io = IO(new Bundle {
    val high  = Flipped(new Axi4LiteIO)
    val low   = Flipped(new Axi4LiteIO)
    val slave = new Axi4LiteIO
  })

  // ---- reads
  val ar_kept  = RegInit(false.B) // ARVALID showed at the slave and was not taken: the grant is kept
  val ar_owner = Reg(Bool())      // ... by `low` (true) or `high` (false)
  val r_busy   = RegInit(false.B) // a read is outstanding at the slave
  val r_owner  = Reg(Bool())      // ... of `low` (true) or `high` (false)
  val ar_open  = !r_busy || io.slave.r.fire
  val ar_low   = Wire(Bool())     // `low` has the AR channel in this cycle
  io.slave.ar.valid := ar_open && Mux(ar_low, io.low.ar.valid, io.high.ar.valid)
  io.slave.ar.bits  := Mux(ar_low, io.low.ar.bits, io.high.ar.bits)
  io.high.ar.ready  := ar_open && !ar_low && io.slave.ar.ready
  io.low.ar.ready   := ar_open && ar_low && io.slave.ar.ready
  // [CA26: Exercise 5.2] The grant
  // Contract: `ar_low` says which master's AR is passed to the slave in this cycle (true: `low`).
  // `high` has priority whenever the choice is open, and `low` gets the channel when `high` does
  // not ask. The choice is not open after a cycle in which the slave saw `ARVALID` and did not
  // take it: the slave must then see the same master's request again. `ar_kept` and `ar_owner`
  // are registers for you to keep what that takes (AMBA AXI4-Lite spec §A3.2.1; bootcamp
  // 3.2_interlude (Decoupled); handout §T5.3).

  /*
  The CPU of T4 has two memory ports, and both may want an access in the same cycle:
    one fetches instructions
    one does load / store
  --> structural hazard: if the whole computer has only one memory with one port, IF and MEM both want it in the same cycle
  Some memories and peripherals can take only one request at a time.
  So when both ports want the same device in the same cycle, something must decide which one goes first. 5.2 writes this decision
  The two solutions of the textbook:
  1. Separate instruction and data memories (I-mem, D-mem), each with its own port, so they never collide.
  2. With only one port, let MEM go first, and stall IF for one cycle.
  */

  /*
  IF and MEM of T4 each have a memory port, connected to the two Axi4LiteMasters of T5:
    - I master: IF's requests go out here, the CPU's instruction port (fetch), which fetches instructions
    - D master: MEM's load / store go out here, the CPU's data port (load/store)

  slave: the "memory or device" that a request goes to, e.g. RAM, UART, VGA; it waits for a master to come to it.
    - RAM: has two ports, IF and MEM use one each -> solution 1, no collision.
    - ROM, UART and so on: only one port -> they may collide -> use solution 2.

  arbiter: the piece of hardware that implements solution 2:
    - It sits in front of a slave with only one port.
    - On a collision, it decides who uses it this cycle.

    - In the code: D is connected to io.high, I to io.low
    - The names of the two input ports on the arbiter's left side (L144-145):
        io.high: the side with the higher priority, connected to the D master; on a collision high goes first, because the instruction in MEM is older and must complete first
        io.low: the side with the lower priority, connected to the I master
      The connection is at L263-264:
        arbiter.io.high <> d_decoder.io.slaves(k)
        arbiter.io.low <> i_decoder.io.slaves(k)
    Meaning: when both sides want it at the same time, D goes first.
  */

  // (1) Who gets AR this cycle
  //     Case 2 (ar_kept=1, a request is held): give it to the same side as last time (the previous cycle)
  //     Case 1 (ar_kept=0): if high requests, give it to high (ar_low = 0), otherwise to low (ar_low = 1)
  // io.high.ar.valid: MEM (high) has a read request this cycle
  ar_low := Mux( ar_kept, ar_owner, !io.high.ar.valid )
  /*
  MEM requests (io.high.ar.valid = 1) -> ar_low = 0 -> give it to MEM
  MEM does not request (io.high.ar.valid = 0) -> ar_low = 1 -> give it to IF
  */

  // (2) Remember: the slave saw valid this cycle but did not take it -> the grant must be held in the next cycle

  /*
  ar_kept (L150): in the previous cycle, did the slave "see a request but not take it"
    - 1 = yes, the grant is held this cycle; but this does not say whose request is held, so ar_owner decides that
    - 0 = no, this cycle decides as usual (case 1)
  ar_owner (L151): a register that stores "the ar_low of the previous cycle", i.e. who got the read port in the previous cycle
    - true = low (IF)
    - false = high (MEM)
  */
  ar_kept  := io.slave.ar.valid && !io.slave.ar.ready // valid: the sending side says "I have something to send this cycle" // ready: the receiving side says "I can take it this cycle"
  ar_owner := ar_low


  when(io.slave.ar.fire) {
    r_busy  := true.B
    r_owner := ar_low
  }.elsewhen(io.slave.r.fire) {
    r_busy := false.B
  }
  io.high.r.valid  := io.slave.r.valid && r_busy && !r_owner
  io.low.r.valid   := io.slave.r.valid && r_busy && r_owner
  io.high.r.bits   := io.slave.r.bits
  io.low.r.bits    := io.slave.r.bits
  io.slave.r.ready := r_busy && Mux(r_owner, io.low.r.ready, io.high.r.ready)

  // ---- writes: a write holds the slave from the cycle its AWVALID shows there to its B transfer
  val w_held   = RegInit(false.B)               // a write holds the slave
  val w_owner  = Reg(Bool())                    // ... of `low` (true) or `high` (false)
  val aw_done  = Reg(Bool())                    // its AW was taken
  val w_done   = Reg(Bool())                    // its W was taken
  val b_due    = w_held && aw_done && w_done
  val w_free   = !w_held || io.slave.b.fire
  val w_low    = Wire(Bool())                   // `low` has AW and W in this cycle
  val aw_valid = Mux(w_low, io.low.aw.valid, io.high.aw.valid)
  val w_valid  = Mux(w_low, io.low.w.valid, io.high.w.valid)
  val aw_go    = w_free || !aw_done             // the write's AW is still to be passed on
  val w_go     = Mux(w_free, aw_valid, !w_done) // and its W, once the write has begun
  io.slave.aw.valid := aw_valid && aw_go
  io.slave.aw.bits  := Mux(w_low, io.low.aw.bits, io.high.aw.bits)
  io.slave.w.valid  := w_valid && w_go
  io.slave.w.bits   := Mux(w_low, io.low.w.bits, io.high.w.bits)
  io.high.aw.ready  := !w_low && aw_go && io.slave.aw.ready
  io.low.aw.ready   := w_low && aw_go && io.slave.aw.ready
  io.high.w.ready   := !w_low && w_go && io.slave.w.ready
  io.low.w.ready    := w_low && w_go && io.slave.w.ready
  aw_done           := (aw_done && !w_free) || io.slave.aw.fire
  w_done            := (w_done && !w_free) || io.slave.w.fire
  // [CA26: Exercise 5.2] The grant
  // Contract: `w_low` says which master's AW and W are passed to the slave in this cycle (true:
  // `low`). A write holds the slave from the cycle its `AWVALID` shows there (`aw_valid`) until
  // its B transfer; `w_free` is high in a cycle in which no write holds it or that B transfer
  // happens, and the choice is then open, made from the masters' `AWVALID` as for reads.
  // Otherwise it is the holding write's master. `w_held` and `w_owner` are registers for you to
  // keep that in; `b_due` and `w_free` read them (handout §T5.3).

  /*
  w_free: in this cycle, whether this slave can start a new write (L186)
  - 1 = a new write can start -> decide by MEM priority: give it to MEM if MEM has a write request, otherwise to IF
  - 0 = the previous write is not done yet (its B has not come back) -> keep the master of the previous write (w_owner), whatever MEM requests

  The two cases with w_free = 1:
  - no write occupies this slave (!w_held)
  - a write occupies it, but its B comes back in this very cycle, so that write ends in this cycle (io.slave.b.fire)

  Compared with the divider: w_held is the divider's busy, w_free is "can a new division start this cycle" (the divider is not busy, or it finishes in this very cycle)

  w_owner: whose write is the one occupying the slave (1 = IF, 0 = MEM)
  io.high.aw.valid: whether MEM has a write request this cycle
  */

  // w_low: who gets the write port this cycle (1 = IF/low, 0 = MEM/high)
  //   when a new write can start (w_free): give it to MEM if MEM requests, otherwise to IF
  //   when occupied: give it to the side that occupies it
  w_low := Mux( w_free, !io.high.aw.valid, w_owner )

  /*
  w_held: in the next cycle, whether this slave has a write that is not done yet (L181)
  - 1 = yes: a write of the other master must wait
  - 0 = no: a new write can start

  It is decided in two cases:
  1. In this cycle w_free = 0 (the B of the previous write has not come back)
     -> not done in the next cycle either: w_held = 1 (true.B)
  2. In this cycle w_free = 1 (a new write can start this cycle; who gets it is decided by MEM priority)
     - aw_valid = 1: the selected master has an AW write request -> a new write starts this cycle
       -> w_held = 1 in the next cycle
     - aw_valid = 0: the selected master has no write request -> no write starts
       -> w_held = 0 in the next cycle
     So in this case w_held = aw_valid
  */
  w_held := Mux( w_free, aw_valid, true.B )

  // w_owner: whose write occupies the slave (remember who got it this cycle)
  w_owner := w_low

  io.high.b.valid  := io.slave.b.valid && b_due && !w_owner
  io.low.b.valid   := io.slave.b.valid && b_due && w_owner
  io.high.b.bits   := io.slave.b.bits
  io.low.b.bits    := io.slave.b.bits
  io.slave.b.ready := b_due && Mux(w_owner, io.low.b.ready, io.high.b.ready)
}

/** The interconnect of the SoC (T5-03): the instruction master `io.i` and the data master `io.d`
  * to the slaves of a region table.
  *
  * Each master has an [[Axi4LiteDecoder]]; each shared slave has an [[Axi4LiteArbiter]] with the
  * data master on its `high` side. So:
  *   - accesses of the two masters to different slaves, or to a `perMaster` slave, proceed in
  *     parallel and never wait for each other;
  *   - when both want the same shared slave in the same direction, D wins and I waits; I is served
  *     when D does not ask (D does not starve I as long as D is idle on that slave now and then);
  *     an I request that the slave has already seen is finished first;
  *   - reads and writes are decoded and arbitrated independently;
  *   - an address in no region is answered with `DECERR` and reaches no slave.
  *
  * The crossbar adds no cycle: a request reaches its slave in the cycle the master raises
  * `VALID`, and the response reaches the master in the cycle the slave raises it. Its
  * combinational paths are those of the decoder and the arbiter; the slaves' `RVALID` and `BVALID`
  * must come from registers.
  *
  * '''Slave ports.''' `io.slaves` has one port per shared region and two per `perMaster` region
  * (I, then D), in table order; `Axi4LiteXbar.port` gives the index.
  *
  * @param regions
  *   the region table (they must not overlap)
  * @param mutant
  *   a known bug for negative tests, see [[Axi4LiteDecoder]]
  */
class Axi4LiteXbar(regions: Seq[Region], mutant: Option[String] = None) extends Module {
  require(mutant.forall(Axi4LiteXbar.mutants.contains), s"unknown mutant $mutant")
  for (Seq(a, b) <- regions.sortBy(_.base).sliding(2))
    require(a.base + a.size <= b.base, f"the regions at 0x${a.base}%08x and 0x${b.base}%08x overlap")
  val io = IO(new Bundle {
    val i      = Flipped(new Axi4LiteIO)
    val d      = Flipped(new Axi4LiteIO)
    val slaves = Vec(Axi4LiteXbar.ports(regions), new Axi4LiteIO)
  })

  val i_decoder = Module(new Axi4LiteDecoder(regions, mutant))
  val d_decoder = Module(new Axi4LiteDecoder(regions, mutant))
  i_decoder.io.master <> io.i
  d_decoder.io.master <> io.d
  for ((region, k) <- regions.zipWithIndex) {
    if (region.perMaster) {
      io.slaves(Axi4LiteXbar.port(regions, k, Axi4LiteXbar.I)) <> i_decoder.io.slaves(k)
      io.slaves(Axi4LiteXbar.port(regions, k, Axi4LiteXbar.D)) <> d_decoder.io.slaves(k)
    } else {
      val arbiter = Module(new Axi4LiteArbiter)
      arbiter.io.high <> d_decoder.io.slaves(k)
      arbiter.io.low <> i_decoder.io.slaves(k)
      io.slaves(Axi4LiteXbar.port(regions, k)) <> arbiter.io.slave
    }
  }
}

/** The port layout and the mutants of [[Axi4LiteXbar]]. */
object Axi4LiteXbar {

  /** The mutants `Axi4LiteXbar` can be built with (negative tests only). */
  val mutants: Set[String] = Set("no-decerr")

  /** The masters, as the `master` argument of [[port]]. */
  val I = 0
  val D = 1

  /** How many slave ports the crossbar of `regions` has. */
  def ports(regions: Seq[Region]): Int = regions.map(r => if (r.perMaster) 2 else 1).sum

  /** The index in `io.slaves` of the port of region `index` (for a `perMaster` region: of the
    * port that belongs to `master`, [[I]] or [[D]]).
    */
  def port(regions: Seq[Region], index: Int, master: Int = I): Int = {
    require(master == I || master == D, s"no master $master")
    ports(regions.take(index)) + (if (regions(index).perMaster) master else 0)
  }
}
