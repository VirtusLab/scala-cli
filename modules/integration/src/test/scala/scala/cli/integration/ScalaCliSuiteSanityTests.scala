package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.concurrent.Future
import scala.util.Properties

class ScalaCliSuiteSanityTests extends ScalaCliSuite {
  private val sanityTag: munit.Tag   = ScalaCliSuite.sanity
  private val scala2Tag: munit.Tag   = ScalaCliSuite.scala2Sanity
  private val scala212Tag: munit.Tag = ScalaCliSuite.scala212Sanity
  private val scala213Tag: munit.Tag = ScalaCliSuite.scala213Sanity
  private val ltsTag: munit.Tag      = ScalaCliSuite.ltsSanity
  private val windowsTag: munit.Tag  = ScalaCliSuite.windowsSanity

  private val allTests: Seq[Test] =
    new Test("untagged", () => Future.unit) +:
      Seq(sanityTag, scala2Tag, scala212Tag, scala213Tag, ltsTag, windowsTag)
        .map(tag => new Test(tag.value, () => Future.unit).tag(tag))

  private def selectedNames(suite: ScalaCliSuite): Set[String] =
    suite.selectSanityTests(allTests).map(_.name).toSet -- namesOf(windowsTag)

  private def namesOf(tags: munit.Tag*): Set[String] = tags.map(_.value).toSet

  test("suites without a Scala version only select .sanity tests") {
    expect(selectedNames(new ScalaCliSuiteSanityTests) == namesOf(sanityTag))
  }

  test("Scala 3 Next and RC suites only select .sanity tests") {
    expect(selectedNames(new DocTestsDefault) == namesOf(sanityTag))
    expect(selectedNames(new DocTests3NextRc) == namesOf(sanityTag))
  }

  test("Scala 3 LTS suites select .sanity and .ltsSanity tests") {
    expect(selectedNames(new DocTests39Lts) == namesOf(sanityTag, ltsTag))
    expect(selectedNames(new DocTests33Lts) == namesOf(sanityTag, ltsTag))
    expect(selectedNames(new DocTests33LtsRc) == namesOf(sanityTag, ltsTag))
    expect(selectedNames(new DocTests39LtsRc) == namesOf(sanityTag, ltsTag))
  }

  test("Scala 3.3 LTS RC suites are in their own group, apart from the Scala 3.3 LTS ones") {
    expect(new DocTests33Lts().group == ScalaCliSuite.TestGroup.Sixth)
    expect(new DocTests33LtsRc().group == ScalaCliSuite.TestGroup.Seventh)
    expect(new DocTests3NextRc().group == ScalaCliSuite.TestGroup.Fifth)
  }

  test("Scala 3.9 LTS RC suites are in their own group, apart from the Scala 3.9 LTS ones") {
    expect(new DocTests39Lts().group == ScalaCliSuite.TestGroup.Fourth)
    expect(new DocTests39LtsRc().group == ScalaCliSuite.TestGroup.Eighth)
  }

  test("Scala Native 0.4 is tested with Scala 3.3 and 3.9 LTS only, except for the 3.9 LTS RCs") {
    expect(new DocTests33Lts().canUseScalaNative04)
    expect(new DocTests33LtsRc().canUseScalaNative04)
    expect(new DocTests39Lts().canUseScalaNative04)
    expect(!new DocTests39LtsRc().canUseScalaNative04)
    expect(!new DocTestsDefault().canUseScalaNative04)
    expect(!new DocTests3NextRc().canUseScalaNative04)
  }

  test("the coursier-installed scala runner wrapper is the announced version for RC suites") {
    expect(new DocTests39Lts().scalaRunnerWrapperVersion == Constants.scala3Lts)
    expect(new DocTests39LtsRc().scalaRunnerWrapperVersion == Constants.scala3LtsRcAnnounced)
    expect(new DocTests3NextRc().scalaRunnerWrapperVersion == Constants.scala3NextRcAnnounced)
  }

  test("Scala 2.12 suites select .sanity, .scala2Sanity and .scala212Sanity tests") {
    expect(selectedNames(new DocTests212) == namesOf(sanityTag, scala2Tag, scala212Tag))
  }

  test("Scala 2.13 suites select .sanity, .scala2Sanity and .scala213Sanity tests") {
    expect(selectedNames(new DocTests213) == namesOf(sanityTag, scala2Tag, scala213Tag))
  }

  test("sanity modifiers tag tests") {
    expect("a".sanity.tags == Set(sanityTag))
    expect("a".scala2Sanity.tags == Set(scala2Tag))
    expect("a".scala212Sanity.tags == Set(scala212Tag))
    expect("a".scala213Sanity.tags == Set(scala213Tag))
    expect("a".ltsSanity.tags == Set(ltsTag))
    expect("a".windowsSanity.tags == Set(windowsTag))
  }

  test(".windowsSanity tests are selected on Windows only") {
    val selected = new DocTestsDefault().selectSanityTests(allTests).map(_.name).toSet
    expect(selected.contains(windowsTag.value) == Properties.isWin)
    expect("a".flaky.scala2Sanity.tags == Set(munit.Flaky, scala2Tag))
  }
}
