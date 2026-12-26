# Third-party licences

`bambu` itself is under the MIT licence (`LICENSE`, one directory up). Its release archives also contain the work of
others. This is the list, with the licence and notice texts beside it. Every text was copied from the artifact itself
or from its source repository at the version given here, and none was edited; only `upickle/schubfach-LICENSE` was a
comment, whose comment signs are gone.

`scripts/check-licences.py` compares the tables with what the build puts into an archive, and `scripts/package.sh` runs
it first: a library that is new, gone or of another version stops the packaging. After such a change, read the licence
of the new version, replace the texts and correct the row. The checksum of the new jar, which the script prints, goes
into `scripts/library-checksums.txt`.

## Libraries, in both kinds of archive

They are in `bambu.jar`, and compiled into the native binary as far as `bambu` uses them.

| Component | Version | Licence | Texts | Copied from |
|---|---|---|---|---|
| `org.scala-lang:scala-library` | 3.10.0 | Apache-2.0 | [LICENSE](scala/LICENSE), [NOTICE](scala/NOTICE-3.10.0.md) | https://github.com/scala/scala3, tag `3.10.0` |
| `org.scala-lang:scala3-library_3` | 3.3.7 | Apache-2.0 | [LICENSE](scala/LICENSE), [NOTICE](scala/NOTICE-3.3.7.md) | the same, tag `3.3.7` |
| `info.picocli:picocli` | 4.7.7 | Apache-2.0 | [LICENSE](picocli/LICENSE) | https://github.com/remkop/picocli, tag `v4.7.7`; it has no notice file for the library |
| `com.lihaoyi:ujson_3` | 4.4.3 | MIT | [LICENSE](upickle/LICENSE), [Schubfach](upickle/schubfach-LICENSE), [jsoniter-scala](upickle/jsoniter-scala-LICENSE) | https://github.com/com-lihaoyi/upickle, tag `4.4.3`; see below for the other two |
| `com.lihaoyi:upickle-core_3` | 4.4.3 | MIT | [LICENSE](upickle/LICENSE) | the same |
| `com.lihaoyi:geny_3` | 1.1.1 | MIT | [LICENSE](geny/LICENSE) | https://github.com/com-lihaoyi/geny, tag `1.1.1` |
| `com.typesafe:config` | 1.4.10 | Apache-2.0 | [LICENSE](typesafe-config/LICENSE-2.0.txt) | https://github.com/lightbend/config, tag `v1.4.10`; it has no notice file |
| `org.eclipse.paho:org.eclipse.paho.client.mqttv3` | 1.2.5 | EPL-2.0 and EDL-1.0 | [LICENSE](paho/LICENSE), [NOTICE](paho/NOTICE), [EPL](paho/epl-v20), [EDL](paho/edl-v10), [about](paho/about.html) | https://github.com/eclipse/paho.mqtt.java, tag `v1.2.5`; `about.html` from the jar |
| `commons-net:commons-net` | 3.13.0 | Apache-2.0 | [LICENSE](commons-net/LICENSE.txt), [NOTICE](commons-net/NOTICE.txt) | the jar |
| `commons-io:commons-io` | 2.22.0 | Apache-2.0 | [LICENSE](commons-io/LICENSE.txt), [NOTICE](commons-io/NOTICE.txt) | the jar |
| `com.worxbend:tui-core_3` | 0.20.0 | MIT | [LICENSE](glyphora/LICENSE) | https://github.com/worxbend/glyphora, tag `v0.20.0` |
| `com.worxbend:tui-dsl_3` | 0.20.0 | MIT | [LICENSE](glyphora/LICENSE) | the same |
| `com.worxbend:tui-macros_3` | 0.20.0 | MIT | [LICENSE](glyphora/LICENSE) | the same |
| `com.worxbend:tui-runtime_3` | 0.20.0 | MIT | [LICENSE](glyphora/LICENSE) | the same |
| `com.worxbend:tui-terminal_3` | 0.20.0 | MIT | [LICENSE](glyphora/LICENSE) | the same |
| `com.worxbend:tui-widgets_3` | 0.20.0 | MIT | [LICENSE](glyphora/LICENSE) | the same |
| `org.jline:jline-terminal` | 4.4.5 | BSD-3-Clause; some files Apache-2.0 | [LICENSE](jline/LICENSE.txt), [Apache-2.0](commons-io/LICENSE.txt), [Unicode](graalvm/legal/unicode.md) | https://github.com/jline/jline3, tag `4.4.5` |
| `org.jline:jline-terminal-jni` | 4.4.5 | BSD-3-Clause; some files Apache-2.0 | [LICENSE](jline/LICENSE.txt), [Apache-2.0](commons-io/LICENSE.txt) | the same |
| `org.jline:jline-native` | 4.4.5 | BSD-3-Clause; some files Apache-2.0 | [LICENSE](jline/LICENSE.txt), [Apache-2.0](commons-io/LICENSE.txt) | the same |

**Paho** is offered under both licences, and whoever receives it may
[select one](https://www.eclipse.org/legal/eplfaq.php). `bambu` contains it unchanged under the Eclipse Distribution
License 1.0. Its source code, and the text of the other licence, are at the tag above.

Some of these libraries contain code from elsewhere, as comments in their sources say:

- ujson: five files that print floating-point numbers, by Raffaello Giulietti, by way of
  https://github.com/FasterXML/jackson-core (MIT; the text is the head of `ujson/MathUtils.java` in the sources jar), and
  a function from https://github.com/plokhotnyuk/jsoniter-scala (MIT; the text is from the commit that the comment names).
- scala-library and geny: a function each from Guava (Apache-2.0: [text](scala/LICENSE)). The one in scala-library is
  "Copyright (C) 2011 The Guava Authors".
- JLine: `OSInfo` ("licensed to the Apache Software Foundation"), `ScreenTerminal` (based on the Gogo plugin of Apache
  Karaf, and on Ajaxterm, which is in the public domain), `clibrary.c` and `kernel32.c` of the native part and a few
  resource files are under Apache-2.0; the tables of
  `WCWidth` were generated from the data files of Unicode 16.0.

## Data and other files, in both kinds of archive

| What | Terms | Texts | Origin |
|---|---|---|---|
| the names of printer stages; the reports of the simulated printer; four of the nine certificates in `bbl-ca.pem` | MIT | [LICENSE](ha-bambulab/LICENSE) | https://github.com/greghesp/ha-bambulab, commit `ef0431841a604bfd1d839cd1eb83091e57f5b7a5` |
| the other five certificates in `bbl-ca.pem`, which are those of Bambu Lab | the repository that they were copied from is under GFDL-1.3 | [LICENSE](openbambuapi/LICENSE.md) | https://github.com/Doridian/OpenBambuAPI, commit `cc383a2c96576a9f53391c879acfb8dca5c534e4` |
| English texts of printer faults, `hms_en.json` | texts by Bambu Lab; no licence is known | none | https://e.bambulab.com/query.php |
| settings that let Paho work in a native binary | CC0-1.0, says the repository | none needed | https://github.com/oracle/graalvm-reachability-metadata, commit `fb64d20e` |

`SOURCE.txt` files beside these in the source code of `bambu` tell more.

## Only in the native binary

The archives named `linux-amd64` and `linux-arm64` have a binary that also contains parts of a Java runtime. The archive
named `jvm` contains none: it uses the Java that is installed.

| Component | Version | Licence | Texts | Copied from |
|---|---|---|---|---|
| `GraalVM Community Edition` with its OpenJDK | 25.0.2 | GPL-2.0 with the Classpath Exception; some modules UPL-1.0 | [LICENSE](graalvm/LICENSE.txt), [of Native Image](graalvm/LICENSE_NATIVEIMAGE.txt), [assembly exception](graalvm/legal/ASSEMBLY_EXCEPTION), [additional information](graalvm/legal/ADDITIONAL_LICENSE_INFO), [OpenJDK licence](graalvm/legal/LICENSE) | the distribution that builds the binary, https://github.com/graalvm/graalvm-ce-builds, release `jdk-25.0.2` |
| third-party code in it | that of the release | various | [of GraalVM](graalvm/THIRD_PARTY_LICENSE.txt), [of OpenJDK](graalvm/legal) | the same; `graalvm/legal` joins the directories that OpenJDK has for each of its modules |

Which parts get into the binary is the choice of the compiler, so these are the texts of the whole distribution. Many of
them are about things that `bambu` does not contain. The source code of this version is at
https://github.com/oracle/graal, tag `vm-25.0.2`, and https://github.com/graalvm/labs-openjdk, tag `25.0.2+10-jvmci-b01`.

The C library and zlib are not in the binary; it uses those of the system. The C compiler adds a few start-up routines of
its own (GPL-3.0 with the GCC Runtime Library Exception) and of glibc (LGPL-2.1 with a permission to link them into any
program).
