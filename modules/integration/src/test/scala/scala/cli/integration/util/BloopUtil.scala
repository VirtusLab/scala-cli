package scala.cli.integration.util

import coursier.version.Version

import scala.cli.integration.TestUtil
import scala.util.Properties

object BloopUtil {

  def bloopDaemonDir(directoriesCommandOutput: String): os.Path = {
    val dir = directoriesCommandOutput
      .linesIterator
      .map(_.trim)
      .filter(_.startsWith("Bloop daemon directory: "))
      .map(_.stripPrefix("Bloop daemon directory: "))
      .map(os.Path(_, os.pwd))
      .take(1)
      .toList
      .headOption
      .getOrElse {
        sys.error(
          s"Cannot get Bloop daemon directory in 'scala-cli directories' output '$directoriesCommandOutput'"
        )
      }
    if (!os.exists(dir)) {
      os.makeDir.all(dir)
      if (!Properties.isWin)
        os.perms.set(dir, "rwx------")
    }
    dir
  }

  private def bloopOrg(currentBloopVersion: String): String =
    currentBloopVersion.split("[-.]") match {
      case Array(majStr, minStr, patchStr, _*) =>
        import scala.math.Ordering.Implicits.*
        val maj              = majStr.toInt
        val min              = minStr.toInt
        val patch            = patchStr.toInt
        val useBloopMainLine =
          Seq(maj, min, patch) < Seq(1, 4, 11) ||
          (Seq(maj, min, patch) == Seq(1, 4, 11) && !currentBloopVersion.endsWith("-SNAPSHOT"))
        if (useBloopMainLine)
          "ch.epfl.scala"
        else
          "io.github.alexarchambault.bleep"
      case _ =>
        "ch.epfl.scala"
    }
  def bloop(
    currentBloopVersion: String,
    bloopDaemonDir: os.Path
  ): Seq[String] => os.proc = {

    val bloopOrg0 = bloopOrg(currentBloopVersion)

    // no more bloopgun for the Bloop fork from version 1.5.3-sc-1
    val useScalaCliBloopCommand =
      bloopOrg0 != "ch.epfl.scala" && Version(currentBloopVersion) >= Version("1.5.3-sc-1")

    if (useScalaCliBloopCommand) {
      args =>
        os.proc(
          TestUtil.cli,
          "--power",
          "bloop",
          "--bloop-version",
          currentBloopVersion.toString,
          "--bloop-daemon-dir",
          bloopDaemonDir,
          args
        )
    }
    else {
      val daemonArgs =
        if (Properties.isWin)
          Seq("--nailgun-server", "127.0.0.1", "--nailgun-port", "8212")
        else
          Seq("--daemon-dir", bloopDaemonDir.toString)
      args =>
        os.proc(
          TestUtil.cs,
          "launch",
          s"$bloopOrg0:bloopgun_2.12:$currentBloopVersion",
          "--",
          daemonArgs,
          args
        )
    }
  }

  /** The PID of the Bloop server listening in `bloopDaemonDir`, if it's running.
    *
    * Only that server: other Bloop servers may run on the same machine, e.g. one per integration
    * test shard on the CI, each in its own Scala CLI home.
    */
  def runningBloopPid(bloopDaemonDir: os.Path): Option[Int] = {
    val pidFile = bloopDaemonDir / "pid"
    Option.when(os.isFile(pidFile))(os.read(pidFile).trim)
      .flatMap(_.toIntOption)
      .filter(pid => ProcessHandle.of(pid.toLong).map(_.isAlive).orElse(false))
  }

  def killBloop(bloopDaemonDir: os.Path): Unit =
    runningBloopPid(bloopDaemonDir).foreach(TestUtil.kill)
}
