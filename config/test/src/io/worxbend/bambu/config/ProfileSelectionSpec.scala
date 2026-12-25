package io.worxbend.bambu.config

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result

import org.scalatest.funsuite.AnyFunSuite

final class ProfileSelectionSpec extends AnyFunSuite, TempXdg:

  private val Hex    = "0123456789abcdef" * 4
  private val Other  = "fedcba9876543210" * 4
  private val serial = Serial.parse("03SIM0000000000").fold(fail(_), identity)

  private def printers(names: String*) = Profiles(names.toVector.map(Profile(_, "192.0.2.10", serial)))
  private val five                     = printers("current", "env-one", "flag", "project", "user")

  private def config(project: Option[String] = None, user: Option[String] = None): LoadedConfig =
    project.foreach(name => put(paths.projectFile, s"default-profile = $name"))
    user.foreach(name => put(paths.configFile, s"default-profile = $name"))
    ConfigLoader.load(paths, Map.empty).fold(e => fail(e.message), identity)

  private def failure(result: Result[Selection]): BambuError =
    result.fold(identity, s => fail(s"selected ${s.profile.name} by ${s.by}"))

  private val address = TargetOptions(host = Some("192.0.2.77"), serial = Some("03SIM0000000000"))

  test("the eight steps: each one decides when all before it are silent"):
    import SelectedBy.*
    val every = config(project = Some("project"), user = Some("user"))
    val flag  = TargetOptions(printer = Some("flag"))
    val env   = Map(EnvNames.Printer -> "env-one")
    val state = AppState(currentProfile = Some("current"))

    def check(selected: Result[Selection], name: String, by: SelectedBy) =
      assert(selected.map(s => (s.profile.name, s.by)) == Right((name, by)))

    check(five.select(flag, env, every, state), "flag", CommandLine)
    check(five.select(TargetOptions(), env, every, state), "env-one", Environment)
    check(five.select(TargetOptions(), Map.empty, every, state), "project", ProjectFile)
    java.nio.file.Files.delete(paths.projectFile)
    val user = config()
    check(five.select(TargetOptions(), Map.empty, user, state), "current", CurrentProfile)
    check(five.select(TargetOptions(), Map.empty, user, AppState()), "user", UserFile)
    java.nio.file.Files.delete(paths.configFile)
    val none = config()
    check(printers("mini").select(TargetOptions(), Map.empty, none, AppState()), "mini", OnlyProfile)
    check(five.select(address, Map.empty, none, AppState()), "env", AdHoc)
    check(printers().select(address, Map.empty, none, AppState()), "env", AdHoc)
    assert(
      failure(five.select(TargetOptions(), Map.empty, none, AppState())) == BambuError.ProfileNotFound("", five.names),
    )

  test("nothing to select from: exit code and advice"):
    val nothing = failure(printers().select(TargetOptions(), Map.empty, config(), AppState()))
    assert(nothing.kind == ErrorKind.Config && nothing.message == "no printer configured")
    assert(nothing.hint.contains("run: bambu setup"))
    val several = failure(five.select(TargetOptions(), Map.empty, config(), AppState()))
    assert(several.message == "no printer selected" && several.hint.exists(_.contains("current, env-one")))
    val half    = TargetOptions(host = Some("192.0.2.77"))
    assert(failure(printers().select(half, Map.empty, config(), AppState())).isInstanceOf[BambuError.ProfileNotFound])

  test("a name that does not exist stops the search at every step"):
    val gone = BambuError.ProfileNotFound("gone", Vector("mini"))
    val mini = printers("mini")
    assert(failure(mini.select(TargetOptions(printer = Some("gone")), Map.empty, config(), AppState())) == gone)
    assert(failure(mini.select(TargetOptions(), Map(EnvNames.Printer -> "gone"), config(), AppState())) == gone)
    assert(failure(mini.select(TargetOptions(), Map.empty, config(), AppState(currentProfile = Some("gone")))) == gone)
    assert(failure(mini.select(TargetOptions(), Map.empty, config(user = Some("gone")), AppState())) == gone)
    assert(failure(mini.select(address, Map.empty, config(project = Some("gone")), AppState())) == gone)

  test("exact names, then unique prefixes; an ambiguous one lists the candidates"):
    val profiles           = printers("mini", "mini-2", "mk4")
    def pick(name: String) = profiles.select(TargetOptions(printer = Some(name)), Map.empty, config(), AppState())
    assert(pick("mini").map(_.profile.name) == Right("mini"))
    assert(pick("mk").map(_.profile.name) == Right("mk4"))
    val ambiguous          = failure(pick("mi"))
    assert(ambiguous.kind == ErrorKind.Config && ambiguous.message.contains("--printer"))
    assert(ambiguous.message.contains("'mi' matches 2 profiles: mini, mini-2"))
    assert(failure(pick("MINI")) == BambuError.ProfileNotFound("MINI", profiles.names))

  test("an empty --printer is an error even with one profile; an empty BAMBU_PRINTER is not set"):
    val mini = printers("mini")
    assert(
      failure(mini.select(TargetOptions(printer = Some("")), Map.empty, config(), AppState())).message.contains("empty"),
    )
    val env  = mini.select(TargetOptions(), Map(EnvNames.Printer -> ""), config(), AppState())
    assert(env.map(_.by) == Right(SelectedBy.OnlyProfile))

  test("host and serial replace the fields of a stored profile for this run, the command line before the environment"):
    val env      = Map(EnvNames.Host -> "192.0.2.50", EnvNames.Serial -> "03SIM0000000001")
    val flags    = TargetOptions(host = Some("printer.lan"))
    val selected = printers("mini").select(flags, env, config(), AppState()).fold(e => fail(e.message), identity)
    assert(selected.by == SelectedBy.OnlyProfile && selected.profile.name == "mini")
    assert(selected.profile.host == "printer.lan" && selected.profile.serial.value == "03SIM0000000001")

  test("an ad hoc printer can come from the environment and keeps nothing"):
    val env      = Map(EnvNames.Host -> "192.0.2.50", EnvNames.Serial -> "03SIM0000000001")
    val selected = printers().select(TargetOptions(), env, config(), AppState()).fold(e => fail(e.message), identity)
    val expected = Profile(
      "env",
      "192.0.2.50",
      Serial.parse("03SIM0000000001").fold(fail(_), identity),
      accessCode = AccessCodeSource.Nowhere,
      origin = ProfileOrigin.AdHoc,
    )
    assert(selected == Selection(expected, SelectedBy.AdHoc) && expected.trust == TrustPolicy.Ca)

  test("trust: flags, then the environment, then the profile"):
    def trust(flags: TargetOptions, env: Map[String, String], stored: TrustPolicy): Either[String, TrustPolicy] =
      Profiles(Vector(Profile("mini", "192.0.2.10", serial, trust = stored)))
        .select(flags, env, config(), AppState())
        .map(_.profile.trust)
        .left
        .map(_.message)
    def flags(tls: String = "", pin: String = "")                                                               =
      TargetOptions(tls = Option(tls).filter(_.nonEmpty), tlsPin = Option(pin).filter(_.nonEmpty).map("sha256:" + _))
    val envPin                                                                                                  = Map(EnvNames.TlsPin -> s"sha256:$Other")
    val insecure                                                                                                = Map(EnvNames.Tls -> "insecure")
    val pinned                                                                                                  = TrustPolicy.Pin(Hex)
    val table                                                                                                   = Vector(
      (flags(), Map.empty[String, String], pinned, pinned),
      (flags(tls = "ca"), Map.empty[String, String], pinned, TrustPolicy.Ca),
      (flags(tls = "ca"), envPin, pinned, TrustPolicy.Ca),
      (flags(tls = "pin"), Map.empty[String, String], pinned, pinned),
      (flags(tls = "pin"), envPin, pinned, TrustPolicy.Pin(Other)),
      (flags(pin = Hex), Map.empty[String, String], TrustPolicy.Ca, pinned),
      (flags(pin = Hex), insecure, TrustPolicy.Ca, pinned),
      (flags(), envPin, TrustPolicy.Ca, TrustPolicy.Pin(Other)),
      (flags(), insecure, pinned, TrustPolicy.Insecure),
    )
    for (options, env, stored, expected) <- table do
      assert(trust(options, env, stored) == Right(expected), s"$options $env $stored")
    assert(trust(flags(tls = "pin"), Map.empty, TrustPolicy.Ca).left.exists(_.contains("--tls-pin")))
    assert(trust(flags(tls = "insecure", pin = Hex), Map.empty, TrustPolicy.Ca).left.exists(_.contains("combined")))

  test("a wrong override is an error that names the option or the variable"):
    val mini  = printers("mini")
    val cases = Vector(
      (TargetOptions(host = Some("::1")), Map.empty[String, String], "--host"),
      (TargetOptions(), Map(EnvNames.Host -> "a b"), EnvNames.Host),
      (TargetOptions(serial = Some("a/#")), Map.empty[String, String], "--serial"),
      (TargetOptions(tls = Some("off")), Map.empty[String, String], "--tls"),
      (TargetOptions(), Map(EnvNames.TlsPin -> "sha256:12"), EnvNames.TlsPin),
    )
    for (flags, env, expected) <- cases do
      val error = failure(mini.select(flags, env, config(), AppState()))
      assert(error.kind == ErrorKind.Config && error.message.contains(expected))
