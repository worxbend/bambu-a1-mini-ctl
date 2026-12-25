package io.worxbend.bambu.protocol.live

/** The first look at the files of the real printer (gate G3). */
final class FtpsLiveSpec extends LiveSpec, FtpsReadTests:
  def triesWithoutReuse: Boolean = sys.env.get("BAMBU_LIVE_FTPS_NO_REUSE").contains("1")
