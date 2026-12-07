package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import java.io.File

import scala.cli.integration.TestUtil.{normalizeConsoleOutput, stableStdoutOf}
import scala.util.Properties

trait RunScriptTestDefinitions { this: RunTestDefinitions =>
  def simpleScriptTest(
    ignoreErrors: Boolean = false,
    extraArgs: Seq[String] = Nil,
    alsoVerbose: Boolean = false
  ): Unit = {
    val fileName = "simple.sc"
    val message  = "Hello"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""val msg = "$message"
           |println(msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, extraArgs, fileName)(cwd = root)
      if (!ignoreErrors)
        expect(output == message)
      if (alsoVerbose) {
        val verboseOutput =
          stableStdoutOf(TestUtil.cli, extraOptions, extraArgs, "-v", fileName)(cwd = root)
        if (!ignoreErrors)
          expect(verboseOutput == message)
      }
    }
  }

  test("simple script, and with verbosity".ltsSanity) {
    simpleScriptTest(alsoVerbose = true)
  }

  test("exclude directive in a script") {
    val message = "Hello from script"
    val inputs  = TestInputs(
      os.rel / "main.sc" ->
        s"""//> using exclude Other.scala
           |println("$message")
           |""".stripMargin,
      os.rel / "Other.scala" ->
        """object Other {
          |  val x: Int = "this would not compile"
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, "main.sc", "Other.scala")(cwd = root)
      expect(output == message)
    }
  }

  test("Multiple scripts") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "messages.sc" ->
        s"""def msg = "$message"
           |""".stripMargin,
      os.rel / "print.sc" ->
        s"""println(messages.msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, "print.sc", "messages.sc")(cwd = root)
      expect(output == message)
      expect(
        !output.contains("Script file named 'main.sc' detected, keep in mind that accessing it")
      )
    }
  }

  test("main.sc is not a special case") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "main.sc" ->
        s"""println("$message")
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, "main.sc")(cwd = root)
      expect(output == message)
    }
  }

  test("main.sc has an object with a main method") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "main.sc" ->
        s"""|
            |object Main {
            |  def main(args: Array[String]): Unit = println("$message")
            |}
            |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, "main.sc")(cwd = root)
      expect(output == message)
    }
  }

  if actualScalaVersion.startsWith("3") then
    test("script with main method and tuple comparison in if condition") {
      val message = "Hello"
      val inputs  = TestInputs(
        os.rel / "testScript.sc" ->
          s"""|object MainNeverCalled {
              |  def main(args: Array[String]): Unit = {
              |    printf("$message\\n")
              |    val pair = ("", "")
              |    val (a, b) = pair
              |    if (a, b) == pair then println("yo")
              |  }
              |}
              |""".stripMargin
      )
      inputs.fromRoot { root =>
        val output = stableStdoutOf(TestUtil.cli, extraOptions, "testScript.sc")(cwd = root)
        expect(output.contains(message))
      }
    }

  test("main.sc has an object that extends App") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "main.sc" ->
        s"""|
            |object Main extends App{
            |   println("$message")
            |}
            |
            |object Other {}
            |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, "main.sc")(cwd = root)
      expect(output == message)
    }
  }

  test("main.sc has an object with a main method and an object wrapper") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "main.sc" ->
        s"""|//> using objectWrapper
            |object Main {
            |  def main(args: Array[String]): Unit = println("$message")
            |}
            |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, "--power", "main.sc")(cwd = root)
      expect(output == message)
    }
  }

  test("main.sc has multiple main methods") {
    val inputs = TestInputs(
      os.rel / "main.sc" ->
        s"""|//> using objectWrapper
            |object Main {
            |  def main(args: Array[String]): Unit = println("1")
            |}
            |object AnotherMain {
            |  def main(args: Array[String]): Unit = println("2")
            |}
            |""".stripMargin
    )
    inputs.fromRoot { root =>
      val result = os.proc(TestUtil.cli, extraOptions, "--power", "main.sc").call(
        cwd = root,
        stderr = os.Pipe
      )
      val output = TestUtil.stableStdout(result)
      val err    = result.err.trim()
      expect(output == "")
      expect(err.contains(
        "Only a single main is allowed within scripts. Multiple main classes were found in the script: Main, AnotherMain"
      ))
    }
  }
  test("main.sc has multiple main methods and top-level definitions") {
    val inputs = TestInputs(
      os.rel / "main.sc" ->
        s"""|//> using objectWrapper
            |object Main {
            |  def main(args: Array[String]): Unit = println("1")
            |}
            |object AnotherMain {
            |  def main(args: Array[String]): Unit = println("2")
            |}
            |
            |println("3")
            |""".stripMargin
    )
    inputs.fromRoot { root =>
      val result = os.proc(TestUtil.cli, extraOptions, "--power", "main.sc").call(
        cwd = root,
        stderr = os.Pipe
      )
      val output = TestUtil.stableStdout(result)
      val err    = result.err.trim()
      expect(output == "3")
      expect(err.contains(
        "Only a single main is allowed within scripts. Multiple main classes were found in the script: Main, AnotherMain"
      ))
      expect(err.contains(
        "Script contains objects with main methods and top-level statements, only the latter will be run."
      ))
    }
  }

  test("main.sc has both an object with a main method as well as top-level definitions") {
    val message1 = "Hello"
    val message2 = "Another hello"
    val inputs   = TestInputs(
      os.rel / "main.sc" ->
        s"""|object Main {
            |  def main(args: Array[String]): Unit = println("$message1")
            |}
            |println("$message2")
            |""".stripMargin
    )
    inputs.fromRoot { root =>
      val result = os.proc(TestUtil.cli, extraOptions, "main.sc").call(
        cwd = root,
        stderr = os.Pipe
      )
      val output = TestUtil.stableStdout(result)
      val err    = result.err.trim()
      expect(output == message2)
      expect(err.contains(
        "Script contains objects with main methods and top-level statements, only the latter will be run."
      ))
      expect(output == message2)
    }
  }

  test(
    "main.sc has both an object with a main method and an object wrapper as well as top-level calls"
  ) {
    val message1 = "Hello"
    val message2 = "Another hello"
    val inputs   = TestInputs(
      os.rel / "main.sc" ->
        s"""|//> using objectWrapper
            |object Main {
            |  def main(args: Array[String]): Unit = println("$message1")
            |}
            |println("$message2")
            |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, "--power", "main.sc")(cwd = root)
      expect(output == message2)
    }
  }
  if (actualScalaVersion.startsWith("3"))
    test("use method from main.sc file") {
      val message = "Hello"
      val inputs  = TestInputs(
        os.rel / "message.sc" ->
          s"""println(main.msg)
             |""".stripMargin,
        os.rel / "main.sc" ->
          s"""def msg = "$message"
             |""".stripMargin
      )
      inputs.fromRoot { root =>
        val output = stableStdoutOf(TestUtil.cli, extraOptions, "message.sc", "main.sc")(cwd = root)
        expect(output == message)
        expect(
          !output.contains("Script file named 'main.sc' detected, keep in mind that accessing it")
        )
      }
    }
  else
    test("warn when main.sc file is used together with other scripts".scala2Sanity) {
      val message = "Hello"
      val inputs  = TestInputs(
        os.rel / "message.sc" ->
          s"""println(main.msg)
             |""".stripMargin,
        os.rel / "main.sc" ->
          s"""def msg = "$message"
             |""".stripMargin
      )
      inputs.fromRoot { root =>
        val res = os.proc(TestUtil.cli, extraOptions, "message.sc", "main.sc")
          .call(cwd = root, check = false, mergeErrIntoOut = true)

        expect(res.exitCode == 1)
        val output = TestUtil.stableStdout(res)
        expect(
          output.contains("Script file named 'main.sc' detected, keep in mind that accessing it")
        )
      }
    }

  test("Directory") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "dir" / "messages.sc" ->
        s"""def msg = "$message"
           |""".stripMargin,
      os.rel / "dir" / "print.sc" ->
        s"""println(messages.msg)
           |""".stripMargin
    )

    val mainClassName = if (actualScalaVersion.startsWith("3")) "print_sc" else "print"
    inputs.fromRoot { root =>
      val output =
        stableStdoutOf(TestUtil.cli, extraOptions, "dir", "--main-class", mainClassName)(cwd = root)
      expect(output == message)
    }
  }

  test("sub-directory") {
    val fileName          = "script.sc"
    val expectedClassName =
      if (actualScalaVersion.startsWith("3."))
        fileName.stripSuffix(".sc") + "$_"
      else
        fileName.stripSuffix(".sc") + "$"
    val scriptPath = os.rel / "something" / fileName
    val inputs     = TestInputs(
      scriptPath ->
        s"""println(getClass.getName)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, scriptPath.toString)(cwd = root)
      expect(output == expectedClassName)
    }
  }

  test("sub-directory and script") {
    val fileName          = "script.sc"
    val expectedClassName =
      if (actualScalaVersion.startsWith("3."))
        fileName.stripSuffix(".sc") + "$_"
      else
        fileName.stripSuffix(".sc") + "$"
    val scriptPath = os.rel / "something" / fileName
    val inputs     = TestInputs(
      os.rel / "dir" / "Messages.scala" ->
        s"""object Messages {
           |  def msg = "Hello"
           |}
           |""".stripMargin,
      os.rel / "dir" / "Print.scala" ->
        s"""object Print {
           |  def main(args: Array[String]): Unit =
           |    println(Messages.msg)
           |}
           |""".stripMargin,
      scriptPath ->
        s"""println(getClass.getName)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output =
        stableStdoutOf(TestUtil.cli, extraOptions, "dir", scriptPath.toString)(cwd = root)
      expect(output == expectedClassName)
    }
  }

  def stackTraceInScriptScala2(): Unit = {
    val inputs = TestInputs(
      os.rel / "throws.sc" ->
        s"""def something(): String =
           |  sys.error("nope")
           |try something()
           |catch {
           |  case e: Exception =>
           |    throw new Exception("Caught exception during processing", e)
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val cmd = Seq[os.Shellable](
        TestUtil.cli,
        "run",
        extraOptions,
        ".",
        "--java-prop",
        "scala.colored-stack-traces=false"
      )
      val res            = os.proc(cmd).call(cwd = root, check = false, mergeErrIntoOut = true)
      val output         = TestUtil.dropJvmLogLines(res.out.lines())
      val exceptionLines = output.dropWhile(!_.startsWith("Exception in thread "))
      val tab            = "\t"
      val expectedLines  =
        if (actualScalaVersion.startsWith("2.12."))
          s"""Exception in thread "main" java.lang.Exception: Caught exception during processing
             |${tab}at throws$$.delayedEndpoint$$throws$$1(throws.sc:6)
             |${tab}at throws$$delayedInit$$body.apply(throws.sc:65534)
             |${tab}at scala.Function0.apply$$mcV$$sp(Function0.scala:39)
             |${tab}at scala.Function0.apply$$mcV$$sp$$(Function0.scala:39)
             |${tab}at scala.runtime.AbstractFunction0.apply$$mcV$$sp(AbstractFunction0.scala:17)
             |${tab}at scala.App.$$anonfun$$main$$1$$adapted(App.scala:80)
             |${tab}at scala.collection.immutable.List.foreach(List.scala:431)
             |${tab}at scala.App.main(App.scala:80)
             |${tab}at scala.App.main$$(App.scala:78)
             |${tab}at throws$$.main(throws.sc:65534)
             |${tab}at throws.main(throws.sc)
             |Caused by: java.lang.RuntimeException: nope
             |${tab}at scala.sys.package$$.error(package.scala:30)
             |${tab}at throws$$.something(throws.sc:2)
             |${tab}at throws$$.delayedEndpoint$$throws$$1(throws.sc:3)
             |$tab... 10 more""".stripMargin.linesIterator.toVector
        else if (
          actualScalaVersion.coursierVersion >= "2.13.13".coursierVersion &&
          actualScalaVersion.coursierVersion < "2.13.17".coursierVersion
        )
          s"""Exception in thread "main" java.lang.Exception: Caught exception during processing
             |${tab}at throws$$.delayedEndpoint$$throws$$1(throws.sc:6)
             |${tab}at throws$$delayedInit$$body.apply(throws.sc:65534)
             |${tab}at scala.Function0.apply$$mcV$$sp(Function0.scala:42)
             |${tab}at scala.Function0.apply$$mcV$$sp$$(Function0.scala:42)
             |${tab}at scala.runtime.AbstractFunction0.apply$$mcV$$sp(AbstractFunction0.scala:17)
             |${tab}at scala.App.$$anonfun$$main$$1(App.scala:98)
             |${tab}at scala.App.$$anonfun$$main$$1$$adapted(App.scala:98)
             |${tab}at scala.collection.IterableOnceOps.foreach(IterableOnce.scala:619)
             |${tab}at scala.collection.IterableOnceOps.foreach$$(IterableOnce.scala:617)
             |${tab}at scala.collection.AbstractIterable.foreach(Iterable.scala:935)
             |${tab}at scala.App.main(App.scala:98)
             |${tab}at scala.App.main$$(App.scala:96)
             |${tab}at throws$$.main(throws.sc:65534)
             |${tab}at throws.main(throws.sc)
             |Caused by: java.lang.RuntimeException: nope
             |${tab}at scala.sys.package$$.error(package.scala:27)
             |${tab}at throws$$.something(throws.sc:2)
             |${tab}at throws$$.delayedEndpoint$$throws$$1(throws.sc:3)
             |$tab... 13 more
             |""".stripMargin.linesIterator.toVector
        else if (actualScalaVersion.coursierVersion >= "2.13.17".coursierVersion)
          s"""Exception in thread "main" java.lang.Exception: Caught exception during processing
             |${tab}at throws$$.delayedEndpoint$$throws$$1(throws.sc:6)
             |${tab}at throws$$delayedInit$$body.apply(throws.sc:65534)
             |${tab}at scala.Function0.apply$$mcV$$sp(Function0.scala:42)
             |${tab}at scala.Function0.apply$$mcV$$sp$$(Function0.scala:42)
             |${tab}at scala.runtime.AbstractFunction0.apply$$mcV$$sp(AbstractFunction0.scala:17)
             |${tab}at scala.App.$$anonfun$$main$$1(App.scala:98)
             |${tab}at scala.App.$$anonfun$$main$$1$$adapted(App.scala:98)
             |${tab}at scala.collection.IterableOnceOps.foreach(IterableOnce.scala:630)
             |${tab}at scala.collection.IterableOnceOps.foreach$$(IterableOnce.scala:628)
             |${tab}at scala.collection.AbstractIterable.foreach(Iterable.scala:936)
             |${tab}at scala.App.main(App.scala:98)
             |${tab}at scala.App.main$$(App.scala:96)
             |${tab}at throws$$.main(throws.sc:65534)
             |${tab}at throws.main(throws.sc)
             |Caused by: java.lang.RuntimeException: nope
             |${tab}at scala.sys.package$$.error(package.scala:27)
             |${tab}at throws$$.something(throws.sc:2)
             |${tab}at throws$$.delayedEndpoint$$throws$$1(throws.sc:3)
             |$tab... 13 more
             |""".stripMargin.linesIterator.toVector
        else
          s"""Exception in thread "main" java.lang.Exception: Caught exception during processing
             |${tab}at throws$$.delayedEndpoint$$throws$$1(throws.sc:6)
             |${tab}at throws$$delayedInit$$body.apply(throws.sc:65534)
             |${tab}at scala.Function0.apply$$mcV$$sp(Function0.scala:42)
             |${tab}at scala.Function0.apply$$mcV$$sp$$(Function0.scala:42)
             |${tab}at scala.runtime.AbstractFunction0.apply$$mcV$$sp(AbstractFunction0.scala:17)
             |${tab}at scala.App.$$anonfun$$main$$1(App.scala:98)
             |${tab}at scala.App.$$anonfun$$main$$1$$adapted(App.scala:98)
             |${tab}at scala.collection.IterableOnceOps.foreach(IterableOnce.scala:576)
             |${tab}at scala.collection.IterableOnceOps.foreach$$(IterableOnce.scala:574)
             |${tab}at scala.collection.AbstractIterable.foreach(Iterable.scala:933)
             |${tab}at scala.App.main(App.scala:98)
             |${tab}at scala.App.main$$(App.scala:96)
             |${tab}at throws$$.main(throws.sc:65534)
             |${tab}at throws.main(throws.sc)
             |Caused by: java.lang.RuntimeException: nope
             |${tab}at scala.sys.package$$.error(package.scala:27)
             |${tab}at throws$$.something(throws.sc:2)
             |${tab}at throws$$.delayedEndpoint$$throws$$1(throws.sc:3)
             |$tab... 13 more
             |""".stripMargin.linesIterator.toVector
      if (exceptionLines != expectedLines) {
        println(exceptionLines.mkString("\n"))
        println(expectedLines)
      }
      assert(
        exceptionLines.length == expectedLines.length,
        clues(output, exceptionLines.length, expectedLines.length)
      )
      for (i <- exceptionLines.indices)
        assert(
          exceptionLines(i) == expectedLines(i),
          clues(output, exceptionLines(i), expectedLines(i))
        )
    }
  }

  if (actualScalaVersion.startsWith("2."))
    test("stack traces in script".scala2Sanity) {
      stackTraceInScriptScala2()
    }

  def scriptStackTraceScala3(): Unit = {
    val inputs = TestInputs(
      os.rel / "throws.sc" ->
        s"""def something(): String =
           |  val message = "nope"
           |  sys.error(message)
           |
           |try something()
           |catch {
           |  case e: Exception =>
           |    throw new Exception("Caught exception during processing", e)
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val cmd = Seq[os.Shellable](
        TestUtil.cli,
        "run",
        extraOptions,
        "."
      )
      val res    = os.proc(cmd).call(cwd = root, check = false, mergeErrIntoOut = true)
      val output = TestUtil.dropJvmLogLines(res.out.lines()).toVector
      val exceptionLines: Vector[String] = output
        .map(stripAnsi)
        .dropWhile(!_.startsWith("Exception in thread "))
      val tab = "\t"

      val (caughtLines, causedLines) = exceptionLines.span(!_.startsWith("Caused by:"))

      assert(caughtLines.length > 1)
      assert(caughtLines.contains(s"${tab}at throws$$_.<init>(throws.sc:8)"), clues(caughtLines))

      assert(causedLines.length > 1)
      assert(
        causedLines.contains(s"Caused by: java.lang.RuntimeException: nope") &&
        causedLines.contains(s"${tab}at throws$$_.something(throws.sc:3)") &&
        causedLines.contains(s"${tab}at throws$$_.<init>(throws.sc:5)"),
        clues(causedLines)
      )
    }
  }

  if (actualScalaVersion.startsWith("3."))
    test("stack traces in script in Scala 3") {
      scriptStackTraceScala3()
    }

  test("pick .scala main class over in-context scripts") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """object Hello extends App {
          |  println(s"Hello ${scripts.`Script-1`.world}")
          |}
          |""".stripMargin,
      os.rel / "scripts" / "Script-1.sc" -> """def world: String = "world"""".stripMargin
    )
    inputs.fromRoot { root =>
      val res = stableStdoutOf(TestUtil.cli, "run", extraOptions, ".")(cwd = root)
      expect(res == "Hello world")
    }
  }

  defaultScalaVersionOnlyTest("interconnection between scripts") {
    val inputs = TestInputs(
      os.rel / "f.sc"     -> "def f(x: String) = println(x + x + x)",
      os.rel / "main0.sc" -> "f.f(args(0))"
    )
    inputs.fromRoot { root =>
      val p   = stableStdoutOf(TestUtil.cli, "main0.sc", "f.sc", "--", "20")(cwd = root)
      val res = p
      expect(res == "202020")
    }
  }
  defaultScalaVersionOnlyTest("CLI args passed to script") {
    val inputs = TestInputs(os.rel / "f.sc" -> "println(args(0))")
    inputs.fromRoot { root =>
      val p = stableStdoutOf(TestUtil.cli, "f.sc", "--", "16")(cwd = root)
      expect(p == "16")
    }
  }
  defaultScalaVersionOnlyTest("print the name of script") {
    val inputs = TestInputs(os.rel / "hello.sc" -> "println(scriptPath)")
    inputs.fromRoot { root =>
      val p = stableStdoutOf(TestUtil.cli, "hello.sc")(cwd = root)
      expect(p == "hello.sc")
    }
  }
  defaultScalaVersionOnlyTest("print the name of nested script") {
    val inputs = TestInputs(os.rel / "dir" / "hello.sc" -> "println(scriptPath)")
    inputs.fromRoot { root =>
      val p = stableStdoutOf(TestUtil.cli, "dir/hello.sc")(cwd = root)
      expect(p == "dir/hello.sc")
    }
  }

  if (!Properties.isWin)
    test("CLI args passed to shebang script") {
      val inputs = TestInputs(
        os.rel / "f.sc" ->
          s"""|#!/usr/bin/env -S ${TestUtil.cli.mkString(" ")} shebang -S 2.13
              |//> using scala $actualScalaVersion
              |println(args.toList)""".stripMargin
      )
      inputs.fromRoot { root =>
        os.perms.set(root / "f.sc", os.PermSet.fromString("rwx------"))
        val p = stableStdoutOf("./f.sc", "1", "2", "3", "-v")(cwd = root)
        expect(p == "List(1, 2, 3, -v)")
      }
    }

  test("script file with shebang header and no extension run with scala-cli") {
    val expected   = "success"
    val scriptName = "scriptWithShebang"
    val inputs     = TestInputs(
      os.rel / scriptName ->
        s"""|#!/usr/bin/env -S ${TestUtil.cli.mkString(" ")} shebang
            |//> using scala $actualScalaVersion
            |println(s"$expected")""".stripMargin
    )
    val cmd = TestUtil.cli ++ Seq(scriptName)
    inputs.fromRoot { root =>
      val actual = stableStdoutOf(cmd)(cwd = root)
      expect(actual == expected)
    }
  }

  test("script file with shebang header and no extension run with scala-cli shebang") {
    val inputs = TestInputs(
      os.rel / "script-with-shebang" ->
        s"""|#!/usr/bin/env -S ${TestUtil.cli.mkString(" ")} shebang -S 2.13
            |//> using scala $actualScalaVersion
            |println(args.toList)""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = if (!Properties.isWin) {
        os.perms.set(root / "script-with-shebang", os.PermSet.fromString("rwx------"))
        stableStdoutOf("./script-with-shebang", "1", "2", "3", "-v")(cwd = root)
      }
      else
        stableStdoutOf(
          TestUtil.cli,
          "shebang",
          "script-with-shebang",
          "1",
          "2",
          "3",
          "-v"
        )(cwd = root)
      expect(output == "List(1, 2, 3, -v)")
    }
  }
  test("script file with NO shebang header and no extension run with scala-cli shebang") {
    val inputs = TestInputs(
      os.rel / "script-no-shebang" ->
        s"""//> using scala $actualScalaVersion
           |println(args.toList)""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = if (!Properties.isWin) {
        os.perms.set(root / "script-no-shebang", os.PermSet.fromString("rwx------"))
        os.proc(TestUtil.cli, "shebang", "script-no-shebang", "1", "2", "3", "-v")
          .call(cwd = root, check = false, stderr = os.Pipe).err.trim()
      }
      else
        os.proc(TestUtil.cli, "shebang", "script-no-shebang", "1", "2", "3", "-v")
          .call(cwd = root, check = false, stderr = os.Pipe).err.trim()

      expect(output.contains(
        "unrecognized source type (expected .scala or .sc extension, or a directory)"
      ))

      if (TestUtil.isShebangCapableShell)
        expect(output.contains("shebang header"))
    }
  }

  test("shebang run does not produce update-dependency warnings") {
    val dependencyOsLib = "com.lihaoyi::os-lib:0.7.8"

    val inputs = TestInputs(
      os.rel / "script.sc" ->
        s"""//> using scala $actualScalaVersion
           |//> using dep $dependencyOsLib
           |
           |println(args.toList)""".stripMargin
    )
    inputs.fromRoot { root =>
      val proc = os.proc(TestUtil.cli, "shebang", "script.sc", "1", "2", "3", "-v")
        .call(cwd = root, mergeErrIntoOut = true)

      expect(!proc.out.text().contains("[hint] \"os-lib is outdated"))
    }
  }

  if (actualScalaVersion.startsWith("3.")) {
    test("no deadlock when running background threads") {
      val inputs = TestInputs(
        os.rel / "script.sc" ->
          s"""//> using scala $actualScalaVersion
             |
             |import scala.concurrent.{Await, ExecutionContext, ExecutionContextExecutor, Future}
             |import scala.concurrent.duration._
             |
             |implicit val ec: ExecutionContextExecutor = ExecutionContext.global
             |
             |val future =
             |  for {
             |    message <- Future("Hello world")
             |    _ <- Future(println(message))
             |  } yield ()
             |
             |Await.ready(future, Duration(5, SECONDS))
             |""".stripMargin
      )
      inputs.fromRoot { root =>
        os.proc(TestUtil.cli, "script.sc")
          .call(cwd = root, mergeErrIntoOut = true)
      }
    }

    defaultScalaVersionOnlyTest("user readable error when @main is used") {
      val inputs = TestInputs(
        os.rel / "script.sc" ->
          s"""//> using dep com.lihaoyi::os-lib:${Constants.osLibVersion}
             |/*ignore this while regexing*/ @main def main(args: Strings*): Unit = println("Hello")
             |""".stripMargin
      )
      inputs.fromRoot { root =>
        val res = os.proc(TestUtil.cli, "script.sc")
          .call(cwd = root, mergeErrIntoOut = true, check = false, stdout = os.Pipe)

        val outputNormalized: String = normalizeConsoleOutput(res.out.text())

        expect(outputNormalized.contains("Not found: type Strings"))
        expect(outputNormalized.contains(
          "[warn]  Annotation @main in .sc scripts is not supported, use .scala format instead"
        ))

        val snippetRes = os.proc(
          TestUtil.cli,
          "--script-snippet",
          """@main def main(args: Strings*): Unit = println("Hello")"""
        )
          .call(cwd = root, mergeErrIntoOut = true, check = false, stdout = os.Pipe)

        val snippetOutputNormalized: String = normalizeConsoleOutput(snippetRes.out.text())

        expect(snippetOutputNormalized.contains("Not found: type Strings"))
        expect(snippetOutputNormalized.contains(
          "[warn]  Annotation @main in .sc scripts is not supported, use .scala format instead"
        ))

        val noBloopRes = os.proc(TestUtil.cli, "--server=false", "script.sc")
          .call(cwd = root, mergeErrIntoOut = true, check = false, stdout = os.Pipe)

        val noBloopOutputNormalized: String = normalizeConsoleOutput(noBloopRes.out.text())

        expect(noBloopOutputNormalized.contains(
          "[warn]  Annotation @main in .sc scripts is not supported"
        ))

        val scala2Res = os.proc(TestUtil.cli, "--server=false", "script.sc", "-S", "2")
          .call(cwd = root, mergeErrIntoOut = true, check = false, stdout = os.Pipe)

        val scala2OutputNormalized: String = normalizeConsoleOutput(scala2Res.out.text())

        expect(scala2OutputNormalized.contains(
          "[warn]  Annotation @main in .sc scripts is not supported, it will be ignored, use .scala format instead"
        ))
      }
    }

    defaultScalaVersionOnlyTest("@main error unchanged in .scala") {
      val inputs = TestInputs(
        os.rel / "main.scala" ->
          """class Main {
            | @main def main(args: String*): Unit = println("Hello")
            |}
            |""".stripMargin,
        os.rel / "script.sc" ->
          """@main def main(args: String*): Unit = println("Hello")"""
      )
      inputs.fromRoot { root =>
        val res = os.proc(TestUtil.cli, "main.scala")
          .call(cwd = root, mergeErrIntoOut = true, check = false)

        expect(!normalizeConsoleOutput(res.out.text())
          .contains("Annotation @main in .sc scripts is not supported"))

        val noBloopRes = os.proc(TestUtil.cli, "--server=false", "main.scala")
          .call(cwd = root, mergeErrIntoOut = true, check = false)

        expect(!normalizeConsoleOutput(noBloopRes.out.text())
          .contains("Annotation @main in .sc scripts is not supported"))

        val noBloopScalaSnippetRes = os.proc(
          TestUtil.cli,
          "--server=false",
          "--scala-snippet",
          "class Main { @main def main(args: Strings*): Unit = println(\"Hello\")}"
        )
          .call(cwd = root, mergeErrIntoOut = true, check = false)

        expect(!normalizeConsoleOutput(noBloopScalaSnippetRes.out.text())
          .contains("Annotation @main in .sc scripts is not supported"))
      }
    }
  }

  if (actualScalaVersion.startsWith("3"))
    for {
      useObjectWrapper <- Seq(true, false)
      wrapperType = if (useObjectWrapper) "object" else "class"
    }
      test(s"$wrapperType script wrapper satisfies strict compiler flags") {
        val expectedMessage      = "Hello"
        val sourceFileName       = "strictClassWrapper.sc"
        val versionDependentOpts =
          if (
            actualScalaVersion.coursierVersion >= "3.5.0".coursierVersion
            || actualScalaVersion.startsWith("3.5")
          )
            Seq("-Wsafe-init")
          else Seq("-Yno-experimental", "-Ysafe-init")
        val compilerOpts = Seq(
          "-Werror",
          "-Wnonunit-statement",
          "-Wunused:all",
          "-Wvalue-discard",
          "-deprecation",
          "-feature",
          "-language:strictEquality",
          "-new-syntax",
          "-old-syntax",
          "-unchecked",
          "-no-indent"
        ) ++ versionDependentOpts
        TestInputs(
          os.rel / sourceFileName ->
            s"""//> using options ${compilerOpts.mkString(" ")}
               |
               |println("$expectedMessage")
               |""".stripMargin
        )
          .fromRoot { root =>
            val wrapperOptions = if (useObjectWrapper) Seq("--power", "--object-wrapper") else Nil
            val r              = stableStdoutOf(
              TestUtil.cli,
              "run",
              sourceFileName,
              wrapperOptions,
              extraOptions
            )(cwd = root)
            expect(r == expectedMessage)
          }
      }

  if (actualScalaVersion.startsWith("2"))
    for {
      useObjectWrapper <- Seq(true, false)
      wrapperType = if (useObjectWrapper) "object" else "App"
    }
      test {
        val name = s"$wrapperType script wrapper satisfies strict compiler flags"
        if useObjectWrapper then name.scala2Sanity else munit.TestOptions(name)
      } {
        val expectedMessage = "Hello"
        val sourceFileName  = "strictClassWrapper.sc"
        val warningOptions  =
          if (actualScalaVersion.startsWith("2.13"))
            Seq("-Werror", "-Wdead-code", "-Wextra-implicit")
          else Seq("-Werror")
        TestInputs(
          os.rel / sourceFileName ->
            s"""//> using options ${warningOptions.mkString(" ")}
               |//> using options -deprecation -feature
               |//> using options -unchecked
               |
               |println("$expectedMessage")
               |""".stripMargin
        )
          .fromRoot { root =>
            val wrapperOptions = if (useObjectWrapper) Seq("--power", "--object-wrapper") else Nil
            val r              = stableStdoutOf(
              TestUtil.cli,
              "run",
              sourceFileName,
              wrapperOptions,
              extraOptions
            )(cwd = root)
            expect(r == expectedMessage)
          }
      }

  test("verify drive-relative JAVA_HOME works".windowsSanity) {
    TestUtil.retryOnCi() {
      val jvmIndex =
        if TestUtil.isJvmCli && !isScala38OrNewer then Constants.minimumLauncherJavaVersion
        else if isScala38OrNewer then Constants.defaultJvmVersion
        else 8
      val oldJavaHome =
        os.Path(
          stableStdoutOf(TestUtil.cs, "java-home", "--jvm", TestUtil.jvmId(jvmIndex))(),
          os.pwd
        )

      val dr = os.Path.driveRoot

      // forward slash is legal in `Windows`
      val javaHome = oldJavaHome.toString.replace('\\', '/')
      expect(javaHome.drop(dr.length).startsWith("/"))

      val sysPath: String = System.getenv("PATH").replace('\\', '/')
      val newPath: String = s"$javaHome/bin" + File.pathSeparator + sysPath

      val extraEnv = Map(
        "JAVA_HOME" -> oldJavaHome.toString,
        "PATH"      -> newPath
      )

      val inputs = TestInputs(
        os.rel / "script-with-shebang" ->
          s"""|#!/usr/bin/env -S ${TestUtil.cli.mkString(" ")} shebang -S 2.13
              |//> using scala $actualScalaVersion
              |println(args.toList)""".stripMargin
      )
      inputs.fromRoot { root =>
        printf(
          "TestUtil.cli: [%s]\njavaHome: [%s]\nnewPath: [%s]\n",
          TestUtil.cli,
          javaHome,
          newPath
        )
        val proc = if (!Properties.isWin) {
          os.perms.set(root / "script-with-shebang", os.PermSet.fromString("rwx------"))
          os.proc("./script-with-shebang", "1", "2", "3", "-v")
        }
        else
          os.proc(TestUtil.cli, "shebang", "script-with-shebang", "1", "2", "3", "-v")

        val output = TestUtil.stableStdout(proc.call(cwd = root, env = extraEnv))

        val expectedOutput = "List(1, 2, 3, -v)"

        expect(output == expectedOutput)
      }
    }
  }

}
