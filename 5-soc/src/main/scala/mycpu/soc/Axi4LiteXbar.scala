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
  用法：Mux1H(選擇的那一排 bit, 每個位置對應的值)
  意思：那一排 bit 裡只有一個是 1，Mux1H 就回傳那個位置對應的值。
  */

  // master 的讀取請求被收下：decoder 有空，而且
  //   位址沒有對應的 slave → decoder 自己馬上收
  //   位址有對應的 slave   → 那個 slave 收了
  io.master.ar.ready := ar_open && ( ar_none || Mux1H( ar_hit, io.slaves.map(_.ar.ready) ) ) // decoder 告訴 master「你這個 cycle 送來的讀取請求，我收下了」。

  /*
  CPU 執行 lw t0, 0(a0) 時，只會送出一個位址，例如 0x1000_0000。
  它不知道、也不管這個位址是 RAM 還是 UART。
  所以中間需要一塊硬體，看位址決定送給哪個裝置。這就是 decoder。
  計組裡叫做 address decoding：用位址的高位元判斷要選哪一顆晶片。
  */

  // io.master.r.valid：decoder 在 R 通道告訴 master「你那筆讀取的回應，這個 cycle 送到了」
  //   方向：decoder → master（R 是回應的通道，所以 valid 是 decoder 給的，不是 master 給的）
  //
  //   兩個條件都要成立：
  //   1. r_active = 1：有一筆讀取已經被收下，還在等回應
  //      （r_active 是 register，AR 被收下的下一個 cycle 才變 1，所以最早下一個 cycle 才回應）
  //   2. 看那筆讀取當初送去哪裡（用存起來的 r_none、r_sel，不是這個 cycle 的 ar_none、ar_hit）：
  //      - r_none = 1：位址沒有任何裝置，沒送給 slave → decoder 自己回應（DECERR），直接是 1
  //      - 否則：r_sel 記著當初送給哪個 slave → 要那個 slave 這個 cycle 送出 R（它的 r.valid = 1）
  //
  //   例子：lw 讀 0x1000_0000（UART）→ r_sel 的 UART 那個 bit = 1
  //         → 等到 UART 的 r.valid = 1 那個 cycle，io.master.r.valid 才是 1

  // r_sel: register，一排 bit，那筆讀取當初送給哪個 slave，那個 bit 就是 1
  io.master.r.valid := r_active && ( r_none || Mux1H( r_sel, io.slaves.map(_.r.valid) ) )

  // io.master.r.bits：R 通道的回應內容，data（資料）和 resp（回應碼）分開給
  //   r_none = 1：位址沒有任何裝置 → decoder 自己回：資料 0，回應碼 unmapped_resp（DECERR，位址沒有裝置要回的碼）
  //   否則：用 r_sel 挑出當初那個 slave，轉交它的資料和回應碼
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

  // io.master.aw.ready：decoder 告訴 master「你這個 cycle 送來的寫入位址，我收下了」
  //   decoder 有空（aw_open），而且
  //   位址沒有對應的 slave（aw_none）→ decoder 自己馬上收
  //   位址有對應的 slave → 用 aw_hit 挑出那個 slave，看它收了沒
  io.master.aw.ready := aw_open && ( aw_none || Mux1H( aw_hit, io.slaves.map(_.aw.ready) ) )

  // io.master.w.ready：decoder 告訴 master「你這個 cycle 送來的寫入資料，我收下了」
  //   W 沒有位址，要跟著同一筆寫入的 AW 走，所以多一個條件：要知道它去哪（w_known）
  //   有空（w_open）、知道去哪（w_known），而且
  //   沒有對應的 slave（w_lost）→ decoder 自己馬上收
  //   有對應的 slave → 用 w_hit 挑出那個 slave，看它收了沒
  io.master.w.ready := w_open && w_known && ( w_lost || Mux1H( w_hit, io.slaves.map(_.w.ready) ) )

  // io.master.b.valid：decoder 在 B 通道告訴 master「你那筆寫入的回應，這個 cycle 送到了」
  //   方向：decoder → master
  //   AW 和 W 都已經收下（b_due），而且
  //   當初沒送到任何 slave（w_none）→ decoder 自己回應，直接是 1
  //   當初送到某個 slave → 用 w_sel 挑出那個 slave，看它送出 B 了沒
  io.master.b.valid := b_due && ( w_none || Mux1H( w_sel, io.slaves.map(_.b.valid) ) )

  // io.master.b.bits.resp：B 通道的回應碼（B 只有 resp，寫入不回傳資料）
  //   當初沒送到任何 slave（w_none）→ decoder 自己回 unmapped_resp（DECERR）
  //   否則：用 w_sel 挑出當初那個 slave，轉交它的回應碼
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
  T4 的 CPU 有兩個記憶體埠，而且兩個可能在同一個 cycle 都要存取：
    一個抓指令
    一個做 load / store
  --> structural hazard: 如果整台電腦只有一個memory，一個port，同一cycle，IF和MEM都要用他
  有些記憶體或周邊一次只能接一個請求。
  所以當兩個port同一個 cycle 都要找同一個裝置時，需要有人決定先讓哪一個進去。5.2 寫的就是這個決定
  課本的兩種解法：
  1. 分開的指令記憶體和資料記憶體（I-mem、D-mem），各有各的埠，就不會撞。
  2. 只有一個port的話，讓 MEM 先，IF stall 一個 cycle。
  */

  /*
  T4 的 IF 和 MEM 各有一個記憶體埠，接到 T5 的兩個 Axi4LiteMaster：
    - I master：IF 的請求從這裡出去, CPU 的指令埠（fetch），負責抓指令
    - D master：MEM 的 load / store 從這裡出去, CPU 的資料埠（load/store）

  slave：請求要去的「記憶體或裝置」，例如 RAM、UART、VGA，會等master來找他。
    - RAM：有兩個埠，IF 和 MEM 各用一個 → 解法 1，不會撞。
    - ROM、UART 等：只有一個埠 → 可能撞 → 用解法 2。

  arbiter（仲裁器）：就是實作解法 2 的那塊硬體：
    - 放在只有一個埠的 slave 前面。
    - 撞到的時候，決定這個 cycle 讓誰用。

    - 程式裡：D 接在 io.high，I 接在 io.low
    - arbiter 左邊的兩個輸入埠的名字（L144-145）：
        io.high：優先權高的那一邊，接 D master，也就是撞到的時候讓high先，原因是MEM裡的指令比較老，需要先讓他完成
        io.low：優先權低的那一邊，接 I master
      接法在 L263-264：
        arbiter.io.high <> d_decoder.io.slaves(k)
        arbiter.io.low <> i_decoder.io.slaves(k)
    意思是：兩邊同時要的時候，D 先。
  */

  // (1) 這個 cycle AR 給誰
  //     情況 2（被鎖住 ar_kept=1）：給上次那一邊(上個cycle)
  //     情況 1（自由選 ar_kept=0）：high 有要求就給 high (ar_low = 0)，否則給 low (ar_low = 1)
  // io.high.ar.valid：MEM（high）這個 cycle 有讀取請求
  ar_low := Mux( ar_kept, ar_owner, !io.high.ar.valid )
  /*
  MEM 有要（io.high.ar.valid = 1）→ ar_low = 0 → 給 MEM
  MEM 沒要（io.high.ar.valid = 0）→ ar_low = 1 → 給 IF
  */

  // (2) 記住：這個 cycle slave 看到了 valid 但沒收 → 下個 cycle 要鎖住

  /*
  ar_kept（L150）：上一個 cycle，slave 有沒有「看到請求但沒收」
    - 1 = 有，這個 cycle 被鎖住；但不知道被鎖上的是誰，所以要看ar_owner去判斷
    - 0 = 沒有，這個 cycle 照一般情況決定 (自由選)
  ar_owner（L151）：它是一個 register，存的是「上一個 cycle 的 ar_low」，也就是上一個 cycle 讀取 port 給了誰
    - true = low（IF）
    - false = high（MEM）
  */
  ar_kept  := io.slave.ar.valid && !io.slave.ar.ready // valid：送的一方說「我這個 cycle 有東西要送」 // ready：收的一方說「我這個 cycle 可以收」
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
  w_free：這個 cycle，這個 slave 能不能開始一筆新的寫入（L186）
  - 1 = 可以開始新寫入 → 照 MEM 優先決定給誰：MEM 有寫入請求就給 MEM，沒有就給 IF
  - 0 = 上一筆寫入還沒做完（B 還沒回來）→ 沿用上一筆的 master（w_owner），不看 MEM 有沒有要

  w_free = 1 的兩種情況：
  - 沒有寫入在佔用這個 slave（!w_held）
  - 有寫入在佔用，但它的 B 這個 cycle 剛好回來，這筆寫入就在這個 cycle 結束（io.slave.b.fire）

  和除法器對照：w_held 是除法器 busy，w_free 是「這個 cycle 能不能開始新的除法」除法器沒在忙，或這個 cycle 剛好算完）

  w_owner：佔用中的那筆寫入是誰的（1 = IF，0 = MEM）
  io.high.aw.valid：MEM 這個 cycle 有沒有寫入請求
  */

  // w_low：這個 cycle 寫入 port 給誰（1 = IF/low，0 = MEM/high）
  //   可以自由選（w_free）：MEM 有要就給 MEM，否則給 IF
  //   被佔用：給佔用中的那一邊
  w_low := Mux( w_free, !io.high.aw.valid, w_owner )

  /*
  w_held：下一個 cycle，這個 slave 是否有一筆寫入還沒做完（L181）
  - 1 = 有：另一個 master 的寫入要等
  - 0 = 沒有：可以開始新的寫入

  分兩種情況決定：
  1. 這個 cycle w_free = 0（上一筆寫入的 B 還沒回來）
     → 下個 cycle 還沒做完：w_held = 1（true.B）
  2. 這個 cycle w_free = 1（這個 cycle 可以開始新的寫入，照 MEM 優先決定給誰）
     - aw_valid = 1：被選中的那個 master 有 AW 寫入請求 → 新的寫入從這個 cycle 開始
       → 下個 cycle w_held = 1
     - aw_valid = 0：被選中的那個 master 沒有寫入請求 → 沒有寫入開始
       → 下個 cycle w_held = 0
     所以這種情況 w_held = aw_valid
  */
  w_held := Mux( w_free, aw_valid, true.B )

  // w_owner：佔用的那筆寫入是誰的（記住這個 cycle 給了誰）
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
