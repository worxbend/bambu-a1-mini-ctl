package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.Temperatures

/**
 * The two heaters of an A1 mini.
 *
 * @param most
 *   the end of its scale; what may be set only `core` knows
 */
enum HeaterId(val label: String, val most: Int):
  case Nozzle extends HeaterId("nozzle", 300)
  case Bed    extends HeaterId("bed", 80)

  def to(celsius: Int): Action = this match
    case Nozzle => Action.SetNozzle(celsius)
    case Bed    => Action.SetBed(celsius)

extension (temperatures: Temperatures)
  def of(id: HeaterId): Heater = id match
    case HeaterId.Nozzle => temperatures.nozzle
    case HeaterId.Bed    => temperatures.bed
