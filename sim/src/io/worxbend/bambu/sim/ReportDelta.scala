package io.worxbend.bambu.sim

/** What an A1 leaves out of its reports: everything that is still as it was (research 03 section 3). */
private[sim] object ReportDelta:

  /**
   * The keys of `next` that differ from `last`; objects key by key, AMS units and trays by `id`, other arrays whole. A
   * key that is gone cannot be expressed, which is why an empty slot also clears its bit in `tray_exist_bits`.
   */
  def between(last: ujson.Obj, next: ujson.Obj): ujson.Obj = ujson.Obj.from:
    next.value.iterator.flatMap: (key, value) =>
      last.value.get(key) match
        case Some(before) => change(key, before, value).map(key -> _)
        case None         => Some(key -> ujson.copy(value))

  private def change(key: String, before: ujson.Value, after: ujson.Value): Option[ujson.Value] = (before, after) match
    case (_, _) if before == after                                         => None
    case (old: ujson.Obj, now: ujson.Obj)                                  => Some(between(old, now)).filter(_.value.nonEmpty)
    case (old: ujson.Arr, now: ujson.Arr) if key == "ams" || key == "tray" => byId(old, now)
    case _                                                                 => Some(ujson.copy(after))

  private def byId(before: ujson.Arr, after: ujson.Arr): Option[ujson.Value] =
    val changed = after.arr.toVector.flatMap: element =>
      val old   = before.arr.find(_("id") == element("id")).fold(ujson.Obj())(found => ujson.Obj(found.obj))
      val delta = between(old, ujson.Obj(element.obj))
      Option.when(delta.value.nonEmpty)(ujson.Obj.from(Iterator("id" -> element("id")) ++ delta.value))
    Option.when(changed.nonEmpty)(ujson.Arr.from(changed))
