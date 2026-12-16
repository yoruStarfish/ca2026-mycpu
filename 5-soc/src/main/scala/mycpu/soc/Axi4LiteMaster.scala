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
  T4 的 CPU 用的是一個簡單的記憶體介面（io.core）：
    - CPU 送一個請求：位址，加上寫入資料和 wstrb。
    - 過幾個 cycle，收到一個回應：讀到的資料，加上有沒有錯誤。
  T5 要把 CPU 接到 AXI4-Lite 匯流排上。記憶體、UART、VGA 都掛在這條匯流排上。
  - AXI4-Lite 的規則比 CPU 的介面複雜：它有 5 條通道，每條都有自己的 valid / ready。

  * Axi4LiteMaster 這個模組 = 翻譯器
    左邊接 CPU（io.core），右邊接 AXI 匯流排（io.axi）。
    把 CPU 的請求翻成 AXI 的格式送出去，再把 AXI 的回應翻回 CPU 的格式。
  */

  /*
  slave = 接收請求、做事、再回應的裝置。
  - 它不會自己發請求，只會等 master 來找它。
  - 每個 slave 佔一段位址。CPU 用 lw / sw 存取那段位址，就是在找那個 slave。

  T5 的 7 個 slave:
  0x0000_1000 boot ROM：開機程式。CPU 一開機先跑這裡
  0x0200_0000 CLINT：T3 的計時器（mtime、timer interrupt）
  0x1000_0000 UART：印字、收鍵盤輸入
  0x1000_1000 SimCtrl：只在模擬時用，例如通知模擬結束
  0x2000_0000 VGA：畫面
  0x2010_0000 phone：一個小螢幕和它的輸入
  0x8000_0000 RAM：記憶體，程式和資料都在這裡
  */

  /*
  AXI4-Lite：CPU 和記憶體/周邊之間的「匯流排規則」。它有 5 條通道：
  AR：送「我要讀哪個位址」// AR 通道 -> 也就是AR負責送要讀的位址
  R：送回「讀到的資料」 // 要讀的資料走R: 記憶體 to master
  AW：送「我要寫哪個位址」 // AW 通道 -> 也就是AW負責送要寫的位址
  W：送「要寫的資料」 // 要寫的資料走W: master to 記憶體
  B：寫入記憶體做完之後，記憶體用B通道告訴master「寫完了」(只有回傳這個回應碼) // 記憶體 to master
  VALID：送的那一方說「我這裡有東西要給你」。
  READY：收的那一方說「我現在可以收」。
  一次傳送成功：VALID 和 READY 同一個 cycle 都是 1，跟 T4 的 fire 一樣。
  */

  /*
  - start_read: 一個讀取請求剛開始的那一個 cycle 是 1，其他 cycle 都是 0
  - ar_wait:
    讀取位址已經在送了，但記憶體還沒收。
    初始值是 0。
    因為它是 register，模板裡 ar_wait := ... 設定的是它下一個 cycle 的值。
  - io.axi.ar.valid: 這個模組告訴記憶體「AR 通道上現在有一個讀取位址要給你」。
    是 1 的時候，記憶體可以從 io.axi.ar.bits.addr 拿到位址
  - io.axi.ar.ready: 記憶體告訴這個模組「我這個 cycle 可以收讀取位址」。
    valid 和 ready 同一個 cycle 都是 1，位址才算真的送到記憶體。
*/

  // ---- AR 通道 ----

  // (1) ar.valid：AR 通道上現在有沒有讀取位址要送給記憶體
  // live 不在 reset(整個電路的重置訊號。reset=1 的期間，所有 register 都回到初始值，電路還不能正常工作)中
  // 換句話說，live=1不重置，可以正常工作；live=0正在重置
  //     條件：不在重置中，而且「讀取剛開始」或「位址還在等記憶體收」
  io.axi.ar.valid := live && ( start_read || ar_wait )

  // (2) ar_wait：下一個 cycle，讀取位址是否還在等記憶體收
  //     設成 1：這個 cycle 送了位址（ar.valid=1），但記憶體沒收（ar.ready=0）
  //     設成 0：這個 cycle 記憶體收了（ar.ready=1）
  // 每條通道的 valid，要從請求開始那個 cycle 一直維持 1，直到對方 ready=1 的那個 cycle
  when ( io.axi.ar.valid && !io.axi.ar.ready ) {
    ar_wait := true.B
  }.elsewhen ( io.axi.ar.ready ) { // ready代表收的那一方，也就是記憶體現在可以收位址
    ar_wait := false.B
  }

  // ---- AW 通道 ----

  io.axi.aw.valid := live && ( start_write || aw_wait )

  when ( io.axi.aw.valid && !io.axi.aw.ready ) {
    aw_wait := true.B
  }.elsewhen ( io.axi.aw.ready ) {
    aw_wait := false.B
  }

  // ---- W 通道 ----

  io.axi.w.valid := live && ( start_write || w_wait )

  when ( io.axi.w.valid && !io.axi.w.ready ) {
    w_wait := true.B
  }.elsewhen ( io.axi.w.ready ) {
    w_wait := false.B
  }


  if (mutant.contains("drop-awvalid")) when(!start_write)(io.axi.aw.valid := false.B)

  // ---- R 通道 ----
  // 由於送東西的是記憶體，所以valid是由記憶體決定
  io.axi.r.ready := true.B // 永遠是1，代表記憶體什麼時候送回來，master都當場收下

  // ---- B 通道 ----
  io.axi.b.ready := true.B

  // [CA26: Exercise 5.1] The master: each VALID until its own READY, and the response to the core
  // Contract: the core gets its response in the cycle the outstanding transaction's own response
  // channel is valid (`answered`). `error` tells the core that the access failed, for every
  // response code that means failure, on the channel that belongs to the transaction (AMBA
  // AXI4-Lite spec §A3.4.4, "Read and write response structure"; handout §T5.1).


  /*
  記憶體做完之後，會送回一個回應碼（2 個 bit），說明這次成功還是失敗。
  回應碼從哪條通道回來，要看這次是讀還是寫：
  - 讀：在 R 通道，io.axi.r.bits.resp
  - 寫：在 B 通道，io.axi.b.bits.resp
  resp 要選出這一次的回應碼。
  */
  // resp：這一次的回應碼。寫入拿 B 通道的，讀取拿 R 通道的
  // 目前這一筆是寫入就是1，讀取就是0
  val resp = Mux( is_write, io.axi.b.bits.resp, io.axi.r.bits.resp )

  io.core.resp.valid      := answered
  io.core.resp.bits.rdata := io.axi.r.bits.data

  /*
  CPU 只想知道一件事：這次存取失敗了沒（1 = 失敗，0 = 成功）。
  失敗的話，CPU 會把它變成 access fault 例外（T3 學過的 trap）

  - 0 = Axi4Lite.Resp.Okay：成功
  - 2 = Axi4Lite.Resp.SlvErr：記憶體或裝置收到了，但回報錯誤
  - 3 = Axi4Lite.Resp.DecErr：這個位址根本沒有裝置
  - 1 在 AXI4-Lite 裡不存在
  */
  io.core.resp.bits.error := resp =/= Axi4Lite.Resp.Okay.U || resp === Axi4Lite.Resp.SlvErr.U || resp === Axi4Lite.Resp.DecErr.U
}

/** The names that [[Axi4LiteMaster]] knows. */
object Axi4LiteMaster {

  /** The mutants `Axi4LiteMaster` can be built with (negative tests only). */
  val mutants: Set[String] = Set("drop-awvalid")
}
