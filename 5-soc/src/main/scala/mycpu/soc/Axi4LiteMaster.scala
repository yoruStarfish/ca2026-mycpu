// SPDX-License-Identifier: MIT
// MyCPU is freely redistributable under the MIT License. See the file
// "LICENSE" for information on usage and redistribution of this file.

package mycpu.soc

import chisel3._

/** The bridge from a core's memory port to an AXI4-Lite master (T5-01). The SoC has two: one for
  * the instruction port and one for the data port.
  *
  * '''Core side''' (`io.core`, the bootcamp's `MemPort`: a `Decoupled` request and a `Valid`
  * response, the contract of T4-06). A request with `wstrb` 0 is a read and goes out on AR; any
  * other request is a write and goes out on AW and W, with `wstrb` as `WSTRB`. The response is
  * valid for exactly one cycle, the cycle in which R or B arrives: `rdata` is `RDATA` (for a write,
  * nothing in particular) and `error` is set for `SLVERR` and for `DECERR`, which the core turns
  * into an access fault. The response comes at least one cycle after the request was taken.
  *
  * '''One transaction at a time.''' AXI4-Lite does not order reads against writes, so the adapter
  * never has more than one transaction outstanding: a store has its B response before the next
  * load starts.
  *
  * '''Who holds the request''' (`holdsRequest`):
  *   - `false` (the pipeline of T4): the core sends a request once. It is taken in the cycle with
  *     `req.valid && req.ready`, and the adapter keeps its own copy, so the core may present
  *     anything afterwards. `req.ready` is high while nothing is outstanding and also in the cycle
  *     a response arrives, so the next request can start in the cycle the previous one ends: with a
  *     slave that answers after one cycle, sequential reads run at one word per cycle. While
  *     `req.ready` is low the core may change or withdraw the request; nothing is assumed of it,
  *     so nothing is asserted.
  *   - `true` (a core that ignores `ready`, as the single-cycle cores do): the core holds
  *     `req.valid` and the same payload from the first cycle until the cycle of the response. The
  *     adapter asserts exactly that. `req.ready` equals `resp.valid`, and the next request starts
  *     in the cycle after the response, so an access takes two cycles at least.
  *
  * '''AXI side.''' Each of `ARVALID`, `AWVALID` and `WVALID` rises in the cycle the request
  * starts and stays high, with a stable payload, until its own `READY`; AW and W complete
  * independently, in either order or together. `RREADY` and `BREADY` are constantly high: the
  * adapter always takes a response in the cycle it comes, so it never stalls a slave, and a
  * response that no transaction is waiting for is dropped. All `VALID`s are low while reset is
  * asserted (spec §A3.1.2), whatever the core drives, and a reset in the middle of a transaction
  * forgets it: the slaves must be reset together with the adapter. The core gets no response while
  * reset is asserted, not even from a slave whose `RVALID`/`BVALID` register still shows the old
  * response in the first cycle of a synchronous reset.
  *
  * Combinational paths: `req.valid` and the request's payload reach the three request channels in
  * the same cycle; `ARVALID`/`AWVALID`/`WVALID` never depend on a `READY`. With
  * `holdsRequest = false`, `req.ready` and through it a new `ARVALID`/`AWVALID`/`WVALID` depend on
  * `RVALID`/`BVALID` of the transaction that ends: this is what lets a request follow a response
  * without an idle cycle, and it is a deliberate departure from spec §A3.1.1 ("no combinatorial
  * paths between input and output signals"). It is safe with slaves whose `RVALID` and `BVALID`
  * come from registers, which every slave of this SoC obeys. The core, for its part, must not make
  * `req.valid` depend on `req.ready` or on `resp` (T4-06).
  *
  * @param holdsRequest
  *   whether the core holds its request until the response (see above)
  * @param mutant
  *   a known bug for negative tests: `"drop-awvalid"` shows `AWVALID` only in the first cycle of a
  *   write, whether or not `AWREADY` was high
  */
class Axi4LiteMaster(holdsRequest: Boolean = false, mutant: Option[String] = None) extends Module {
  require(mutant.forall(Axi4LiteMaster.mutants.contains), s"unknown mutant $mutant")
  val io = IO(new Bundle {
    val core = Flipped(new riscv.MemPort)
    val axi  = new Axi4LiteIO
  })

  val busy     = RegInit(false.B)      // a transaction is outstanding: started, not yet answered
  val held     = Reg(new riscv.MemReq) // its request
  val is_write = held.wstrb.orR        // it is a write
  val ar_wait  = RegInit(false.B)      // ARVALID was high and ARREADY has not come yet
  val aw_wait  = RegInit(false.B)      // the same for AW
  val w_wait   = RegInit(false.B)      // the same for W
  val live     = !reset.asBool

  val answered = live && busy && Mux(is_write, io.axi.b.valid, io.axi.r.valid)
  val free     = if (holdsRequest) !busy else !busy || answered
  val start    = live && io.core.req.valid && free
  io.core.req.ready := (if (holdsRequest) answered else live && free)

  val starts_write = io.core.req.bits.wstrb.orR
  val start_read   = start && !starts_write
  val start_write  = start && starts_write
  when(start) {
    busy := true.B
    held := io.core.req.bits
  }.elsewhen(answered) {
    busy := false.B
  }
  if (holdsRequest) {
    when(busy) {
      assert(
        io.core.req.valid && io.core.req.bits.asUInt === held.asUInt,
        "Axi4LiteMaster(holdsRequest = true): the core changed or withdrew a request before its response"
      )
    }
  }

  // In the first cycle the payload comes straight from the core, afterwards from the copy.
  val request = Mux(start, io.core.req.bits, held)
  io.axi.ar.bits.addr := request.addr
  io.axi.aw.bits.addr := request.addr
  io.axi.w.bits.data  := request.wdata
  io.axi.w.bits.strb  := request.wstrb

  // [CA26: Exercise 5.1] The master: each VALID until its own READY, and the response to the core
  // Contract: `start_read` (`start_write`) is high in the one cycle a read (a write) starts. From
  // that cycle on, `ARVALID` (each of `AWVALID` and `WVALID`) is high in every cycle until the one
  // in which its own `READY` is high, and low otherwise; no `VALID` depends on any `READY` in the
  // same cycle. The slave may take AW before W, W before AW, or both together. All `VALID`s are
  // low while `live` is low (AMBA AXI4-Lite spec §A3.2.1 and §A3.3.1; bootcamp 3.2_interlude
  // (Decoupled); handout §T5.1).


  /*
  The CPU of T4 uses a simple memory interface (io.core):
    - The CPU sends a request: an address, plus the write data and wstrb.
    - A few cycles later it gets a response: the data read, plus whether there was an error.
  T5 connects the CPU to an AXI4-Lite bus. The memory, the UART and the VGA all hang on this bus.
  - The rules of AXI4-Lite are more complex than the CPU's interface: it has 5 channels, each with its own valid / ready.

  * The Axi4LiteMaster module = a translator
    The CPU (io.core) is on its left, the AXI bus (io.axi) on its right.
    It translates the CPU's request into the AXI format and sends it out, then translates the AXI response back into the CPU's format.
  */

  /*
  slave = a device that receives a request, does the work, then responds.
  - It never issues a request by itself; it only waits for a master to come to it.
  - Each slave owns a range of addresses. When the CPU accesses that range with lw / sw, it is talking to that slave.

  The 7 slaves of T5:
  0x0000_1000 boot ROM: the boot program. The CPU runs this first after power-on
  0x0200_0000 CLINT: the timer of T3 (mtime, timer interrupt)
  0x1000_0000 UART: prints characters, receives keyboard input
  0x1000_1000 SimCtrl: used only in simulation, e.g. to signal the end of the simulation
  0x2000_0000 VGA: the screen
  0x2010_0000 phone: a small screen and its input
  0x8000_0000 RAM: the memory, where both the program and the data are
  */

  /*
  AXI4-Lite: the "bus rules" between the CPU and the memory/peripherals. It has 5 channels:
  AR: sends "which address I want to read" // the AR channel -> i.e. AR carries the address to read
  R: sends back "the data read" // the data read goes on R: memory to master
  AW: sends "which address I want to write" // the AW channel -> i.e. AW carries the address to write
  W: sends "the data to write" // the data to write goes on W: master to memory
  B: after the write to memory is done, the memory tells the master "write done" on the B channel (it returns only this response code) // memory to master
  VALID: the sending side says "I have something for you here".
  READY: the receiving side says "I can take it now".
  One transfer succeeds when VALID and READY are both 1 in the same cycle, like fire in T4.
  */

  /*
  - start_read: 1 in the one cycle in which a read request starts, 0 in every other cycle
  - ar_wait:
    The read address is already being sent, but the memory has not taken it yet.
    Its initial value is 0.
    Since it is a register, ar_wait := ... in the template sets its value for the next cycle.
  - io.axi.ar.valid: this module tells the memory "there is a read address for you on the AR channel now".
    When it is 1, the memory can take the address from io.axi.ar.bits.addr
  - io.axi.ar.ready: the memory tells this module "I can take a read address this cycle".
    Only when valid and ready are both 1 in the same cycle has the address really reached the memory.
*/

  // ---- AR channel ----

  // (1) ar.valid: whether there is a read address on the AR channel to send to the memory now
  // live: not in reset (the reset signal of the whole circuit; while reset=1, every register returns to its initial value and the circuit cannot work normally yet)
  // In other words, live=1: not in reset, it can work normally; live=0: in reset
  //     Condition: not in reset, and either "a read just started" or "the address is still waiting for the memory to take it"
  io.axi.ar.valid := live && ( start_read || ar_wait )

  // (2) ar_wait: in the next cycle, whether the read address is still waiting for the memory to take it
  //     Set to 1: this cycle sent the address (ar.valid=1), but the memory did not take it (ar.ready=0)
  //     Set to 0: the memory took it this cycle (ar.ready=1)
  // The valid of each channel must stay 1 from the cycle in which the request starts until the cycle in which the other side has ready=1
  when ( io.axi.ar.valid && !io.axi.ar.ready ) {
    ar_wait := true.B
  }.elsewhen ( io.axi.ar.ready ) { // ready is the receiving side, i.e. the memory can take the address now
    ar_wait := false.B
  }

  // ---- AW channel ----

  io.axi.aw.valid := live && ( start_write || aw_wait )

  when ( io.axi.aw.valid && !io.axi.aw.ready ) {
    aw_wait := true.B
  }.elsewhen ( io.axi.aw.ready ) {
    aw_wait := false.B
  }

  // ---- W channel ----

  io.axi.w.valid := live && ( start_write || w_wait )

  when ( io.axi.w.valid && !io.axi.w.ready ) {
    w_wait := true.B
  }.elsewhen ( io.axi.w.ready ) {
    w_wait := false.B
  }


  if (mutant.contains("drop-awvalid")) when(!start_write)(io.axi.aw.valid := false.B)

  // ---- R channel ----
  // The memory is the side that sends, so the memory decides valid
  io.axi.r.ready := true.B // Always 1: whenever the memory sends something back, the master takes it on the spot

  // ---- B channel ----
  io.axi.b.ready := true.B

  // [CA26: Exercise 5.1] The master: each VALID until its own READY, and the response to the core
  // Contract: the core gets its response in the cycle the outstanding transaction's own response
  // channel is valid (`answered`). `error` tells the core that the access failed, for every
  // response code that means failure, on the channel that belongs to the transaction (AMBA
  // AXI4-Lite spec §A3.4.4, "Read and write response structure"; handout §T5.1).


  /*
  When the memory is done, it sends back a response code (2 bits) saying whether this access succeeded or failed.
  Which channel the response code comes back on depends on whether this is a read or a write:
  - Read: on the R channel, io.axi.r.bits.resp
  - Write: on the B channel, io.axi.b.bits.resp
  resp must select the response code of this access.
  */
  // resp: the response code of this access. A write takes the B channel's, a read takes the R channel's
  // 1 if the current access is a write, 0 if it is a read
  val resp = Mux( is_write, io.axi.b.bits.resp, io.axi.r.bits.resp )

  io.core.resp.valid      := answered
  io.core.resp.bits.rdata := io.axi.r.bits.data

  /*
  The CPU wants to know only one thing: did this access fail (1 = failed, 0 = succeeded).
  If it failed, the CPU turns it into an access fault exception (the trap learned in T3)

  - 0 = Axi4Lite.Resp.Okay: success
  - 2 = Axi4Lite.Resp.SlvErr: the memory or device received it, but reports an error
  - 3 = Axi4Lite.Resp.DecErr: there is no device at this address at all
  - 1 does not exist in AXI4-Lite
  */
  io.core.resp.bits.error := resp =/= Axi4Lite.Resp.Okay.U || resp === Axi4Lite.Resp.SlvErr.U || resp === Axi4Lite.Resp.DecErr.U
}

/** The names that [[Axi4LiteMaster]] knows. */
object Axi4LiteMaster {

  /** The mutants `Axi4LiteMaster` can be built with (negative tests only). */
  val mutants: Set[String] = Set("drop-awvalid")
}
