package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.PrinterModel

/** English texts of `hms` and `print_error` codes, from the file that `scripts/gen-hms.py` writes. */
object HmsTable:

  final private case class Texts(hms: Map[String, String], errors: Map[String, String])

  // about 450 kB of JSON: read when the first fault shows up, not at every start of the tool
  private lazy val data: (generic: Texts, a1Mini: Texts) =
    val root                          = ujson.read(Resources.text("hms/hms_en.json"))
    def texts(section: String): Texts =
      def codes(kind: String) = root(section)(kind).obj.view.mapValues(_.str).toMap
      Texts(codes("hms"), codes("error"))
    (texts("generic"), texts("A1MINI"))

  /** The text of an `hms` entry, by [[io.worxbend.bambu.core.model.HmsError.id]]. */
  def text(id: String, model: PrinterModel): Option[String] = find(_.hms, id, model)

  /** The text of a `print_error`, by [[io.worxbend.bambu.core.model.PrintError.id]]. */
  def errorText(id: String, model: PrinterModel): Option[String] = find(_.errors, id, model)

  /** The text for this model wins over the one most models share. */
  private def find(table: Texts => Map[String, String], id: String, model: PrinterModel): Option[String] =
    val code     = id.replace("_", "")
    val specific = if model == PrinterModel.A1Mini then table(data.a1Mini).get(code) else None
    specific.orElse(table(data.generic).get(code))
