package io.worxbend.bambu.cli

import io.worxbend.bambu.config.LearnedPin
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfileOrigin
import io.worxbend.bambu.config.ProfilePorts
import io.worxbend.bambu.config.SniMode
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.Sequencer
import io.worxbend.bambu.core.session.SessionLoop
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.protocol.LanConnector
import io.worxbend.bambu.protocol.LanRoute
import io.worxbend.bambu.protocol.ftps.FtpsOptions
import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.PrinterTrust
import io.worxbend.bambu.protocol.tls.TlsContexts

import java.security.cert.X509Certificate

/**
 * The printers that the user has set up, or describes with options, over the local network.
 *
 * @param anchors
 *   who may sign the certificate of a printer
 * @param ports
 *   those of a printer that nobody has set up yet
 */
final class LanSessions(
    anchors: => Set[X509Certificate] = TlsContexts.bambuLab,
    private[cli] val ports: ProfilePorts = ProfilePorts(),
) extends SessionProvider:
  import LanSessions.*

  private[cli] lazy val trust: PrinterTrust = PrinterTrust(anchors)

  override def lan: Option[LanSessions] = Some(this)

  def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] =
    for
      plan <- plan(ctx, wish.mode, wish.temperatures)
      code <- AccessCodes.resolve(ctx, plan.profile)
    yield
      if plan.profile.trust == TrustPolicy.Insecure then
        Log.warn("tls", "the printer's certificate is not verified: any device on the network can pose as the printer")
      connect(ctx, plan.copy(settings = plan.settings.copy(tap = wish.tap)), code.code)

  private[cli] def connector(plan: Plan): LanConnector =
    LanConnector(TlsContexts(plan.pins, anchors = anchors), _ => plan.route)

  private[cli] def connect(ctx: AppContext, plan: Plan, code: Secret): OpenSession = OpenSession(
    SessionLoop.start(connector(plan), plan.profile.target(code), plan.settings, ctx.clock),
    ctx.clock,
    plan.limits,
    OpenSession.limit(plan.settings),
  )

  def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
    plan(ctx, SessionMode.OneShot, temperatures).map: plan =>
      (plan.profile.target(Secret.of("")), plan.settings.quirks)

object LanSessions:

  /** Everything about a connection but the access code, which may take a question to get. */
  final private[cli] case class Plan(
      profile: Profile,
      settings: SessionSettings,
      limits: Limits,
      pins: PinStore,
      ftps: FtpsOptions = FtpsOptions(),
  ):
    def route: LanRoute = LanRoute(
      mqttPort = profile.ports.mqtt,
      serverName = Option.when(profile.quirks.sni == SniMode.Serial)(profile.serial.value),
      ftpsPort = profile.ports.ftps,
      ftps = ftps,
    )

  private[cli] def plan(ctx: AppContext, mode: SessionMode, temperatures: Option[TemperaturePath]): Result[Plan] =
    for
      state     <- ctx.user.state
      config    <- ctx.user.config
      profiles  <- ctx.user.profiles
      selection <- profiles.select(ctx.globals.connection.target, ctx.env, config, state)
      plan      <- planFor(ctx, selection.profile, mode, temperatures)
    yield plan

  /** For a printer that need not be stored. */
  private[cli] def planFor(
      ctx: AppContext,
      profile: Profile,
      mode: SessionMode = SessionMode.OneShot,
      temperatures: Option[TemperaturePath] = None,
  ): Result[Plan] =
    for
      state    <- ctx.user.state
      config   <- ctx.user.config
      profiles <- ctx.user.profiles
      limits   <- Limits.merge(profile.model, profile.limits, config.settings.safety.guard)
    yield
      // What was learned belongs to the stored printer, not to another one that borrows its profile with `--serial`.
      val isStored = profile.origin != ProfileOrigin.AdHoc &&
        profiles.get(profile.name).exists(_.serial == profile.serial)
      val memory   = if isStored then state else state.without(profile.name)
      val quirks   = profile.quirks.wire(memory.profile(profile.name).learned)
      val link     = config.settings.connection
      Plan(
        profile,
        SessionSettings(
          mode,
          connectTimeout = link.connectTimeout,
          keepAlive = link.keepAlive,
          firstReportTimeout = link.firstReportTimeout,
          commandTimeout = link.commandTimeout,
          refreshMinInterval = link.refreshMinInterval,
          quietAfter = link.quietAfter,
          backoffInitial = link.backoffInitial,
          backoffMax = link.backoffMax,
          maxStateAge = config.settings.safety.maxStateAge,
          limits = Some(limits),
          quirks = quirks.copy(temperaturePath = temperatures.getOrElse(quirks.temperaturePath)),
          firstSequence = Sequencer.anywhere(),
        ),
        limits,
        if isStored then StoredPins(StateStore(ctx.user.paths.stateFile), ctx.clock) else PinStore.Forgetful,
        FtpsOptions(
          connectTimeout = link.connectTimeout,
          dataTimeout = link.ftps.dataTimeout,
          idleClose = link.ftps.idleClose,
          noopKeepalive = link.ftps.noopKeepalive,
        ),
      )

  /** The keys in `state.json`. */
  final private class StoredPins(store: StateStore, clock: Clock) extends PinStore:
    def load(profile: String): Result[Option[String]] = store.load().map(_.profile(profile).pin.map(_.spkiSha256))

    def save(profile: String, spkiSha256: String): Result[Unit] = store
      .update(_.withProfile(profile)(_.copy(pin = Some(LearnedPin(spkiSha256, clock.now())))))
      .map(_ => ())
