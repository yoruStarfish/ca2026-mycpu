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
  The screen takes one pixel at a time
  The VGA cannot hand the whole picture to the screen at once; it can only send it pixel by pixel, in a fixed order:
  Line 0: left to right, a whole line
  Line 1: left to right
  ...
  After the last line -> back to line 0, start the next frame
  Each pixel sent is one tick (once every 2 CPU cycles).
  */

  /*
  Say the picture is 640 x 480; in the VGA standard
  a line takes the time of 800 pixels: the first 640 are visible (the pixel sent in such a slot really appears on the screen, h:0-639, v=0-479), the last 160 are not
  a frame takes the time of 525 lines: the first 480 lines are visible, the last 45 are not

  The invisible part at the end gives the screen time to get ready for the next line
  h = 0-799, v=0-524
  */
  // (1) Scan position: advance one pixel each tick
  //     h at the last slot of the line -> h back to 0, v to the next line (v at the last line -> v back to 0 too)
  //     otherwise -> h plus 1
  when ( tick ) {
    when ( h === (HTotal - 1).U ) { // 799
      h := 0.U
      // 524
      when ( v === (VTotal - 1).U ) { v := 0.U } .otherwise { v := v + 1.U }
    } .otherwise {
      h := h + 1.U
    }
  }

  // (2) Whether this slot is in the visible area
  //     h_active: h is within the 640 visible columns (0 to 639)
  //     v_active: v is within the 480 visible lines (0 to 479)
  h_active := h <= (HVisible-1).U
  v_active := v <= (VVisible-1).U

  /*
  Of the 800 slots of a line, the 160 left after the 640 visible ones are split into three parts, in time order:
  - front porch (16 slots, 640 to 655)
    - the short stretch after the visible pixels end and before the sync signal starts
  - sync (96 slots, 656 to 751)
    - sends the sync signal: hsync = 0
  - back porch (48 slots, 752 to 799)
    - the short stretch after the sync signal ends and before the visible pixels of the next line start
  - "back" = after sync
    - Why these two black parts exist

  Around the sync signal, the screen needs a little time to settle before it can start the next line correctly.
  These two parts are that buffer time for the screen; their lengths are fixed by the VGA standard.
  The vertical direction is the same: after the 480 lines come a front porch of 10 lines, a sync of 2 lines and a back porch of 33 lines.
  */
  // (3) Sync signals (active low: normally 1, 0 during sync) <--- note: the sync slots are 0
  //     hsync: 0 when h is in 656 to 751 (after visible + front porch, length HSync)
  //     vsync: 0 when v is in 490 to 491 (after visible + front porch, length VSync)
  hsync := !( h >= (HVisible.U + HFront.U) && h < (HVisible.U + HFront.U + HSync.U)) // tells the screen "this line is over, get ready for the next line"
  vsync := !( v >= (VVisible.U + VFront.U) && v < (VVisible.U + VFront.U + VSync.U)) // tells the screen "this frame is over, get ready to go back to the top"


  /*
  vblank: the 45 invisible lines below the picture (lines 480 to 524).
  vblank_start: 1 in the one cycle in which the scan leaves the last visible line (line 479) and enters vblank, 0 at all other times
  */

  /*
  Which step is "leaving line 479"
  - A line has 800 slots; the 160 invisible ones count as part of the line too.
  - So the last slot of line 479 is h = 799, not 639.
  - "Leaving line 479" = the step from (h, v) = (799, 479) to (0, 480).
  - This step happens in the cycle in which (h, v) = (799, 479) and tick = 1.
  */
  // (4) vblank_start: the one cycle in which the scan leaves the last visible line and enters vblank
  //     = at the last slot of line 479 (h = 799), and this cycle has a tick (really takes the step)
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
  1. The framebuffer is smaller than the screen
    The screen is 640 x 480, but the framebuffer has only 160 x 120 pixels (L31-34).
    One framebuffer pixel is drawn as a 4 x 4 block on the screen, so it scales up to exactly 640 x 480.
    Why: a full 640 x 480 picture is too large to fit in the memory.

  2. How the framebuffer is stored
    4 bits per pixel: not the color itself but an index from 0 to 15, looked up in the palette to get the real color.
    A word (32 bits) holds 8 pixels; the leftmost pixel is in the lowest 4 bits.
    A line of 160 pixels = 20 words.
    The rule is at L92-97: pixel (x, y) is in word 20 * y + x / 8, in slot x % 8 of that word (4 bits per slot).

  3. Reading the memory takes one more pipeline stage
    The word read is first stored in the register pixel_word and used only in the next pixel time.
    So the picture's color comes out one pixel time later than (h, v).
    The other signals sent to the screen (hsync, vsync, active, x, y) must be delayed by one pixel time too, so that they all describe the same pixel.
    Compare with the pipeline: all the information of an instruction (pc, rd, control signals) must travel down through the pipeline registers with it. If one signal skips a stage, it ends up with another instruction.
  */

  /*
  framebuffer:
        fx=0  fx=1  fx=2
  fy=0 │ A  │ B  │ C  │
  fy=1 │ D  │ E  │ F  │
   - A line has 160 pixels, and every 8 pixels fit in one word (32-bit), so a pixel has 4 bits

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

  // (1) Which framebuffer pixel the screen position (h, v) maps to
  //     one framebuffer pixel = a 4 x 4 block of the screen
  val fx   = h >> 2   // framebuffer x = h / 4
  val fy   = v >> 2   // framebuffer y = v / 4
  val fb_word = WordsPerLine.U * fy + (fx >> 3)    // word index = 20 * fy + fx / 8
  val lane = fx(2, 0)   // slot within the word = fx % 8 = the lowest 3 bits

  // (2) For each pixel sent (tick), read the word at this position of the front buffer, and store it for the next pixel time
  // In other words, really fetch that pixel from the framebuffer, in order to draw it
  //     pixel_word: the word read
  //     pixel_lane: the slot of this pixel within the word
  when ( tick ) {
    /*
    buffer_addr(which buffer, word index) (L152-153): computes the address in the framebuffer
    - First argument: which buffer (Bool, true = buffer 1)
    - Second argument: the word index

    front = a 1-bit register, which buffer the VGA is showing now
    - front = 0: the VGA shows buffer 0, the CPU draws in buffer 1
      - the CPU is writing buffer 1 with sw
      - the VGA is reading buffer 0 and sending it to the screen
    - front = 1: the VGA shows buffer 1, the CPU draws in buffer 0

    CPU --sw--> framebuffer --VGA keeps reading--> color + hsync/vsync --> screen
  (decides content)  (stores the picture)       (turns the picture into signals)
    */
    // For each pixel sent (tick = 1), read the word at this position of the framebuffer and store it in the register pixel_word
    pixel_word := framebuffer.read( buffer_addr( front, fb_word ) )
    // At the same time store "the slot of this pixel within the word" in pixel_lane, so that step 3 knows which 4 bits to take in the next pixel time.
    pixel_lane := lane
  }

  /*
  bit:  31..28 27..24 23..20 19..16 15..12 11..8  7..4   3..0
  lane:   7      6      5      4      3      2     1      0
  - slot lane is at bits 4*lane + 3 down to 4*lane
  - Example: lane = 1 -> bits 7 to 4
  */
  // (3) Take the 4 bits of that pixel (the palette index) from the stored word
  //     First shift right by 4 * pixel_lane bits, so the wanted slot reaches the lowest 4 bits, then take bits 3 to 0
  pixel_index := ( pixel_word >> (pixel_lane << 2) )( 3, 0 )

  // RegEnable(input, init_val, when to update the register to the input)
  /*
  The color goes through one more register (pixel_word), so it comes out one pixel time later than (h, v).
  If the other signals sent to the screen were not delayed with it, they would be one slot off from the color: active would describe the next slot while the color belongs to the previous one.
  */
  // (4) The other outputs also go through a tick register, one pixel time late like pixel_index (sending one pixel takes two cycles), so they describe the same slot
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
  1. When the CPU has drawn a new picture in the back buffer, it tells the VGA to "swap".
  2. The VGA cannot swap (show the other buffer) at once; it waits until vblank_start (written in 5.6), so that the next frame is the new picture in full from its first line.
  3. A long time may pass between "the CPU asks for a swap" and "the swap really happens", so a register must remember "a swap was asked for and has not happened yet": swap_pending
  */

  /*
  The meaning of each bit of CTRL
  - bit 0: enable
    0 = the screen is all black, 1 = show the picture
  - bit 1: swap
    write 1 = ask for a swap, write 0 = no change
  */

  /*
  The CPU writes 1 to the swap bit of CTRL
          │
          ▼
  swap_pending = 1 (remember: a swap is due, but has not happened yet)
          │
    ... waiting ... (the VGA is still showing the old buffer)
          │
  vblank_start = 1, and swap_pending = 1
          │
          ▼
  front flips (show the other buffer)
  swap_count plus 1 (counts the swaps)
  swap_pending = 0 (swapped, forget the request)
  */
  // (1) The CPU asks for a swap: a write to CTRL this cycle (ctrl_write), with the swap bit 1
  val swap_req = ctrl_write && (req.bits.wdata(CtrlSwap) === 1.U(1.W))

  // (2) At vblank_start, if a swap was asked for, really swap
  when ( vblank_start && swap_pending ) {
    front      := ~front   // show the other buffer
    swap_count := swap_count + 1.U   // one more swap
  }

  // (3) Updating swap_pending (the order matters: the clear is written first, the set to 1 after it)
  when ( vblank_start ) { swap_pending := false.B }   // swapped this cycle, clear it
  when ( swap_req )     { swap_pending := true.B }    // a new request, written after, so this line wins in the same cycle
}
