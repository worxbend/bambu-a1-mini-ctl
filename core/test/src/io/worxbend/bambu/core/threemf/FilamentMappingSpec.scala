package io.worxbend.bambu.core.threemf

import io.worxbend.bambu.core.command.CommandSamples
import io.worxbend.bambu.core.model.Ams
import io.worxbend.bambu.core.model.AmsKind
import io.worxbend.bambu.core.model.AmsUnit
import io.worxbend.bambu.core.model.Rgba
import io.worxbend.bambu.core.model.Tray
import io.worxbend.bambu.core.model.TrayRef

import org.scalatest.funsuite.AnyFunSuite

final class FilamentMappingSpec extends AnyFunSuite:

  private val orange = Rgba(0xff, 0x6a, 0x13, 0xff)
  private val red    = Rgba(0xf0, 0x20, 0x10, 0xff)
  private val blue   = Rgba(0x0a, 0x29, 0x89, 0xff)

  private val none = CommandSamples.state.ams

  private def tray(slot: Int, material: String, color: Rgba, profile: String = "GFL99"): Tray = Tray(
    TrayRef.Slot(0, slot),
    loaded = true,
    material = Some(material),
    brand = None,
    color = Some(color),
    extraColors = Vector.empty,
    filamentId = Some(profile),
    remainPercent = None,
    nozzleTempMin = None,
    nozzleTempMax = None,
    rfidTagged = false,
    pressureAdvanceK = None,
  )

  private def lite(trays: Tray*): Ams =
    none.copy(units = Vector(AmsUnit(0, AmsKind.Lite, None, None, None, trays.toVector)))

  private def wanted(id: Int, material: String, color: Rgba, profile: String = "GFA00"): FilamentUse =
    FilamentUse(id, Some(profile), Some(material), Some(color), None, None)

  private def plate(filaments: FilamentUse*): PlateInfo = PlateInfo(
    1,
    None,
    None,
    None,
    Vector.empty,
    None,
    None,
    None,
    None,
    None,
    filaments.toVector,
    Vector.empty,
    Vector.empty,
  )

  private def best(ams: Ams, filaments: FilamentUse*): Vector[Option[TrayRef]] =
    FilamentMapping.propose(plate(filaments*), ams).map(_.best.map(_.from))

  private def slot(number: Int): Option[TrayRef] = Some(TrayRef.Slot(0, number - 1))

  test("the profile counts more than the colour, the colour decides among equals"):
    assert(
      best(lite(tray(0, "PLA", orange), tray(1, "PLA", blue, "GFA00")), wanted(1, "PLA", orange)) == Vector(slot(2)),
    )
    assert(best(lite(tray(0, "PLA", blue), tray(1, "PLA", red)), wanted(1, "PLA", orange)) == Vector(slot(2)))

  test("other materials and empty slots are never proposed"):
    val empty = tray(1, "PLA", orange).copy(loaded = false)
    assert(best(lite(tray(0, "PETG", orange), empty), wanted(1, "PLA", orange)) == Vector(None))
    val odd   = tray(0, "PLA", orange).copy(material = None)
    assert(best(lite(odd), wanted(1, "PLA", orange)) == Vector(None))
    assert(best(lite(tray(0, "PLA", orange)), wanted(1, "PLA", orange).copy(material = None)) == Vector(None))

  test("a tie has candidates but no best one"):
    val Vector(tie) = FilamentMapping.propose(
      plate(wanted(1, "PLA", orange)),
      lite(tray(0, "PLA", red), tray(3, "PLA", red)),
    ): @unchecked
    assert(tie.best.isEmpty && tie.candidates.map(_.from).flatMap(Option(_)) == Vector(slot(1), slot(4)).flatten)

  test("one spool is not proposed for two filaments"):
    val spools = lite(tray(0, "PLA", orange), tray(1, "PETG", blue))
    assert(
      best(spools, wanted(1, "PLA", orange), wanted(2, "PLA", red), wanted(3, "PETG", blue)) ==
        Vector(None, None, slot(2)),
    )

  test("without an AMS only a single filament comes from the external spool"):
    val external = tray(0, "PLA", orange).copy(ref = TrayRef.External)
    assert(best(none, wanted(1, "PLA", orange)) == Vector(Some(TrayRef.External)))
    assert(best(none.copy(external = Some(external)), wanted(1, "PLA", orange)) == Vector(Some(TrayRef.External)))
    assert(best(none.copy(external = Some(external)), wanted(1, "PETG", orange)) == Vector(None))
    assert(best(none, wanted(1, "PLA", orange), wanted(2, "PLA", red)) == Vector(None, None))

  test("how well a spool fits"):
    def fit(filament: FilamentUse, tray: Tray) = FilamentSource(filament, tray.ref, Some(tray)).fit
    val pla                                    = wanted(1, "PLA", orange)
    assert(fit(pla, tray(0, "pla", orange.copy(a = 0), "GFA00")) == FilamentFit.Exact)
    assert(fit(pla, tray(0, "PLA", orange)) == FilamentFit.Color)
    assert(fit(pla, tray(0, "PLA", blue)) == FilamentFit.Material)
    assert(fit(pla, tray(0, "PETG", orange)) == FilamentFit.Mismatch)
    assert(FilamentSource(pla, TrayRef.External, None).fit == FilamentFit.Unknown)

  test("a choice names every filament of the plate, no other, and only spools that are there"):
    val spools                          = lite(tray(0, "PLA", orange), tray(1, "PETG", blue), tray(2, "PLA", red).copy(loaded = false))
    val two                             = plate(wanted(2, "PLA", orange), wanted(4, "PETG", blue))
    def choose(choice: (Int, TrayRef)*) = FilamentMapping.chosen(two, choice.toMap, Some(spools))
    val right                           = choose(2 -> TrayRef.Slot(0, 1), 4 -> TrayRef.External)
    assert(right.exists(mapping => mapping.wire == Vector(-1, 1, -1, 254) && mapping.useAms && !mapping.isGuessed))
    assert(right.exists(_.sources.map(_.fit) == Vector(FilamentFit.Mismatch, FilamentFit.Unknown)))
    val all                             = Vector(2 -> TrayRef.Slot(0, 0), 4 -> TrayRef.Slot(0, 1))
    assert(choose(all.take(1)*) == Left("filament 4 of plate 1 has no source"))
    assert(choose((all :+ (1 -> TrayRef.Slot(0, 0)))*) == Left("plate 1 does not use filament 1"))
    assert(choose(2 -> TrayRef.Slot(0, 2), 4 -> TrayRef.Slot(0, 1)) == Left("there is no filament in slot 3"))
    assert(choose(2 -> TrayRef.Slot(0, 3), 4 -> TrayRef.Slot(0, 1)) == Left("there is no filament in slot 4"))
    assert(FilamentMapping.chosen(plate(), Map.empty, Some(spools)).isLeft)
    val unasked                         = FilamentMapping.chosen(two, Map(2 -> TrayRef.Slot(0, 3), 4 -> TrayRef.External), None)
    assert(unasked.exists(_.sources.forall(_.fit == FilamentFit.Unknown)), "nobody has asked a printer")

  test("a mapping says which spool is of another material, and which one was changed since"):
    val before          = lite(tray(0, "PLA", orange), tray(1, "PETG", blue))
    val one             = plate(wanted(1, "PLA", orange))
    def from(slot: Int) = FilamentMapping.chosen(one, Map(1 -> TrayRef.Slot(0, slot)), Some(before)).toOption.get
    assert(from(0).mismatch.isEmpty)
    assert(from(1).mismatch.contains("filament 1 is PLA, but slot 2 holds PETG"))
    assert(from(0).changed(before).isEmpty)
    assert(from(0).changed(lite(tray(0, "PLA", orange), tray(1, "PLA", red))).isEmpty, "that is another slot")
    Seq(
      lite(tray(0, "PLA", blue)),
      lite(tray(0, "PETG", orange)),
      lite(tray(0, "PLA", orange).copy(loaded = false)),
      none,
    )
      .foreach: after =>
        assert(from(0).changed(after).contains("slot 1 no longer holds the same filament"), after)

  test("everything from the external spool goes without the AMS"):
    val mapping = FilamentMapping.external(plate(wanted(1, "PLA", orange), wanted(2, "PLA", red)), Some(none))
    assert(!mapping.useAms && mapping.wire == Vector(254, 254) && !mapping.isGuessed)
