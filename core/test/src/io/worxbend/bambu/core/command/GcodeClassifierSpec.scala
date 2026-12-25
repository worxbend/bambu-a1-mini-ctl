package io.worxbend.bambu.core.command

import io.worxbend.bambu.core.command.GcodeClass.*

import org.scalatest.funsuite.AnyFunSuite

final class GcodeClassifierSpec extends AnyFunSuite:

  private def classOf(line: String): GcodeClass = GcodeClassifier.classify(line).gcodeClass

  private val table: Vector[(GcodeClass, Vector[String])] = Vector(
    Fan       -> Vector("M106 P1 S128", "M106", "M107", "M107 P1", "M400", "M400 P200", "m106 p1 s0 ; off"),
    Thermal   -> Vector("M104 S220", "M104 T0 S220", "M109 S220", "M109 R90", "M140 S60", "M190 S60.5", "M0104 S1"),
    Extrusion -> Vector("G1 E5 F300", "G0 E-5", "G1 F300 E5", "M82", "M83", "M83 "),
    Filament  -> Vector("M620 R1", "M621", "M620 C0 "),
    Motion    -> Vector(
      "G0 X1",
      "G1 X1 Y2 Z3 F600",
      "G01 X1",
      "G1 F600",
      "G1 X1 E1",
      "G2 X1 Y1 I1 J0",
      "G3 I1 J1 E2",
      "G28",
      "G28 X",
      "G28 Z P0 T300",
      "G29",
      "G90",
      "G91 ",
      "G92 E0",
      "M17",
      "M18",
      "M84",
      "M211 X1 Y1 Z1",
      "\tG1\tX1",
    ),
    Unknown   -> Vector(
      "M900 K0.02",
      "G4 P10",
      "M1002",
      "M73 P50",
      "M104.1 S220",
      "G28.1",
      "G29.1 Z0.1",
      "M400 U1",
      "M106 P1 S1 T2",
      "G1 A5",
    ),
    Blocked   -> Vector("M112", "M500", "M501", "M502", "M997", "M999", "m0112", "M112.0", "M112.7", "M997 S1"),
    Invalid   -> Vector(
      "",
      "   ",
      "; comment",
      "T1",
      "X10",
      "N10 G28",
      "hello",
      "G",
      "G1X10",
      "G1 X10Y10",
      "G1 X1.2.3",
      "G1 X-",
      "G1 X1 X2",
      "G1 X1e5",
      "G1 (comment) X1",
      "M106 S0 G28",
      "M106 S0 M84",
      "M106 S0\nG28",
      "M106 S0\rG28",
      "M106 S0\u000bG28",
      "M106 S0\u0085G28",
      "M106 S0 ; \nG28",
      "M106\u0000",
      "M106 S\u0661",
      "M106 S",
      "M104",
      "M104 S",
      "M104 T0",
      "M104 S220 S400",
      "M104 S220 B400",
      "M140 I1",
      "M109 S220 R",
    ),
  )

  for (expected, lines) <- table do
    test(s"$expected"):
      for line <- lines do assert(classOf(line) == expected, s"'$line'")

  test("the classes are ordered from mild to bad"):
    assert(
      GcodeClass.values.toVector == Vector(Fan, Thermal, Extrusion, Filament, Motion, Unknown, Blocked, Invalid),
    )

  test("whatever is not harmless has a reason"):
    for (expected, lines) <- table; line <- lines do
      assert(GcodeClassifier.classify(line).reason.nonEmpty == Set(Unknown, Blocked, Invalid)(expected), line)

  test("targets are read from every spelling, also where the class alone would refuse"):
    def nozzle(line: String) = GcodeClassifier.classify(line).nozzleTargets
    def bed(line: String)    = GcodeClassifier.classify(line).bedTargets
    assert(nozzle("M104 S220") == Vector(220.0) && nozzle("m0109 s200 r250") == Vector(200.0, 250.0))
    assert(nozzle("M104.1 S400") == Vector(400.0))
    assert(bed("M140 S60") == Vector(60.0) && bed("M190 R-5") == Vector(-5.0))
    assert(nozzle("M140 S60").isEmpty && nozzle("M106 S255").isEmpty)
    assert(GcodeClassifier.classify("M106 P1 S300").fanPwm.contains(300.0))

  test("moves, extrusion and released motors"):
    def moves(line: String) = GcodeClassifier.classify(line).moves
    assert(moves("G1 X1 Z2 E3") == Set(Axis.X, Axis.Z) && moves("g0 y") == Set(Axis.Y))
    assert(moves("G2 I1 J1") == Set(Axis.X, Axis.Y))
    assert(moves("G28 X").isEmpty && moves("G92 X0").isEmpty && moves("M211 X1").isEmpty)
    assert(GcodeClassifier.classify("G1 X1 E1").extrudes && !GcodeClassifier.classify("G92 E0").extrudes)
    for line <- Vector("M84", "M18 X", "M84 S60", "m084", "M84.1") do
      assert(GcodeClassifier.classify(line).releasesMotors, line)

  test("words from the configuration are blocked in every spelling"):
    val extra = Set("M900", "M106", "G29.1")
    for line <- Vector("M900 K1", "m0900", "M106 S0", "G29.1", "M106.2") do
      assert(GcodeClassifier.classify(line, extra).gcodeClass == Blocked, line)
    assert(GcodeClassifier.classify("G29", extra).gcodeClass == Motion)
    assert(GcodeClassifier.normalise(" m0104.0 ").contains("M104") && GcodeClassifier.normalise("M104 S1").isEmpty)
