// SPDX-License-Identifier: MIT
// MyCPU is freely redistributable under the MIT License. See the file
// "LICENSE" for information on usage and redistribution of this file.

package mycpu.soc

import chisel3._
import chisel3.util._
import mycpu.common.{MemMap, VgaIO}

/** The numbers of the VGA that the device, its specs and the test tops share. */
object Vga {

  /** The mutants `Vga` can be built with (negative tests only). */
  val mutants: Set[String] = Set("vga-no-id")

  /** VESA 640x480@60 Hz, in pixels: visible, front porch, sync pulse, back porch. */
  val HVisible = 640
  val HFront   = 16
  val HSync    = 96
  val HBack    = 48
  val HTotal   = HVisible + HFront + HSync + HBack // 800

  /** The same in lines. */
  val VVisible = 480
  val VFront   = 10
  val VSync    = 2
  val VBack    = 33
  val VTotal   = VVisible + VFront + VSync + VBack // 525

  /** The framebuffer: 160 x 120 pixels of 4 bits, each shown as a 4 x 4 block. */
  val Scale          = 4
  val FbWidth        = HVisible / Scale        // 160
  val FbHeight       = VVisible / Scale        // 120
  val PixelsPerWord  = 8
  val WordsPerLine   = FbWidth / PixelsPerWord // 20
  val WordsPerBuffer = WordsPerLine * FbHeight // 2,400 words = 9,600 bytes
  val PaletteEntries = 16

  /** The value of the `ID` register: "VGA" and the version of this register map. */
  val Id: Long = 0x56474101L

  /** `STATUS` and `CTRL` bits. */
  val StatusVblank      = 0
  val StatusFront       = 1
  val StatusSwapPending = 2
  val CtrlEnable        = 0
  val CtrlSwap          = 1
}

/** The VGA of the SoC (64 KiB at `MemMap.vgaBase`), on the bootcamp's
  * `MemPort`. Like [[mycpu.common.SimCtrl]] it answers every request in the same cycle and never
  * reports an error, and a write takes effect only with all four byte strobes set; a write with
  * any other nonzero strobe is answered and does nothing.
  *
  * '''Display.''' 640 x 480 at 60 Hz with the VESA timing: 640 visible pixels, 16 front porch, 96
  * sync, 48 back porch (800 per line), and 480 visible lines, 10 front porch, 2 sync, 33 back
  * porch (525 per frame); both syncs negative. The picture is a framebuffer of 160 x 120 pixels,
  * each shown as a block of 4 x 4 screen pixels. A framebuffer pixel is 4 bits, an index into a
  * palette of 16 colors of 24 bits (`0xRRGGBB`; a board with a 12-bit DAC takes the high 4 bits
  * of each channel). There are two buffers. The ''front'' buffer is shown, and software draws
  * into the other one and then asks for a swap.
  *
  * '''Pixel clock.''' There is one clock domain. The pixel clock is a clock enable, high in one
  * cycle of every `pixelDiv` (2 by default: half the CPU clock), so a frame takes
  * 800 x 525 x `pixelDiv` cycles and is the same in every run. An asynchronous FIFO between two
  * clock domains is needed only for a board with a separate pixel clock.
  *
  * '''Register map''' (offsets from `MemMap.vgaBase`, also in `MemMap.Vga` and in
  * `software/runtime/include/mmio.h`; address bits [15:2] are decoded and bits [1:0] ignored):
  *
  * {{{
  *   0x0000  ID       RO  0x56474101 ("VGA", version 1)
  *   0x0004  STATUS   RO  bit 0 vblank: the scan is in lines 480..524
  *                        bit 1 front: the buffer that is shown (0 or 1)
  *                        bit 2 swap_pending: a swap was asked for and has not happened yet
  *   0x0008  CTRL     RW  bit 0 enable (reset 0): 0 shows black; the syncs run all the same
  *                        bit 1 swap: writing 1 asks for a buffer swap, writing 0 changes
  *                              nothing; reads as swap_pending
  *   0x000c  FRAME    RO  the number of frames whose visible part has been scanned out since
  *                        reset (it counts where vblank begins); 32 bits, wraps
  *   0x0010  SWAPS    RO  the number of swaps that have taken effect since reset; 32 bits, wraps
  *   0x0040  PALETTE[0..15]  RW  one word per color, bits [23:0] = 0xRRGGBB (reset 0);
  *                        bits [31:24] read 0
  *   0x4000  BUFFER0  WO  2,400 words (9,600 bytes), up to 0x657f
  *   0x8000  BUFFER1  WO  2,400 words (9,600 bytes), up to 0xa57f
  * }}}
  *
  * Every other offset, the two buffers included, reads 0, and a write to another offset or to a
  * read-only register is ignored.
  *
  * '''Pixel packing.''' Pixel (x, y) of a buffer, 0 <= x < 160 from the left and 0 <= y < 120
  * from the top, is in word `20 * y + x / 8` of that buffer, in bits `[4 * (x % 8) + 3 :
  * 4 * (x % 8)]`: the leftmost of the 8 pixels of a word is in its lowest 4 bits. As bytes in
  * little-endian order that is byte `80 * y + x / 2`, an even x in the low half of the byte. The
  * buffers are write-only, and only as whole words, so the memory needs one write port (the bus)
  * and one read port (the scan); software that wants to change single pixels keeps its own copy.
  * The memory is a `Mem`, read combinationally and registered at once (`pixel_word`), as in
  * [[Axi4LiteRam]] with `syncRead = false`: on an FPGA that is distributed RAM or flip-flops, not
  * a block RAM, whose synchronous read port would need the address one cycle earlier.
  *
  * '''Swap.''' A swap that was asked for takes effect where vblank begins (after the last
  * visible line), never while a picture is being scanned out: `front` flips, `SWAPS` counts, and
  * `swap_pending` falls. One request is remembered, not a count of them. A request made in the
  * very cycle in which vblank begins stays pending until the next vblank. The frame that follows
  * a swap shows the new front buffer from its first pixel to its last, provided software leaves
  * the front buffer and the palette alone during the frame. A pixel reads its buffer word one
  * pixel period before it is shown; a write to that word in that cycle is not seen by it.
  *
  * '''Outputs.''' See [[mycpu.common.VgaIO]]. Every video field has the same delay, one pixel
  * period, from the scan counters to the pins, so `active`, `x`, `y` and the syncs describe the
  * pixel that `rgb` shows.
  *
  * @param pixelDiv
  *   clock cycles per pixel, at least 1.
  * @param pixelShift
  *   for negative tests only: the picture is this many pixel periods late against the syncs,
  *   `active`, `x` and `y` (the pipeline misalignment that the golden-frame check must catch,
  *   T5-07). 0 in every real build.
  * @param mutant
  *   a known bug, for negative tests only ([[Vga.mutants]]): `vga-no-id` reads 0 from the ID
  *   register. `None` in every real build.
  */
class Vga(pixelDiv: Int = 2, pixelShift: Int = 0, mutant: Option[String] = None) extends Module {
  require(pixelDiv >= 1, "a pixel takes at least one clock cycle")
  require(pixelShift >= 0, "the picture can only be late")
  require(mutant.forall(Vga.mutants.contains), s"unknown mutant $mutant")
  import Vga._

  val io = IO(new Bundle {
    val port  = Flipped(new riscv.MemPort)
    val video = Output(new VgaIO)
  })

  // The pixel clock enable: the last cycle of each pixel period.
  val tick = if (pixelDiv == 1) true.B else Counter(true.B, pixelDiv)._2

  // Registers that software sees.
  val enable       = RegInit(false.B)
  val swap_pending = RegInit(false.B)
  val front        = RegInit(false.B)
  val frame_count  = RegInit(0.U(32.W))
  val swap_count   = RegInit(0.U(32.W))
  val palette      = RegInit(VecInit(Seq.fill(PaletteEntries)(0.U(24.W))))

  // Both buffers in one memory of 2 x `BufferSpan` words, each in a span of its own, of which it
  // uses the first 2,400: an address is the buffer number followed by the word number. The scan
  // also reads during blanking, at word numbers up to 20 * 131 + 24, which the span covers; those
  // words are never shown.
  val BufferSpan                                  = 4096
  val framebuffer                                 = Mem(2 * BufferSpan, UInt(32.W))
  def buffer_addr(second: Bool, word: UInt): UInt =
    second ## word.pad(log2Ceil(BufferSpan))(log2Ceil(BufferSpan) - 1, 0)

  // The scan position, which steps once per pixel: `h` along the line and `v` down the frame,
  // both from 0, with the visible pixels first.
  val h = RegInit(0.U(log2Ceil(HTotal).W))
  val v = RegInit(0.U(log2Ceil(VTotal).W))

  // What the timing block says about the pixel at (`h`, `v`), before any pipeline delay.
  val h_active     = WireDefault(false.B)
  val v_active     = WireDefault(false.B)
  val hsync        = WireDefault(true.B)  // negative: low during the pulse
  val vsync        = WireDefault(true.B)
  val vblank_start = WireDefault(false.B) // the one cycle in which the scan leaves the last visible line

  // In every cycle with `tick` the scan position advances by one pixel: `h` runs through a whole
  // line, then `v` advances, and after the last line both start again at 0. The numbers are those
  // of `object Vga`.
  // [CA26: Exercise 5.6] Video timing: scan counters, visible area and sync pulses
  // Contract: `h` and `v` count as described above. `h_active` and `v_active` say whether
  // (`h`, `v`) is in the visible columns and lines. `hsync` and `vsync` are low exactly during
  // their pulses, each after the front porch of its direction; `vsync` changes only where a line
  // begins. `vblank_start` is high in the one cycle, a `tick` cycle, whose step takes the scan
  // out of the last pixel of the last visible line (VESA 640x480@60 timing; bootcamp 2.4 for
  // counters and widths; handout §T5.6).
  /*
  螢幕一次只收一個像素
  VGA 不能一次把整張圖丟給螢幕，只能一個像素一個像素，照固定順序送：
  第 0 行：由左到右，送完一整行
  第 1 行：由左到右
  ……
  最後一行送完 → 回到第 0 行，開始下一張畫面
  每送一個像素，就是一次 tick（每 2 個 CPU cycle 一次）。
  */

  /*
  假設畫面是 640 x 480，VGA規格中
  一行要花 800 個像素的時間：前 640 個看得到(這一格送出的像素，真的會顯示在螢幕上，h:0-639, v=0-479)，後 160 個看不到
  一張畫面要花 525 行的時間：前 480 行看得到，後 45 行看不到

  後面看不到是為了讓螢幕準備換到下一行用
  h = 0-799, v=0-524
  */
  // (1) 掃描位置：每個 tick 前進一個像素
  //     h 到這一行最後一個 → h 歸零，v 換下一行（v 到最後一行 → v 也歸零）
  //     否則 → h 加 1
  when ( tick ) {
    when ( h === (HTotal - 1).U ) { // 799
      h := 0.U
      // 524
      when ( v === (VTotal - 1).U ) { v := 0.U } .otherwise { v := v + 1.U }
    } .otherwise {
      h := h + 1.U
    }
  }

  // (2) 這一格在不在看得到的區域
  //     h_active：h 在看得到的 640 欄裡（0～639）
  //     v_active：v 在看得到的 480 行裡（0～479）
  h_active := h <= (HVisible-1).U
  v_active := v <= (VVisible-1).U

  /*
  一行的 800 格，看得到的 640 格之後，剩下的 160 格分成三段，依照時間順序：
  - front porch（16 格，640～655）
    - 看得到的像素剛送完、同步訊號還沒開始的那一小段
  - sync（96 格，656～751）
    - 送同步訊號：hsync = 0
  - back porch（48 格，752～799）
    - 同步訊號結束、下一行看得到的像素還沒開始的那一小段
  - 「back」= 在 sync 後面
    - 為什麼要有這兩段黑色

  螢幕收到同步訊號前後，需要一點時間穩定下來，才能正確地開始下一行。
  這兩段就是留給螢幕的緩衝時間，長度是 VGA 規格定好的。
  上下方向一樣：480 行之後，依序是 front porch 10 行、sync 2 行、back porch 33 行。
  */
  // (3) 同步訊號（負邏輯：平常 1，sync 期間 0） <--- 注意 同步的那幾格是0
  //     hsync：h 在 656～751（看得到 + front porch 之後，長度 HSync）時是 0
  //     vsync：v 在 490～491（看得到 + front porch 之後，長度 VSync）時是 0
  hsync := !( h >= (HVisible.U + HFront.U) && h < (HVisible.U + HFront.U + HSync.U)) // 告訴螢幕「這一行結束了，準備換下一行」
  vsync := !( v >= (VVisible.U + VFront.U) && v < (VVisible.U + VFront.U + VSync.U)) // 告訴螢幕「這張畫面結束了，準備回到最上面」


  /*
  vblank：畫面下方看不到的那 45 行（第 480～524 行）。
  vblank_start：掃描剛離開最後一個看得到的行（第 479 行），進入 vblank 的那一個 cycle 是 1，其他時候都是 0
  */

  /*
  「離開第 479 行」是哪一步
  - 一行包含 800 格，看不到的 160 格也算在這一行裡。
  - 所以第 479 行的最後一格是 h = 799，不是 639。
  - 「離開第 479 行」= 從 (h, v) = (799, 479) 走到 (0, 480) 的那一步。
  - 這一步發生在 (799, 479) 而且 tick = 1 的那個 cycle。
  */
  // (4) vblank_start：掃描剛離開最後一個看得到的行，進入 vblank 的那一個 cycle
  //     = 在第 479 行的最後一格（h = 799），而且這個 cycle 有 tick（真的往下一步走）
  vblank_start := tick && h === (HTotal-1).U && v === (VVisible-1).U


  // The picture's pipeline stage. The framebuffer memory is read once per pixel, in the cycle
  // with `tick`, for the pixel at (`h`, `v`), and the word read is registered in `pixel_word`
  // together with the place of the pixel in that word, `pixel_lane` (0 for bits [3:0]). So the
  // picture reaches the outputs one pixel period after the scan counters. `pixel_index` is the
  // palette index of the pixel that the video outputs show in this cycle.
  val pixel_word  = Reg(UInt(32.W))
  val pixel_lane  = Reg(UInt(log2Ceil(PixelsPerWord).W))
  val pixel_index = WireDefault(0.U(4.W))

  // [CA26: Exercise 5.7] Pixel fetch: framebuffer address, x4 scaling and pipeline alignment
  // Contract: at each `tick`, `pixel_word` and `pixel_lane` load the word of the front buffer,
  // and the place in it, of the framebuffer pixel under screen position (`h`, `v`): a
  // framebuffer pixel covers 4 x 4 screen pixels ("Pixel packing" above). `pixel_index` is that
  // pixel's 4 bits. `io.video.hsync`, `vsync`, `active`, `x` and `y` describe the same pixel as
  // `pixel_index`: every output has the picture's pipeline depth, in every line, the first and
  // the last column included (bootcamp 2.4 for registers with an enable; handout §T5.7).

  /*
  1. framebuffer 比螢幕小
    螢幕是 640 × 480，但 framebuffer 只有 160 × 120 個像素（L31-34）。
    framebuffer 的一個像素，在螢幕上畫成 4 × 4 的一塊，所以剛好放大成 640 × 480。
    為什麼這樣做：完整 640 × 480 的圖太大，記憶體放不下。

  2. framebuffer 怎麼存
    每個像素 4 bit：不是直接存顏色，而是一個 0～15 的編號，再去調色盤（palette）查出真正的顏色。
    一個 word（32 bit）裝 8 個像素，最左邊的像素放在最低的 4 bit。
    一行 160 個像素 = 20 個 word。
    規則在 L92-97：像素 (x, y) 在第 20 * y + x / 8 個 word，在那個 word 的第 x % 8 格（每格 4 bit）。

  3. 讀記憶體要多一級 pipeline
    讀出來的 word 先存進 register pixel_word，下一個像素時間才拿去用。
    所以畫面顏色會比 (h, v) 晚一個像素時間才出來。
    送給螢幕的其他訊號（hsync、vsync、active、x、y）也要一起晚一個像素時間，大家才描述同一個像素。
    對照 pipeline：一條指令的所有資訊（pc、rd、控制訊號），都要跟著它一起經過 pipeline register 往下走。如果某個訊號少走一級，就會跟到別條指令。
  */

  /*
  framebuffer:
        fx=0  fx=1  fx=2
  fy=0 │ A  │ B  │ C  │
  fy=1 │ D  │ E  │ F  │
   - 一行有160個像素，每8個像素裝進一個word(32-bit)，所以一個像素有4-bit

  screen:
        h=0 1 2 3   4 5 6 7   8 9 10 11
  v=0   │ A A A A │ B B B B │ C C C C │
  v=1   │ A A A A │ B B B B │ C C C C │
  v=2   │ A A A A │ B B B B │ C C C C │
  v=3   │ A A A A │ B B B B │ C C C C │
        ├─────────┼─────────┼─────────┤
  v=4   │ D D D D │ E E E E │ F F F F │
  v=5   │ D D D D │ E E E E │ F F F F │
  v=6   │ D D D D │ E E E E │ F F F F │
  v=7   │ D D D D │ E E E E │ F F F F │
  */

  // (1) 螢幕位置 (h, v) 對應 framebuffer 的哪個像素
  //     framebuffer 一個像素 = 螢幕 4 x 4 一塊
  val fx   = h >> 2   // framebuffer 的 x = h / 4
  val fy   = v >> 2   // framebuffer 的 y = v / 4
  val fb_word = WordsPerLine.U * fy + (fx >> 3)    // 第幾個 word = 20 * fy + fx / 8
  val lane = fx(2, 0)   // word 裡的第幾格 = fx % 8 = 取最低3 bit

  // (2) 每送一個像素（tick），讀 front buffer 裡這個位置的 word，存起來給下一個像素時間用
  // 也就是說真的去framebuffer裡面拿那個像素，目的是拿出來畫
  //     pixel_word：讀出的 word
  //     pixel_lane：這個像素在 word 裡的第幾格
  when ( tick ) {
    /*
    buffer_addr(第幾個 buffer, word 編號)（L152-153）：算出 framebuffer 裡的位址
    - 第一個參數：要哪個 buffer（Bool，true = buffer 1）
    - 第二個參數：第幾個 word

    front = 1-bit register, 現在 VGA 在顯示哪一張
    - front = 0：VGA 顯示 buffer 0，CPU 畫在 buffer 1
      - CPU 正在用 sw 寫 buffer 1
      - VGA 正在讀 buffer 0 送去螢幕
    - front = 1：VGA 顯示 buffer 1，CPU 畫在 buffer 0

    CPU ──sw──▶ framebuffer ──VGA 一直讀──▶ 顏色 + hsync/vsync ──▶ 螢幕
  （決定內容）    （存圖）          （把圖變成訊號）
    */
    // 每送一個像素（tick = 1），就去 framebuffer 讀這個位置的 word，存進 register pixel_word
    pixel_word := framebuffer.read( buffer_addr( front, fb_word ) )
    // 同時把「這個像素在 word 裡的第幾格」存進 pixel_lane，下一個像素時間第 3 步才知道要取哪 4 bit。
    pixel_lane := lane
  }

  /*
  bit:  31..28 27..24 23..20 19..16 15..12 11..8  7..4   3..0
  lane:   7      6      5      4      3      2     1      0
  - 第 lane 格在 bit 4*lane + 3 到 4*lane
  - 例子：lane = 1 → bit 7～4
  */
  // (3) 從存起來的 word 取出那個像素的 4 bit（調色盤編號）
  //     先右移 4 * pixel_lane 個 bit，要的那格就到了最低 4 bit，再取 bit 3～0
  pixel_index := ( pixel_word >> (pixel_lane << 2) )( 3, 0 )

  // RegEnable(input, init_val, when to update the register to the input)
  /*
  顏色要多經過一級 register（pixel_word），所以比 (h, v) 晚一個像素時間才出來。
  送給螢幕的其他訊號如果沒有一起晚，就會和顏色差一格：active 說的是下一格，顏色卻是上一格的。
  */
  // (4) 其他輸出也經過一個 tick register，和 pixel_index 一樣晚一個像素時間(送一個像速要花兩個cycle)，描述同一格
  io.video.hsync  := RegEnable( hsync, true.B, tick )
  io.video.vsync  := RegEnable( vsync, true.B, tick )
  io.video.active := RegEnable( h_active && v_active, false.B, tick )
  io.video.x      := RegEnable( h, 0.U(10.W), tick )
  io.video.y      := RegEnable( v, 0.U(10.W), tick )


  // The negative-test knob: the picture alone goes through `pixelShift` more registers.
  val shown_index = (0 until pixelShift).foldLeft(pixel_index)((index, _) => RegEnable(index, 0.U, tick))
  io.video.tick  := tick
  io.video.rgb   := Mux(io.video.active && enable, palette(shown_index), 0.U)
  io.video.swaps := swap_count

  // The bus: registers in the first quarter of the window, then the two buffers.
  val req      = io.port.req
  val write    = req.valid && req.bits.wstrb === "b1111".U
  val region   = req.bits.addr(15, 14)
  val offset   = req.bits.addr(13, 2) ## 0.U(2.W)
  val word     = req.bits.addr(13, 2)
  val in_regs  = region === 0.U
  val in_table = in_regs && offset >= MemMap.Vga.Palette.U && offset < (MemMap.Vga.Palette + 4 * PaletteEntries).U
  val entry    = req.bits.addr(5, 2)
  val status   = swap_pending ## front ## !v_active
  val ctrl     = swap_pending ## enable

  req.ready               := true.B
  io.port.resp.valid      := req.valid
  io.port.resp.bits.error := false.B
  io.port.resp.bits.rdata := 0.U
  when(in_regs) {
    io.port.resp.bits.rdata := MuxLookup(offset, 0.U)(
      Seq(
        MemMap.Vga.Id.U     -> (if (mutant.contains("vga-no-id")) 0.U(32.W) else Id.U(32.W)),
        MemMap.Vga.Status.U -> status,
        MemMap.Vga.Ctrl.U   -> ctrl,
        MemMap.Vga.Frame.U  -> frame_count,
        MemMap.Vga.Swaps.U  -> swap_count
      )
    )
    when(in_table) { io.port.resp.bits.rdata := palette(entry) }
  }

  val ctrl_write = write && in_regs && offset === MemMap.Vga.Ctrl.U
  when(ctrl_write) { enable := req.bits.wdata(CtrlEnable) }
  when(write && in_table) { palette(entry) := req.bits.wdata(23, 0) }
  when(write && (region === 1.U || region === 2.U) && word < WordsPerBuffer.U) {
    framebuffer.write(buffer_addr(region === 2.U, word), req.bits.wdata)
  }

  when(vblank_start) { frame_count := frame_count + 1.U }
  // [CA26: Exercise 5.8] Buffer swap at vblank
  // Contract: a write of 1 to `CTRL.swap` is remembered in `swap_pending`. A remembered request
  // takes effect in the cycle with `vblank_start` and at no other time: the other buffer becomes
  // the front buffer, `swap_count` counts it, and the request is forgotten. A request written in
  // that same cycle is not lost: it is still pending afterwards (handout §T5.8).

  /*
  1. CPU 在後面那張 buffer 畫完新圖後，要告訴 VGA「換」。
  2. VGA 不能馬上換(另外一張顯示)，要等到 vblank_start（5.6 寫的）才換，這樣下一張畫面從第一行開始就整張是新圖。
  3. 從「CPU 要求換」到「真的換」中間可能隔很久，所以要有一個 register 記住「有人要求換，還沒換」，就是 swap_pending
  */

  /*
  CTRL 裡面每個 bit 的意思
  - bit 0：enable
    0 = 螢幕全黑，1 = 顯示圖
  - bit 1：swap
    寫 1 = 要求換圖，寫 0 = 不改變
  */

  /*
  CPU 寫 CTRL 的 swap bit = 1
          │
          ▼
  swap_pending = 1（記住：要換，but還沒換）
          │
    ……等……（VGA 還在顯示舊的那張）
          │
  vblank_start = 1，而且 swap_pending = 1
          │
          ▼
  front 反過來（換另一張顯示）
  swap_count 加 1（記錄換了幾次）
  swap_pending = 0（換完了，忘掉這個要求）
  */
  // (1) CPU 要求換：這個 cycle 寫 CTRL (ctrl_write)，而且寫的 swap bit 是 1
  val swap_req = ctrl_write && (req.bits.wdata(CtrlSwap) === 1.U(1.W))

  // (2) vblank_start 時，如果有人要求換，就真的換
  when ( vblank_start && swap_pending ) {
    front      := ~front   // 換成另一張
    swap_count := swap_count + 1.U   // 換的次數加 1
  }

  // (3) swap_pending 的更新（順序很重要：清掉寫在前面，設成 1 寫在後面）
  when ( vblank_start ) { swap_pending := false.B }   // 這個 cycle 換過了，清掉
  when ( swap_req )     { swap_pending := true.B }    // 新的要求，寫在後面，同一個 cycle 時這行贏
}
