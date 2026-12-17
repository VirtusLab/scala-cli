package scala.cli.integration

import scala.annotation.unused

trait TestScalaVersionArgs extends ScalaCliSuite { this: TestScalaVersion =>
  override def group: ScalaCliSuite.TestGroup = this match
    // matched on the suite rather than the version, as the RC may equal the LTS release
    case _: Test33LtsRc                              => ScalaCliSuite.TestGroup.Seventh
    case _: Test39LtsRc                              => ScalaCliSuite.TestGroup.Eighth
    case _ if actualScalaVersion.startsWith("2.12.") => ScalaCliSuite.TestGroup.Third
    case _ if actualScalaVersion.startsWith("2.13.") => ScalaCliSuite.TestGroup.Second
    case _ if actualScalaVersion.startsWith(Constants.scala3LtsPrefix) =>
      ScalaCliSuite.TestGroup.Fourth
    case _ if actualScalaVersion.startsWith(Constants.scala3LegacyLtsPrefix) =>
      ScalaCliSuite.TestGroup.Sixth
    case _ if actualScalaVersion.startsWith(Constants.scala3NextRc) =>
      ScalaCliSuite.TestGroup.Fifth
    case _ => ScalaCliSuite.TestGroup.First

  override def sanityTags: Set[munit.Tag] =
    super.sanityTags ++ (
      if actualScalaVersion.startsWith("2.12.") then
        Set(ScalaCliSuite.scala2Sanity, ScalaCliSuite.scala212Sanity)
      else if actualScalaVersion.startsWith("2.13.") then
        Set(ScalaCliSuite.scala2Sanity, ScalaCliSuite.scala213Sanity)
      else if actualScalaVersion.startsWith(Constants.scala3LtsPrefix) ||
        actualScalaVersion.startsWith(Constants.scala3LegacyLtsPrefix)
      then Set(ScalaCliSuite.ltsSanity)
      else Set.empty
    )

  lazy val scalaVersionArgs: Seq[String] = scalaVersionOpt match {
    case None     => Nil
    case Some(sv) => Seq("--scala", sv)
  }

  lazy val actualScalaVersion: String = scalaVersionOpt.getOrElse(Constants.defaultScala)

  /** The JDKs worth testing in JDK-version loops, out of `candidates`: the minimum one (17), the
    * latest LTS (25) and the latest one. Scala 3.3 LTS still supports JDK 8 and 11, so its group
    * tests those too.
    */
  def loopJavaVersions(candidates: Seq[Int]): Seq[Int] = {
    val legacyLtsOnly =
      if actualScalaVersion.startsWith(Constants.scala3LegacyLtsPrefix) then Set(8, 11)
      else Set.empty[Int]
    val kept = Set(17, 25, Constants.allJavaVersions.max) ++ legacyLtsOnly
    candidates.filter(kept)
  }

  /** Registers a test in the suite testing the default Scala version only.
    *
    * Meant for tests whose outcome can't depend on the Scala version under test: they don't pass it
    * to the CLI, only build Java sources, or only check launcher-level behaviour. Running them in
    * every Scala version group would just repeat the very same commands.
    */
  def defaultScalaVersionOnlyTest(options: munit.TestOptions)(body: => Any)(using
    munit.Location
  ): Unit =
    if scalaVersionArgs.isEmpty then test(options)(body)

  def isScala38OrNewer: Boolean = isScala38OrNewer(actualScalaVersion)

  def isScala38OrNewer(scalaVersion: String): Boolean =
    Constants.scala38Versions
      .map(_.coursierVersion)
      .exists(_ <= scalaVersion.coursierVersion)

  def isScala39OrNewer: Boolean =
    Constants.scala39Versions
      .map(_.coursierVersion)
      .exists(_ <= actualScalaVersion.coursierVersion)

  /** Of note, Scala 3.10 and newer no longer support Scala Native 0.4 */
  def isScala310OrNewer: Boolean =
    actualScalaVersion.coursierVersion >= "3.10.0-RC1".coursierVersion

  /** Scala 3.10 and newer no longer support Scala Native 0.4, and its compiler plugin isn't
    * published for the Scala 3.9 LTS RCs.
    */
  def canUseScalaNative04: Boolean =
    !isScala310OrNewer &&
    !(actualScalaVersion.startsWith("3.9.") && actualScalaVersion.contains("-RC"))

  /** The version of the `scala` runner wrapper to install with coursier in tests. Its prebuilt
    * binaries are only public once the GitHub release is published (with the version's
    * announcement), so the newest stable and RC versions are swapped for announced ones.
    */
  def scalaRunnerWrapperVersion: String = this match
    // matched on the suite rather than the version, as the RC may equal the LTS release
    case _: Test39LtsRc                                    => Constants.scala3LtsRcAnnounced
    case _ if actualScalaVersion == Constants.scala3NextRc => Constants.scala3NextRcAnnounced
    case _ if actualScalaVersion == Constants.scala3Next   => Constants.scala3NextAnnounced
    case _                                                 => actualScalaVersion

  /** Scaladoc only passes its own compiler context (and thus `-scalajs`) to the TASTy inspector
    * since Scala 3.6.3, which is what makes reading Scala.js TASTy work.
    */
  def isScala363OrNewer: Boolean =
    actualScalaVersion.coursierVersion >= "3.6.3".coursierVersion

  def hasLatestRunnerModule: Boolean = actualScalaVersion.coursierVersion > "3.3.0".coursierVersion

  def retrieveScalaVersionCode: String = retrieveScalaVersionCode(actualScalaVersion)

  def retrieveScalaVersionCode(scalaVersion: String): String =
    if scalaVersion.startsWith("2.") || isScala38OrNewer(scalaVersion) then
      "scala.util.Properties.versionNumberString"
    else "dotty.tools.dotc.config.Properties.simpleVersionString"
}

sealed trait TestScalaVersion { this: TestScalaVersionArgs =>
  def scalaVersionOpt: Option[String]
}
trait Test213 extends TestScalaVersion { this: TestScalaVersionArgs =>
  override lazy val scalaVersionOpt: Option[String] = Some(Constants.scala213)
}
trait Test212 extends TestScalaVersion { this: TestScalaVersionArgs =>
  override lazy val scalaVersionOpt: Option[String] = Some(Constants.scala212)
}
trait Test39Lts extends TestScalaVersion { this: TestScalaVersionArgs =>
  override lazy val scalaVersionOpt: Option[String] = Some(Constants.scala3Lts)
}
trait Test39LtsRc extends TestScalaVersion { this: TestScalaVersionArgs =>
  override lazy val scalaVersionOpt: Option[String] = Some(Constants.scala3LtsRc)
}
trait Test33Lts extends TestScalaVersion { this: TestScalaVersionArgs =>
  override lazy val scalaVersionOpt: Option[String] = Some(Constants.scala3LegacyLts)
}
trait Test33LtsRc extends TestScalaVersion { this: TestScalaVersionArgs =>
  override lazy val scalaVersionOpt: Option[String] = Some(Constants.scala3LegacyLtsRc)
}
trait Test3NextRc extends TestScalaVersion { this: TestScalaVersionArgs =>
  override lazy val scalaVersionOpt: Option[String] = Some(Constants.scala3NextRc)
}
@unused // TestDefault should normally be mixed in instead
trait Test3Next extends TestScalaVersion { this: TestScalaVersionArgs =>
  override lazy val scalaVersionOpt: Option[String] = Some(Constants.scala3Next)
}
trait TestDefault extends TestScalaVersion { this: TestScalaVersionArgs =>
  // this effectively should make the launcher default to 3.next
  override lazy val scalaVersionOpt: Option[String] = None
}
