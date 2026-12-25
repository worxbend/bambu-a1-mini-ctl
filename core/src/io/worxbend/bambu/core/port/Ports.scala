package io.worxbend.bambu.core.port

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterTarget

import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

import scala.concurrent.duration.FiniteDuration

type Result[A] = Either[BambuError, A]

/** Minimal MQTT 3.1.1 surface. Implementations: Paho (protocol), in-memory (sim). Callbacks run on a foreign thread. */
trait MqttPort extends AutoCloseable:
  def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit]
  def subscribe(topic: String, qos: Int): Result[Unit]
  def publish(topic: String, payload: Array[Byte], qos: Int): Result[Unit]
  def onMessage(handler: (String, Array[Byte]) => Unit): Unit
  def onConnectionLost(handler: BambuError => Unit): Unit
  def isConnected: Boolean

final case class RemoteEntry(
    path: RemotePath,
    directory: Boolean,
    size: Long,
    modified: Option[Instant],
    /** False when only the day of `modified` is known, as in a listing of files older than half a year. */
    timeKnown: Boolean = true,
)

type Progress = (Long, Option[Long]) => Unit

/** SD-card access. One operation at a time; implementations serialise callers. */
trait FileStore extends AutoCloseable:
  def list(dir: RemotePath): Result[Vector[RemoteEntry]]
  def size(path: RemotePath): Result[Option[Long]]
  def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long]
  def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit]
  def delete(path: RemotePath): Result[Unit]
  def makeDirectory(path: RemotePath): Result[Unit]

/** Decoded pixels, row-major, one `0xAARRGGBB` int per pixel. Plain arrays so `core` needs no image library. */
final case class RawImage(width: Int, height: Int, argb: Array[Int])

/**
 * `jpeg` is what the printer sent (always present; `camera snapshot` writes it untouched). `rgba` is filled by
 * sources that already hold pixels (the simulator), so the TUI can show them without a `JpegDecoder`.
 */
final case class CameraFrame(jpeg: Array[Byte], receivedAt: Instant, sequence: Long, rgba: Option[RawImage] = None)

/** Latest-wins frame source. At most one live stream per process. */
trait CameraStream extends AutoCloseable:
  def latest: Option[CameraFrame]
  def onFrame(wake: () => Unit): Unit
  def failure: Option[BambuError]

trait CameraSource:
  def open(): Result[CameraStream]
  def snapshot(timeout: FiniteDuration): Result[CameraFrame]

final case class Announcement(
    serial: String,
    host: String,
    modelCode: Option[String],
    name: Option[String],
    rssiDbm: Option[Int],
    connectMode: Option[String],
    bindState: Option[String],
    firmware: Option[String],
    headers: Map[String, String],
    senderMatchesLocation: Boolean,
    seenAt: Instant,
)

trait Discovery:
  /** Passive listen on UDP 2021 + 1990 for `window`. Never transmits. */
  def listen(window: FiniteDuration, onAnnouncement: Announcement => Unit): Result[Vector[Announcement]]

trait Clock:
  def now(): Instant
  def nanoTime(): Long

/** Opens the channels for one printer. Real implementation in `protocol`, fake in `sim`; chosen once in `app`. */
trait PrinterConnector:
  def mqtt(target: PrinterTarget): Result[MqttPort]
  def files(target: PrinterTarget): Result[FileStore]
  def camera(target: PrinterTarget): CameraSource
  def discovery: Discovery
