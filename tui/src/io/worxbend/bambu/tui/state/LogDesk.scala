package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.log.LogExport
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.uikit.LogRingSource
import io.worxbend.tui.dsl.Notifications
import io.worxbend.tui.widgets.ScrollViewState
import io.worxbend.tui.widgets.TextInputState

import java.nio.file.Path
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * The part of [[Update]] that is about the log. Render thread only.
 *
 * @param home
 *   where it is saved
 * @param isSimulated
 *   whether the printer lives in a time of its own, which the log of the tool knows nothing of
 */
final private[state] class LogDesk(
    ui: UiState,
    source: LogRingSource,
    clock: Clock,
    zone: ZoneId,
    isSimulated: Boolean,
    effects: Effects,
    toasts: Notifications,
    home: Path,
    front: Front,
):
  import LogDesk.*

  private val seen = AtomicLong(0)

  def apply(wish: LogWish): Unit = wish match
    case LogWish.Move(step) => ui.log.update(_.moved(step, rows))
    case LogWish.Read       => chosen.foreach(row => front.open(Overlay.ReadEntry(row, ScrollViewState())))
    case LogWish.NextFilter => ui.log
        .update(view => view.copy(filter = LogFilter.values.apply((view.filter.ordinal + 1) % LogFilter.values.length)))
    case LogWish.Find       => front.open(Overlay.Find(TextInputState(ui.log.peek.find)))
    case LogWish.Export     => save()

  private def rows: Vector[LogRow] = ui.log.peek.rows(LogView.merged(ui.events.peek, ui.commands.peek, ui.tool.peek))

  private def chosen: Option[LogRow] = rows.lift(ui.log.peek.index(rows))

  /** What the tool has said of itself meanwhile. */
  def catchUp(): Unit =
    val content = source.content()
    val missing = (content.written - seen.getAndSet(content.written)).min(content.records.size).toInt
    if missing > 0 then
      val now  = clock.now()
      val news = content.records.takeRight(missing).map(LogView.ofTool)
      ui.tool.update(old => (old ++ (if isSimulated then news.map(_.copy(at = now)) else news)).takeRight(Capacity))

  /** On the newest entry, or on the problem that the line at the top tells of: whoever comes wants to read about it. */
  def open(): Unit =
    catchUp()
    val problem = Alert
      .of(ui.printer.peek, ui.staleness.peek, ui.outage.peek)
      .collect:
        case Alert.Fault(_, id, _, _) => id
    ui.log.update: view =>
      val all = view.rows(LogView.merged(ui.events.peek, ui.commands.peek, ui.tool.peek))
      view.copy(chosen = problem.flatMap(id => all.find(_.code.contains(id))))

  def found(typed: TextInputState): Unit =
    ui.log.update(_.copy(find = typed.value.trim))
    front.close()

  private def save(): Unit =
    // as one reads it: from the beginning
    val shown = rows.reverse
    if shown.isEmpty then toasts.info("there is nothing to save")
    else
      val name = s"bambu-log-${Stamp.format(clock.now().atZone(zone))}.jsonl"

      def write(): Result[String] =
        val file = LocalFiles.free(home, name)
        LogExport.write(file, shown.map(exported)).map(_ => file.getFileName.toString)

      effects.attempt(write()):
        case Right(saved) => toasts.success(
            s"saved ${shown.size} ${if shown.size == 1 then "entry" else "entries"} as $saved in this directory",
          )
        case Left(error)  => toasts.error(Words.failure(error, "save the log"))

private object LogDesk:
  private val Capacity = 1000

  private val Stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)

  private def exported(row: LogRow): LogExport =
    LogExport(row.at, row.origin.label, row.kind.toString.toLowerCase(Locale.ROOT), row.text, row.code)
