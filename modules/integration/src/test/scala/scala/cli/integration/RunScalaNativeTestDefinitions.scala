package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect
import coursier.version.Version

import scala.cli.integration.TestUtil.{removeAnsiColors, stableStdoutOf}
import scala.concurrent.duration.DurationInt
import scala.util.Properties

trait RunScalaNativeTestDefinitions { this: RunTestDefinitions =>

  def simpleNativeScriptCode(
    message: String,
    wrapMessage: String => String = m => s"c\"$m\""
  ): String =
    if (actualScalaVersion.startsWith("3"))
      s"""import scala.scalanative.libc._
         |import scala.scalanative.unsafe._
         |
         |Zone {
         |   val io = StdioHelpers(stdio)
         |   io.printf(c"%s$platformNl", ${wrapMessage(message)})
         |}
         |""".stripMargin
    else
      s"""import scala.scalanative.libc._
         |import scala.scalanative.unsafe._
         |
         |Zone.acquire { implicit z =>
         |   val io = StdioHelpers(stdio)
         |   io.printf(c"%s$platformNl", ${wrapMessage(message)})
         |}
         |""".stripMargin

  def simpleNativeTests(): Unit = {
    val fileName = "simple.sc"
    val message  = "Hello"
    TestInputs(os.rel / fileName -> simpleNativeScriptCode(message))
      .fromRoot { root =>
        val output = stableStdoutOf(TestUtil.cli, extraOptions, fileName, "--native")(cwd = root)
        expect(output == message)

        // --command prints the command running the (now cached) binary instead
        val commandOutput =
          stableStdoutOf(TestUtil.cli, extraOptions, fileName, "--native", "--command")(cwd = root)
        val command      = commandOutput.linesIterator.toVector.filter(!_.startsWith("["))
        val actualOutput = stableStdoutOf(command)(cwd = root)
        expect(actualOutput == message)
      }
  }

  test("simple script native".sanity) {
    TestUtil.retryOnCi() {
      simpleNativeTests()
    }
  }

  def scalaNativeLtoTests(): Unit = {
    val fileName = "hello.sc"
    val message  = "Hello"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""//> using nativeLto full
           |println("$message")
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, fileName, "--native")(cwd = root)
      expect(output == message)
    }
  }

  test("scala native with lto optimisation") {
    TestUtil.retryOnCi()(scalaNativeLtoTests())
  }

  test("Resource embedding in Scala Native") {
    TestUtil.retryOnCi() {
      val projectDir       = "nativeres"
      val resourceContent  = "resource contents"
      val resourceFileName = "embeddedfile.txt"
      val inputs           = TestInputs(
        os.rel / projectDir / "main.scala" ->
          s"""|//> using platform scala-native
              |//> using resourceDir resources
              |
              |import java.nio.charset.StandardCharsets
              |import java.io.{BufferedReader, InputStreamReader}
              |
              |object Main {
              |  def main(args: Array[String]): Unit = {
              |    val inputStream = getClass().getResourceAsStream("/$resourceFileName")
              |    val nativeResourceText = new BufferedReader(
              |      new InputStreamReader(inputStream, StandardCharsets.UTF_8)
              |    ).readLine()
              |    println(nativeResourceText)
              |  }
              |}
              |""".stripMargin,
        os.rel / projectDir / "resources" / resourceFileName -> resourceContent
      )
      inputs.fromRoot { root =>
        val output = stableStdoutOf(TestUtil.cli, extraOptions, projectDir, "-q")(cwd = root)
        println(output)
        expect(output == resourceContent)
      }
    }
  }

  test("Scala Native C Files are correctly handled as a regular Input") {
    TestUtil.retryOnCi() {
      val projectDir      = "native-interop"
      val interopFileName = "bindings.c"
      val interopMsg      = "Hello C!"
      val inputs          = TestInputs(
        os.rel / projectDir / "main.scala" ->
          s"""|//> using platform scala-native
              |
              |import scala.scalanative.unsafe._
              |
              |@extern
              |object Bindings {
              |  @name("scalanative_print")
              |  def print(): Unit = extern
              |}
              |
              |object Main {
              |  def main(args: Array[String]): Unit = {
              |    Bindings.print()
              |  }
              |}
              |""".stripMargin,
        os.rel / projectDir / interopFileName ->
          s"""|#include <stdio.h>
              |
              |void scalanative_print() {
              |    printf("$interopMsg\\n");
              |}
              |""".stripMargin
      )
      inputs.fromRoot { root =>
        val output = stableStdoutOf(TestUtil.cli, extraOptions, projectDir, "-q")(cwd = root)
        expect(output == interopMsg)

        os.move(root / projectDir / interopFileName, root / projectDir / "bindings2.c")
        val output2 = stableStdoutOf(TestUtil.cli, extraOptions, projectDir, "-q")(cwd = root)

        // LLVM throws linking errors if scalanative_print is internally repeated.
        // This can happen if a file containing it will be removed/renamed in src,
        // but somehow those changes will not be reflected in the output directory,
        // causing symbols inside linked files to be doubled.
        // Because of that, the removed file should not be passed to linker,
        // otherwise this test will fail.
        expect(output2 == interopMsg)
      }
    }
  }

  if (scalaVersionArgs.isEmpty)
    test("Scala 3 in Scala Native") {
      TestUtil.retryOnCi() {
        val message  = "using Scala 3 Native"
        val fileName = "scala3native.scala"
        val inputs   = TestInputs(
          os.rel / fileName ->
            s"""import scala.scalanative.libc._
               |import scala.scalanative.unsafe._
               |
               |@main def main() =
               |  val message = "$message"
               |  Zone {
               |    stdio.printf(toCString(message))
               |  }
               |""".stripMargin
        )
        inputs.fromRoot { root =>
          val output =
            stableStdoutOf(TestUtil.cli, extraOptions, fileName, "--native", "-q")(cwd = root)
          expect(output == message)
        }
      }
    }

  def multipleScriptsNative(): Unit = {
    val message = "Hello"
    TestInputs(os.rel / "print.sc" ->
      simpleNativeScriptCode("messages.msg", m => s"toCString($m)"))
      .add(os.rel / "messages.sc" ->
        s"""def msg = "$message"
           |""".stripMargin)
      .fromRoot { root =>
        val output =
          stableStdoutOf(
            TestUtil.cli,
            extraOptions,
            "print.sc",
            "messages.sc",
            "--native"
          )(cwd = root)
        expect(output == message)
      }
  }

  test("Multiple scripts native") {
    TestUtil.retryOnCi()(multipleScriptsNative())
  }

  def directoryNative(): Unit = {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "dir" / "messages.sc" ->
        s"""def msg = "$message"
           |""".stripMargin,
      os.rel / "dir" / "print.sc" ->
        s"""import scala.scalanative.libc._
           |import scala.scalanative.unsafe._
           |
           |Zone { implicit z =>
           |   val io = StdioHelpers(stdio)
           |   io.printf(c"%s$platformNl", toCString(messages.msg))
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output =
        stableStdoutOf(
          TestUtil.cli,
          extraOptions,
          "dir",
          "--native",
          "--main-class",
          "print",
          "-q"
        )(cwd = root)
      expect(output == message)
    }
  }

  // TODO: make nice messages that the scenario is unsupported with 2.12
  if (actualScalaVersion.startsWith("2.13"))
    test("Directory native".scala213Sanity) {
      TestUtil.retryOnCi()(directoryNative())
    }

  defaultScalaVersionOnlyTest("help native") {
    val helpNativeOption  = "--help-native"
    val helpNative        = stableStdoutOf(TestUtil.cli, "run", helpNativeOption)(check = false)
    val lines             = removeAnsiColors(helpNative).linesIterator.toVector
    val nativeVersionHelp = lines.find(_.contains("--native-version")).getOrElse("")
    expect(nativeVersionHelp.contains(s"(${Constants.scalaNativeVersion} by default)"))
    expect(lines.exists(_.contains("Scala Native options")))
    expect(!lines.exists(_.contains("Scala.js options")))
  }

  test("Take into account interactive main class when caching binaries") {
    TestUtil.retryOnCi() {
      val inputs = TestInputs(
        os.rel / "Main1.scala" ->
          """package foo
            |
            |object Main1 {
            |  def main(args: Array[String]): Unit =
            |    println("Hello from Main1")
            |}
            |""".stripMargin,
        os.rel / "Main2.scala" ->
          """package foo
            |
            |object Main2 {
            |  def main(args: Array[String]): Unit =
            |    println("Hello from Main2")
            |}
            |""".stripMargin
      )
      inputs.fromRoot { root =>
        val configDir = root / "config"
        os.makeDir.all(configDir)
        if (!Properties.isWin)
          os.perms.set(configDir, "rwx------")
        val configEnv = Map("SCALA_CLI_CONFIG" -> (configDir / "config.json").toString)
        os.proc(TestUtil.cli, "config", "interactive", "true")
          .call(cwd = root, env = configEnv)
        val output1 = TestUtil.dropJvmLogLines(
          os.proc(TestUtil.cli, "run", "--native", ".", extraOptions)
            .call(cwd = root, env = configEnv ++ Seq("SCALA_CLI_INTERACTIVE_INPUTS" -> "foo.Main1"))
            .out.lines()
        ).last
        expect(output1 == "Hello from Main1")
        val output2 = TestUtil.dropJvmLogLines(
          os.proc(TestUtil.cli, "run", "--native", ".", extraOptions)
            .call(cwd = root, env = configEnv ++ Seq("SCALA_CLI_INTERACTIVE_INPUTS" -> "foo.Main2"))
            .out.lines()
        ).last
        expect(output2 == "Hello from Main2")
      }
    }
  }

  if (!actualScalaVersion.startsWith("2.12"))
    for {
      useDirectives <- Seq(true, false)
      titleStr = if (useDirectives) "with directives" else "with command line args"
      explicitNativeVersion <- {
        // an explicit version equal to the default one would just repeat the default case
        val explicitVersions =
          (if canUseScalaNative04 then
             Seq(Constants.scalaNativeVersion04, Constants.scalaNativeVersion05)
           else Seq(Constants.scalaNativeVersion05))
            .filter(_ != Constants.scalaNativeVersion)
        explicitVersions.map(Some(_)) :+ None
      }
      nativeVersionStr  = explicitNativeVersion.map(v => s"explicit: $v").getOrElse("default")
      nativeVersionOpts = explicitNativeVersion.toSeq.flatMap(v => Seq("--native-version", v))
      nativeVersionDirectiveStr =
        explicitNativeVersion
          .map(v => s"""//> using nativeVersion $v
                       |""".stripMargin)
          .getOrElse("")
      scalaToolkitVersion =
        if (explicitNativeVersion.contains(Constants.scalaNativeVersion04))
          Constants.toolkitVersionForNative04
        else "default"
      typelevelToolkitVersion = "default"
    } {
      // Typelevel toolkit 0.2.x is published for Scala Native 0.5+ only (no native0.4 artifacts).
      if (!explicitNativeVersion.contains(Constants.scalaNativeVersion04))
        test(
          s"native ($nativeVersionStr) & typelevel toolkit ($typelevelToolkitVersion) $titleStr"
        ) {
          TestUtil.retryOnCi() {
            val expectedMessage = "Hello"
            val cmdLineOpts     =
              if (useDirectives) Nil
              else Seq(
                "--toolkit",
                s"typelevel:$typelevelToolkitVersion",
                "--native"
              ) ++ nativeVersionOpts
            val directivesStr =
              if (useDirectives)
                s"""//> using toolkit typelevel:$typelevelToolkitVersion
                   |//> using platform native
                   |$nativeVersionDirectiveStr
                   |""".stripMargin
              else ""
            TestInputs(
              os.rel / "toolkit.scala" ->
                s"""$directivesStr
                   |import cats.effect._
                   |
                   |object Hello extends IOApp.Simple {
                   |  def run =  IO.println("$expectedMessage")
                   |}
                   |""".stripMargin
            ).fromRoot { root =>
              val result = os.proc(TestUtil.cli, "run", "toolkit.scala", cmdLineOpts, extraOptions)
                .call(cwd = root, stderr = os.Pipe, timeout = 5.minutes.toMillis)
              expect(TestUtil.stableStdout(result) == expectedMessage)
              if (
                explicitNativeVersion.isEmpty &&
                Version(Constants.scalaNativeVersion) >
                  Version(Constants.typelevelToolkitMaxScalaNative)
              ) {
                val err = result.err.trim()
                expect(
                  err.contains(
                    s"Scala Native default version ${Constants.scalaNativeVersion} is not supported in this build"
                  )
                )
                expect(err.contains(s"Using ${Constants.typelevelToolkitMaxScalaNative} instead."))
                expect(err.contains(
                  s"TypeLevel Toolkit ${Constants.typelevelToolkitVersion} does not support Scala Native ${Constants.scalaNativeVersion}"
                ))
              }
            }
          }
        }

      test(s"native ($nativeVersionStr) & scala toolkit ($scalaToolkitVersion) $titleStr") {
        TestUtil.retryOnCi() {
          val linkingOpts =
            if (explicitNativeVersion.contains(Constants.scalaNativeVersion04))
              TestUtil.scalaNative04LinkingOptions
            else Nil
          val cmdLineOpts =
            (if (useDirectives) Nil
             else Seq("--toolkit", scalaToolkitVersion, "--native") ++ nativeVersionOpts) ++
              linkingOpts
          val directivesStr =
            if (useDirectives)
              s"""//> using toolkit $scalaToolkitVersion
                 |//> using platform native
                 |$nativeVersionDirectiveStr
                 |""".stripMargin
            else ""
          TestInputs(
            os.rel / "toolkit.scala" ->
              s"""$directivesStr
                 |object Hello extends App {
                 |  println(os.pwd)
                 |}
                 |""".stripMargin
          ).fromRoot { root =>
            val result = os.proc(TestUtil.cli, "run", "toolkit.scala", cmdLineOpts, extraOptions)
              .call(cwd = root, stderr = os.Pipe)
            expect(os.Path(TestUtil.stableStdout(result)) == root)
            if (Constants.scalaNativeVersion != Constants.toolkiMaxScalaNative) {
              val err = result.err.trim()
              expect(
                err.contains(
                  s"Scala Native default version ${Constants.scalaNativeVersion} is not supported in this build"
                )
              )
              expect(err.contains(s"Using ${Constants.toolkiMaxScalaNative} instead."))
              expect(err.contains(
                s"Scala Toolkit does not support Scala Native ${Constants.scalaNativeVersion}"
              ))
            }
          }
        }
      }
    }

  for {
    expectedMultithreadingState <- Seq(true, false)
    // multithreading should be enabled by Scala Native by default
    setExplicitly <- if (expectedMultithreadingState) Seq(true, false) else Seq(true)
    // setting it to true with a directive is covered by the "false" directive case
    useDirective <-
      if (!setExplicitly || expectedMultithreadingState) Seq(false) else Seq(true, false)
    directive =
      if (useDirective && setExplicitly)
        s"//> using nativeMultithreading $expectedMultithreadingState"
      else ""
    cliOptions =
      if (!useDirective && setExplicitly)
        Seq(s"--native-multithreading=$expectedMultithreadingState")
      else Nil
    testDescriptionString = useDirective -> setExplicitly match {
      case (_, false)    => "(implicitly)"
      case (true, true)  => "with directive"
      case (false, true) => "with command line option"
    }
  }
    test(
      s"Scala Native multithreading set to $expectedMultithreadingState $testDescriptionString"
    ) {
      TestUtil.retryOnCi() {
        val fileName       = "multithreading.sc"
        val expectedOutput = "42"
        val threadSleep    = "100"
        val threadAwait    = "2.seconds"
        val inputs         = TestInputs(
          os.rel / fileName ->
            s"""$directive
               |import scala.concurrent._
               |import scala.concurrent.duration._
               |import ExecutionContext.Implicits.global
               |val promise = Promise[Int]()
               |val thread = new Thread(new Runnable {
               |    def run(): Unit = {
               |      Thread.sleep($threadSleep)
               |      promise.success($expectedOutput)
               |    }
               |  })
               |thread.start()
               |val result = Await.result(promise.future, $threadAwait)
               |println(result)
               |""".stripMargin
        )
        inputs.fromRoot { root =>
          val r = os.proc(TestUtil.cli, extraOptions, fileName, "--native", cliOptions)
            .call(
              cwd = root,
              stderr = os.Pipe,
              check = expectedMultithreadingState,
              timeout = 5.minutes.toMillis
            )
          if (!expectedMultithreadingState) expect(r.exitCode == 1)
          else {
            expect(r.exitCode == 0)
            expect(TestUtil.stableStdout(r) == expectedOutput)
          }
          val outputMultithreadingState =
            if setExplicitly then expectedMultithreadingState.toString else "detect"
          expect(r.err.trim().contains(s"multithreadingEnabled=$outputMultithreadingState"))
        }
      }
    }
}
