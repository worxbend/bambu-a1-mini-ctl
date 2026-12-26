package io.worxbend.bambu.tui.state

import io.worxbend.tui.core.Size

/** How much room there is (30-tui section 6.7). Drawings are exchanged for smaller ones, never scaled. */
enum LayoutClass:
  case Wide, Compact, Tiny, TooSmall

object LayoutClass:
  def of(size: Size): LayoutClass =
    def fits(width: Int, height: Int): Boolean = size.width >= width && size.height >= height
    if fits(120, 36) then Wide
    // with the status line of a terminal multiplexer an 80x24 window has one row less
    else if fits(80, 23) then Compact
    else if fits(40, 10) then Tiny
    else TooSmall
