package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import java.nio.charset.Charset

import scala.util.Properties

trait ExportCommonTestDefinitions { this: ScalaCliSuite & TestScalaVersionArgs =>
  protected lazy val extraOptions: Seq[String] =
    scalaVersionArgs ++ TestUtil.extraOptions ++ Seq("--suppress-experimental-warning")

  protected def commonTestDescriptionSuffix: String = ""

  // export tests run real sbt / Mill / Maven builds, so on CI they are only enabled in one job
  protected def runExportTests: Boolean           = Properties.isMac || TestUtil.exportTestsEnabled
  protected def runScalaJsExportTest: Boolean     = runExportTests
  protected def runScalaNativeExportTest: Boolean = runExportTests
  protected def exportCommand(args: String*): os.proc
  protected def defaultExportCommandArgs: Seq[String] = Nil

  protected def buildToolCommand(root: os.Path, mainClass: Option[String], args: String*): os.proc

  protected def runMainArgs(mainClass: Option[String]): Seq[String]
  protected def runTestsArgs(mainClass: Option[String]): Seq[String]

  protected val prepareTestInputs: TestInputs => TestInputs = identity

  protected val outputDir: os.RelPath = os.rel / "output-project"

  protected def simpleTest(
    inputs: TestInputs,
    mainClass: Option[String],
    extraExportArgs: Seq[String] = Nil
  ): Unit =
    prepareTestInputs(inputs).fromRoot { root =>
      val exportArgs = "." +: extraExportArgs
      exportCommand(exportArgs*).call(cwd = root, stdout = os.Inherit)
      val res =
        buildToolCommand(root, mainClass, runMainArgs(mainClass)*).call(cwd = root / outputDir)
      val output = res.out.text(Charset.defaultCharset())
      expect(output.contains("Hello from exported Scala CLI project"))
    }

  protected def jvmTest(
    mainArgs: Seq[String],
    testArgs: Seq[String],
    extraExportArgs: Seq[String] = Nil,
    mainClassName: String
  ): Unit =
    prepareTestInputs(ExportTestProjects.jvmTest(actualScalaVersion, mainClassName)).fromRoot {
      root =>
        val exportArgs = "." +: extraExportArgs
        exportCommand(exportArgs*).call(cwd = root, stdout = os.Inherit)
        // main
        val res =
          buildToolCommand(root, Some(mainClassName), mainArgs*).call(cwd = root / outputDir)
        val output = res.out.text(Charset.defaultCharset())
        expect(output.contains("Hello from " + actualScalaVersion))
        // resource
        expect(output.contains("resource:1,2"))
        expect(output.contains("resource-file:hello from resource file"))
        // test
        val testRes =
          buildToolCommand(root, Some(mainClassName), testArgs*).call(cwd = root / outputDir)
        val testOutput = testRes.out.text(Charset.defaultCharset())
        expect(
          testOutput.contains("1 succeeded") || testOutput.contains("BUILD SUCCESS")
        ) // maven returns 'BUILD SUCCESS'
    }

  protected def scalaVersionTest(
    scalaVersion: String,
    mainClass: String,
    extraExportArgs: Seq[String] = Nil
  ): Unit =
    prepareTestInputs(ExportTestProjects.scalaVersionTest(scalaVersion, mainClass)).fromRoot {
      root =>
        exportCommand("." +: extraExportArgs*).call(cwd = root, stdout = os.Inherit)
        val res = buildToolCommand(root, Some(mainClass), runMainArgs(Some(mainClass))*)
          .call(cwd = root / outputDir)
        val output = res.out.text(Charset.defaultCharset())
        expect(output.contains("Hello"))
    }

  def extraSourceFromDirectiveWithExtraDependency(
    mainClass: String,
    extraExportArgs: Seq[String],
    inputs: String*
  ): Unit =
    prepareTestInputs(
      ExportTestProjects.extraSourceFromDirectiveWithExtraDependency(actualScalaVersion, mainClass)
    ).fromRoot { root =>
      exportCommand(extraExportArgs ++ inputs*).call(cwd = root, stdout = os.Inherit)
      val res = buildToolCommand(root, Some(mainClass), runMainArgs(Some(mainClass))*)
        .call(cwd = root / outputDir)
      val output = res.out.trim(Charset.defaultCharset())
      expect(output.contains(root.toString))
    }

  def justTestScope(mainClass: String, extraExportArgs: Seq[String] = Nil): Unit = {
    val expectedMessage = "exporting just the test scope actually works!"
    prepareTestInputs(ExportTestProjects.justTestScope(mainClass, expectedMessage))
      .fromRoot { root =>
        exportCommand("." +: extraExportArgs*).call(cwd = root)
        val testRes = buildToolCommand(root, Some(mainClass), runTestsArgs(Some(mainClass))*)
          .call(cwd = root / outputDir)
        val testOutput = testRes.out.text()
        expect(testOutput.contains(expectedMessage))
      }
  }

  protected val scalaVersionsInDir: Seq[String] = Seq("2.12", "2.13", "2", "3", "3.lts")

  if (runExportTests) {
    test(s"JVM$commonTestDescriptionSuffix") {
      TestUtil.retryOnCi() {
        jvmTest(
          mainArgs = runMainArgs(Some("Main")),
          testArgs = runTestsArgs(Some("Main")),
          mainClassName = "Main",
          extraExportArgs = defaultExportCommandArgs
        )
      }
    }
    test(s"extra source from a directive introducing a dependency$commonTestDescriptionSuffix") {
      TestUtil.retryOnCi() {
        extraSourceFromDirectiveWithExtraDependency(
          mainClass = "Main",
          extraExportArgs = defaultExportCommandArgs,
          inputs = "Main.scala"
        )
      }
    }
    test(
      s"extra source passed both via directive and from command line$commonTestDescriptionSuffix"
    ) {
      TestUtil.retryOnCi() {
        extraSourceFromDirectiveWithExtraDependency(
          mainClass = "Main",
          extraExportArgs = defaultExportCommandArgs,
          inputs = "."
        )
      }
    }
    scalaVersionsInDir.foreach { scalaV =>
      test(
        s"check export for project with scala version in directive as $scalaV$commonTestDescriptionSuffix"
      ) {
        TestUtil.retryOnCi() {
          scalaVersionTest(
            scalaVersion = scalaV,
            mainClass = "Main",
            extraExportArgs = defaultExportCommandArgs
          )
        }
      }
    }

    test(s"just test scope$commonTestDescriptionSuffix") {
      // Keeping the test name ends with Test to support maven convention
      TestUtil.retryOnCi() {
        justTestScope(mainClass = "MyTest", extraExportArgs = defaultExportCommandArgs)
      }
    }

  }
}
