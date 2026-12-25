package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.TrustProblem

/** What `bambu setup` and `bambu help setup` say (research 03 section 7.4). No line is longer than 80 columns. */
private[commands] object SetupTexts:

  val Welcome: Vector[String] = Vector(
    "Set up your printer",
    "",
    "This connects to your printer over your own network, checks that it works, and",
    "saves how to reach it on this computer. Nothing goes over the internet and nothing",
    "on the printer changes. Ctrl+C ends it at any time; nothing is saved before the end.",
    "",
    "You need three things from the screen of the printer:",
    "  Settings > WLAN     the address, such as four numbers with dots",
    "  Settings > Device   the serial number; that of an A1 mini starts with 030",
    "  Settings > WLAN     the access code; sometimes shown only in LAN Only Mode",
    "",
    "Watching the printer needs no more than that. To control it (pause, temperatures,",
    "print), LAN Only Mode and Developer Mode have to be on. That has a price; you are",
    "told about it below if it matters, and can choose to only watch.",
    "'bambu help setup' explains both now.",
  )

  val Address: Vector[String] = Vector("", "1. Where is the printer?")

  val AccessCode: Vector[String] = Vector("", "2. The access code", "  On the printer: Settings > WLAN.")

  val IsOpen: Vector[String] = Vector(
    "  Developer Mode is on, or the firmware is too old to have one. That means: whoever",
    "  is in your network and knows the access code can control the printer. Keep the",
    "  code to yourself.",
  )

  val WatchOnly: Vector[String] = Vector(
    "  Works now:                    status, progress, messages, filaments, the light",
    "  Works only in Developer Mode: pause, resume, stop, speed, temperatures, print",
  )

  /** The two switches and their price. */
  val Switches: Vector[String] = Vector(
    "LAN Only Mode cuts the printer off from the servers of Bambu Lab. While it is on:",
    "  - Bambu Handy, the phone app, does not work, not even at home",
    "  - there is no way to watch or print from outside your network",
    "  - prints no longer appear in your history in the cloud",
    "  - the printer finds no firmware updates; they go on the SD card by hand",
    "  Bambu Studio and OrcaSlicer still work in your network, with the access code.",
    "",
    "Developer Mode is offered only while LAN Only Mode is on. The printer then takes",
    "commands also from programs that Bambu Lab has not approved, such as this one:",
    "  - whoever is in your network and knows the access code can control the printer:",
    "    heat it, move it, start and stop prints",
    "  - Bambu Lab gives no help with problems that come from such programs",
    "",
    "Both can be switched off again at the printer.",
  )

  val Steps: Vector[String] = Vector(
    "To switch them on, at the printer (the names may differ a little):",
    "  1. Settings > WLAN: switch LAN Only Mode on",
    "  2. switch the printer off and on again, not while it prints",
    "  3. Settings > WLAN: switch Developer Mode on",
    "  4. read the access code there again: LAN Only Mode has changed it",
  )

  val Choice: Vector[String] = Vector(
    "",
    "  [m] go on and only watch   [r] I have switched them on, check again",
    "  [q] quit without saving",
  )

  def storage(credentials: String): Vector[String] = Vector(
    "",
    "Where should the access code be kept?",
    "  keyring   in the password store of your desktop",
    s"  file      in $credentials,",
    "            which only you can read",
    "  none      nowhere; you are asked for it every time",
  )

  val Next: Vector[String] = Vector(
    "  bambu status   what the printer is doing",
    "  bambu tui      the same, live and full screen",
    "  bambu doctor   when something does not work",
    "  bambu --help   everything else",
  )

  /** What to look at after `error`. */
  def advice(error: BambuError): Vector[String] = error match
    case _: BambuError.AuthRejected      => Vector(
        "Compare it with the one on the printer: Settings > WLAN. It changes when LAN Only",
        "Mode is switched. A wrong serial number can cause this, too.",
      )
    case trust: BambuError.TrustRejected => trust.problem match
        case TrustProblem.OtherDevice => Vector(
            "Another printer of Bambu Lab answers there, or the serial number is not right.",
            "Compare both with the screen of the printer.",
          )
        case _                        => Vector("This does not look like your printer. Compare the address with its screen.")
    case _: BambuError.SerialMismatch    =>
      Vector("Compare the serial number with the screen of the printer: Settings > Device.")
    case _                               => Vector(
        "Is the printer on, and in the same network as this computer? A guest network is",
        "often cut off from the others. Compare the address with Settings > WLAN.",
      )

  /** `bambu help setup` */
  val Topic: Vector[String] = Vector(
    "'bambu setup' connects this tool to your printer. It asks for the address, the",
    "serial number and the access code, all of which the screen of the printer shows.",
    "",
    "What works without any change to the printer:",
    "  status, progress, messages, filaments and the light",
    "",
    "What needs LAN Only Mode and Developer Mode:",
    "  pause, resume, stop, speed, temperatures, print",
    "  (not before firmware 01.05.00.00, which came with these rules)",
    "",
    "What they cost:",
  ) ++ Switches.map(line => if line.isEmpty then line else s"  $line") ++ Vector("", "How to:") ++ Steps.map(
    "  " + _,
  ) ++
    Vector(
      "  5. bambu profile set-code     stores the new code of a printer that is set up",
      "",
      "Whether it has worked: bambu setup says so, and so does every command that the",
      "printer refuses. The options of the command: bambu setup --help",
    )
