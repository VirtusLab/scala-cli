package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.TestUtil.{removeAnsiColors, stableStdoutOf}

trait RunScalaJsTestDefinitions { this: RunTestDefinitions =>
  def simpleJsTestOutput(extraArgs: String*): String = {
    val fileName = "simple.sc"
    val message  = "Hello"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |val msg = "$message"
           |console.log(msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output =
        stableStdoutOf(TestUtil.cli, extraOptions, fileName, "--js", extraArgs)(
          cwd = root,
          mergeErrIntoOut = true
        )
      expect(output.linesIterator.toSeq.last == message)
      output
    }
  }

  test("simple script JS".sanity) {
    simpleJsTestOutput()
  }

  test(s"simple script JS in fullLinkJS mode") {
    val output = simpleJsTestOutput("--js-mode", "fullLinkJS", "-v", "-v", "-v")
    expect(output.contains("--fullOpt"))

    expect(!output.contains("--fastOpt"))
    expect(!output.contains("--noOpt"))
  }

  test(s"simple script JS in fastLinkJS mode") {
    val output = simpleJsTestOutput("--js-mode", "fastLinkJS", "-v", "-v", "-v")
    expect(output.contains("--fastOpt"))

    expect(!output.contains("--fullOpt"))
    expect(!output.contains("--noOpt"))
  }

  test(s"simple script JS with noOpt") {
    val output = simpleJsTestOutput("--js-mode", "fullLinkJS", "--js-no-opt", "-v", "-v", "-v")
    expect(output.contains("--noOpt"))

    expect(!output.contains("--fastOpt"))
    expect(!output.contains("--fullOpt"))
  }

  test("without node on the PATH") {
    val fileName = "simple.sc"
    val message  = "Hello"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |val msg = "$message"
           |console.log(msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val thrown = os.proc(TestUtil.cli, extraOptions, fileName, "--js", "--server=false")
        .call(
          cwd = root,
          env = Map("PATH" -> "", "PATHEXT" -> ""),
          check = false,
          mergeErrIntoOut = true
        )
      val output = TestUtil.stableStdout(thrown)

      assert(thrown.exitCode == 1)
      assert(output.contains("Node was not found on the PATH"))
    }
  }

  test("JS arguments") {
    val inputs = TestInputs(
      os.rel / "simple.sc" ->
        s"""// FIXME Ideally, 'args' should contain 'argv' here out-of-the-box.
           |import scala.scalajs.js
           |import scala.scalajs.js.Dynamic.global
           |val process = global.require("process")
           |val argv = Option(process.argv)
           |  .filterNot(js.isUndefined)
           |  .map(_.asInstanceOf[js.Array[String]].drop(2).toSeq)
           |  .getOrElse(Nil)
           |val console = global.console
           |console.log(argv.mkString(" "))
           |""".stripMargin
    )
    val messageArgs = Seq("Hello", "foo")
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        extraOptions,
        ".",
        "--js",
        "--",
        messageArgs
      )(cwd = root)
      expect(output == messageArgs.mkString(" "))
    }
  }

  test("simple script JS command") {
    val fileName = "simple.sc"
    val message  = "Hello"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |val msg = "$message"
           |console.log(msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        extraOptions,
        fileName,
        "--js",
        "--command",
        "--scratch-dir",
        root / "stuff"
      )(cwd = root)
      val command      = output.linesIterator.toVector
      val actualOutput = stableStdoutOf(command)(cwd = root)
      expect(actualOutput.linesIterator.toSeq.last == message)
    }
  }

  test("esmodule import JS") {
    val fileName = "simple.sc"
    val message  = "Hello"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""//> using jsModuleKind es
           |import scala.scalajs.js
           |import scala.scalajs.js.annotation._
           |
           |@js.native
           |@JSImport("console", JSImport.Namespace)
           |object console extends js.Object {
           |  def log(msg: js.Any): Unit = js.native
           |}
           |
           |val msg = "$message"
           |console.log(msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, fileName, "--js")(cwd = root)
      expect(output == message)
    }
  }

  test("simple script JS via config file") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "simple.sc" ->
        s"""//> using platform scala-js
           |import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |val msg = "$message"
           |console.log(msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, ".")(cwd = root)
      expect(output == message)
    }
  }

  test("simple script JS via platform option") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "simple.sc" ->
        s"""//> using platform scala-native
           |import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |val msg = "$message"
           |console.log(msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, ".", "--platform", "js")(cwd = root)
      expect(output == message)
    }
  }

  test("Multiple scripts JS") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "messages.sc" ->
        s"""def msg = "$message"
           |""".stripMargin,
      os.rel / "print.sc" ->
        s"""import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |console.log(messages.msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        extraOptions,
        "print.sc",
        "messages.sc",
        "--js"
      )(cwd =
        root
      )
      expect(output == message)
    }
  }

  def jsDomTest(): Unit = {
    val inputs = TestInputs(
      os.rel / "JsDom.scala" ->
        s"""|//> using dep org.scala-js::scalajs-dom::2.1.0
            |
            |import org.scalajs.dom.document
            |
            |object JsDom extends App {
            |  val pSize = document.querySelectorAll("p")
            |  println("Hello from js dom")
            |}
            |""".stripMargin
    )
    inputs.fromRoot { root =>
      // install jsdom library
      // `npm init private` would download and run the third-party `create-private` initializer
      val npmPath = TestUtil.fromPath("npm").getOrElse("npm")
      os.proc(npmPath, "init", "-y").call(cwd = root)
      os.proc(npmPath, "install", "--no-audit", "--no-fund", s"jsdom@${Constants.jsdomVersion}")
        .call(cwd = root)

      val output = os.proc(TestUtil.cli, extraOptions, ".", "--js", "--js-dom")
        .call(cwd = root)
        .out.text()
      expect(output.contains("Hello from js dom"))
    }
  }

  if (TestUtil.isCI)
    test("Js DOM") {
      jsDomTest()
    }

  defaultScalaVersionOnlyTest("help js") {
    val helpJsOption  = "--help-js"
    val helpJs        = stableStdoutOf(TestUtil.cli, "run", helpJsOption)(check = false)
    val lines         = removeAnsiColors(helpJs).linesIterator.toVector
    val jsVersionHelp = lines.find(_.contains("--js-version")).getOrElse("")
    expect(jsVersionHelp.contains(s"(${Constants.scalaJsVersion} by default)"))
    expect(lines.exists(_.contains("Scala.js options")))
    expect(!lines.exists(_.contains("Scala Native options")))
  }

  test("Directory JS") {
    val message = "Hello"
    val inputs  = TestInputs(
      os.rel / "dir" / "messages.sc" ->
        s"""def msg = "$message"
           |""".stripMargin,
      os.rel / "dir" / "print.sc" ->
        s"""import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |console.log(messages.msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val mainClassName = if (actualScalaVersion.startsWith("3")) "print_sc" else "print"

      val output = stableStdoutOf(
        TestUtil.cli,
        extraOptions,
        "dir",
        "--js",
        "--main-class",
        mainClassName
      )(cwd = root)
      expect(output == message)
    }
  }
  test("set es version to scala-js-cli") {
    val inputs = TestInputs(
      os.rel / "run.sc" ->
        s"""//> using jsEsVersionStr es2018
           |
           |import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |console.log(\"\"\"(?m).\"\"\".r.findFirstIn("Hi").get)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(TestUtil.cli, extraOptions, "run.sc", "--js")(cwd = root)
      expect(output == "H")
    }
  }

  test("set es2022 version to scala-js-cli") {
    val inputs = TestInputs(
      os.rel / "run.sc" ->
        s"""//> using jsEsVersionStr es2022
           |
           |import scala.scalajs.js
           |val console = js.Dynamic.global.console
           |console.log("Hello from ES2022")
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val res = os.proc(TestUtil.cli, extraOptions, "run.sc", "--js")
        .call(cwd = root, stderr = os.Pipe)
      expect(TestUtil.stableStdout(res) == "Hello from ES2022")
      expect(!res.err.text().contains("unrecognized argument"))
    }
  }

  private val unrecognizedEsVersionMessage = "Unrecognized Scala.js ECMA Script version: esnext"

  test("fail on unrecognized jsEsVersion option") {
    val inputs = TestInputs(
      os.rel / "project.scala" -> """object Hello { def main(args: Array[String]): Unit = () }"""
    )
    inputs.fromRoot { root =>
      val res =
        os.proc(TestUtil.cli, "compile", extraOptions, ".", "--js", "--js-es-version", "esnext")
          .call(cwd = root, check = false, mergeErrIntoOut = true)
      expect(res.exitCode != 0)
      val output = res.out.text()
      expect(output.contains(unrecognizedEsVersionMessage))
      expect(output.contains("esYYYY"))
    }
  }

  test("fail on unrecognized jsEsVersion directive") {
    val inputs = TestInputs(
      os.rel / "project.scala" ->
        """//> using jsEsVersionStr esnext
          |object Hello { def main(args: Array[String]): Unit = () }
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val res = os.proc(TestUtil.cli, "compile", extraOptions, ".", "--js")
        .call(cwd = root, check = false, mergeErrIntoOut = true)
      expect(res.exitCode != 0)
      val output = res.out.text()
      expect(output.contains(unrecognizedEsVersionMessage))
      expect(output.contains("project.scala:1:"))
    }
  }

  test("Emit Wasm") {
    val outDir = "out"

    val inputs = TestInputs(
      os.rel / "run.scala" ->
        s"""//> using jsEmitWasm true
           |//> using jsModuleKind es
           |//> using jsModuleSplitStyleStr fewestmodules
           |
           |object Foo {
           |  def main(args: Array[String]): Unit = {
           |    println("Hello")
           |  }
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val absOutDir = root / outDir

      stableStdoutOf(
        TestUtil.cli,
        "--power",
        "package",
        "run.scala",
        "--js",
        "-o",
        absOutDir.toString(),
        "-f",
        extraOptions
      )(cwd = root)
      val path = absOutDir / "main.wasm"
      expect(os.exists(path))
    }
  }

  test("Run with --js-emit-wasm flag") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """object Hello {
          |  def main(args: Array[String]): Unit = println("Hello from WASM!")
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Hello.scala",
        "--js-emit-wasm",
        "--js-module-kind",
        "es",
        "--js-runtime",
        "node",
        extraOptions
      )(cwd = root)
      expect(output == "Hello from WASM!")
    }
  }

  test("Run with --js-emit-wasm uses Node.js by default") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """object Hello {
          |  def main(args: Array[String]): Unit = println("Hello default WASM!")
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Hello.scala",
        "--js-emit-wasm",
        "--js-module-kind",
        "es",
        extraOptions
      )(cwd = root)
      expect(output == "Hello default WASM!")
    }
  }

  // js.async/js.await support  was only introduced in Scala 3.8+ (earlier, linking fails with
  // "Referring to non-existent method scala.scalajs.js.package$.async").
  if isScala38OrNewer then
    test("Run Wasm with js.async/js.await via --js-wasm-jspi") {
      val inputs = TestInputs(
        os.rel / "Async.scala" ->
          """import scala.scalajs.js
            |
            |object Async {
            |  def main(args: Array[String]): Unit =
            |    js.async {
            |      val x = js.await(js.Promise.resolve[Int](21))
            |      println(s"JSPI ${x * 2}")
            |    }
            |}
            |""".stripMargin
      )
      inputs.fromRoot { root =>
        val output = os.proc(
          TestUtil.cli,
          "--power",
          "run",
          "Async.scala",
          "--js-emit-wasm",
          "--js-module-kind",
          "es",
          "--js-wasm-jspi",
          extraOptions
        ).call(cwd = root).out.trim()
        expect(output == "JSPI 42")
      }
    }

  test("Wasm without an ES module kind fails fast") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """object Hello {
          |  def main(args: Array[String]): Unit = println("nope")
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      // --js-emit-wasm without --js-module-kind es must be rejected with a clear message,
      // rather than silently overriding the module kind.
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Hello.scala",
        "--js-emit-wasm",
        extraOptions
      )(cwd = root, check = false, mergeErrIntoOut = true)
      expect(output.contains("Wasm output requires ES modules"))
    }
  }

  test("Run with //> using wasm directive") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """//> using wasm
          |//> using jsRuntime node
          |//> using jsModuleKind es
          |object Hello {
          |  def main(args: Array[String]): Unit = println("Hello from WASM directive!")
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Hello.scala",
        extraOptions
      )(cwd = root)
      expect(output == "Hello from WASM directive!")
    }
  }

  test("Wasm passes arguments to program") {
    // Scala.js always passes an empty Array[String] to main(args),
    // so we must read process.argv directly via JS interop.
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """import scala.scalajs.js
          |import scala.scalajs.js.Dynamic.global
          |object Hello {
          |  def main(args: Array[String]): Unit = {
          |    val argv = global.process.argv.asInstanceOf[js.Array[String]].drop(2).toSeq
          |    println(argv.mkString(" "))
          |  }
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Hello.scala",
        "--js-emit-wasm",
        "--js-module-kind",
        "es",
        "--js-runtime",
        "node",
        extraOptions,
        "--",
        "foo",
        "bar",
        "baz"
      )(cwd = root)
      expect(output == "foo bar baz")
    }
  }

  if (TestUtil.fromPath("deno").isDefined)
    test("Run Wasm with --js-runtime deno") {
      val inputs = TestInputs(
        os.rel / "Hello.scala" ->
          """object Hello {
            |  def main(args: Array[String]): Unit = println("Hello from Deno WASM!")
            |}
            |""".stripMargin
      )
      inputs.fromRoot { root =>
        val output = stableStdoutOf(
          TestUtil.cli,
          "--power",
          "run",
          "Hello.scala",
          "--js-emit-wasm",
          "--js-module-kind",
          "es",
          "--js-runtime",
          "deno",
          extraOptions
        )(cwd = root)
        expect(output == "Hello from Deno WASM!")
      }
    }

  if (TestUtil.fromPath("bun").isDefined)
    test("Run Wasm with --js-runtime bun") {
      val inputs = TestInputs(
        os.rel / "Hello.scala" ->
          """object Hello {
            |  def main(args: Array[String]): Unit = println("Hello from Bun WASM!")
            |}
            |""".stripMargin
      )
      inputs.fromRoot { root =>
        val output = stableStdoutOf(
          TestUtil.cli,
          "--power",
          "run",
          "Hello.scala",
          "--js-emit-wasm",
          "--js-module-kind",
          "es",
          "--js-runtime",
          "bun",
          extraOptions
        )(cwd = root)
        expect(output == "Hello from Bun WASM!")
      }
    }

  // A throwing program (unlike a plain println) exercises the Wasm exnref proposal, so this verifies
  // exception handling actually runs on deno/bun (the node case is covered by "Wasm exception
  // handling"). Scala CLI no longer injects any V8 flag; the CI runtimes have exnref enabled by default.
  def wasmExceptionHandlingTest(runtime: String): Unit = {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """object Hello {
          |  def riskyOp(x: Int): Int =
          |    if (x == 0) throw new IllegalArgumentException("zero!")
          |    else 100 / x
          |
          |  def main(args: Array[String]): Unit = {
          |    val caught = try riskyOp(0).toString catch { case e: Exception => s"caught: ${e.getMessage}" }
          |    println(caught)
          |  }
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Hello.scala",
        "--js-emit-wasm",
        "--js-module-kind",
        "es",
        "--js-runtime",
        runtime,
        extraOptions
      )(cwd = root)
      expect(output.linesIterator.toSeq.contains("caught: zero!"))
    }
  }

  if (TestUtil.fromPath("deno").isDefined)
    test("Wasm exception handling on deno") {
      wasmExceptionHandlingTest("deno")
    }

  if (TestUtil.fromPath("bun").isDefined)
    test("Wasm exception handling on bun") {
      wasmExceptionHandlingTest("bun")
    }

  test("Wasm multiple source files") {
    val inputs = TestInputs(
      os.rel / "Greeter.scala" ->
        """trait Greeter {
          |  def greet(name: String): String
          |}
          |
          |object EnthusiasticGreeter extends Greeter {
          |  def greet(name: String): String = s"Hello, $name!"
          |}
          |""".stripMargin,
      os.rel / "Main.scala" ->
        """object Main {
          |  def main(args: Array[String]): Unit = {
          |    println(EnthusiasticGreeter.greet("WASM"))
          |  }
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Main.scala",
        "Greeter.scala",
        "--js-emit-wasm",
        "--js-module-kind",
        "es",
        "--js-runtime",
        "node",
        extraOptions
      )(cwd = root)
      expect(output == "Hello, WASM!")
    }
  }

  test("Wasm exception handling") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """object Hello {
          |  def riskyOp(x: Int): Int =
          |    if (x == 0) throw new IllegalArgumentException("zero!")
          |    else 100 / x
          |
          |  def main(args: Array[String]): Unit = {
          |    val ok = try riskyOp(5).toString catch { case e: Exception => s"err: ${e.getMessage}" }
          |    val caught = try riskyOp(0).toString catch { case e: Exception => s"caught: ${e.getMessage}" }
          |    println(ok)
          |    println(caught)
          |  }
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Hello.scala",
        "--js-emit-wasm",
        "--js-module-kind",
        "es",
        "--js-runtime",
        "node",
        extraOptions
      )(cwd = root)
      val lines = output.linesIterator.toSeq
      expect(lines.contains("20"))
      expect(lines.contains("caught: zero!"))
    }
  }

  test("Wasm collections and higher-order functions") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        """object Hello {
          |  def fib(n: Int): Int = if (n <= 1) n else fib(n - 1) + fib(n - 2)
          |
          |  def main(args: Array[String]): Unit = {
          |    val fibs = (0 to 7).map(fib).toList
          |    println(fibs.mkString(", "))
          |    println(fibs.filter(_ % 2 == 0).sum)
          |    println(fibs.foldLeft(0)(_ + _))
          |  }
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val output = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "run",
        "Hello.scala",
        "--js-emit-wasm",
        "--js-module-kind",
        "es",
        "--js-runtime",
        "node",
        extraOptions
      )(cwd = root)
      val lines = output.linesIterator.toSeq
      expect(lines.contains("0, 1, 1, 2, 3, 5, 8, 13"))
      expect(lines.contains("10")) // 0 + 2 + 8 = 10
      expect(lines.contains("33")) // sum of first 8 fibs
    }
  }

  if (!actualScalaVersion.startsWith("2"))
    test("Wasm @main annotation (Scala 3)") {
      // Scala.js always passes empty args to main, so @main with parameters won't work.
      // Test @main without parameters instead.
      val inputs = TestInputs(
        os.rel / "Hello.scala" ->
          """@main def hello(): Unit =
            |  println("Hello, Scala3!")
            |""".stripMargin
      )
      inputs.fromRoot { root =>
        val output = stableStdoutOf(
          TestUtil.cli,
          "--power",
          "run",
          "Hello.scala",
          "--js-emit-wasm",
          "--js-module-kind",
          "es",
          "--js-runtime",
          "node",
          extraOptions
        )(cwd = root)
        expect(output == "Hello, Scala3!")
      }
    }

  defaultScalaVersionOnlyTest("remap imports directive") {
    val importmapFile = "importmap.json"
    val outDir        = "out"
    val fileName      = os.rel / "run.scala"

    val inputs = TestInputs(
      fileName ->
        s"""//> using jsEsModuleImportMap $importmapFile
           | //> using jsModuleKind es
           | //> using jsMode fastLinkJS
           | //> using platform js
           |
           |import scala.scalajs.js
           |import scala.scalajs.js.annotation.JSImport
           |import scala.scalajs.js.typedarray.Float64Array
           |
           |object Foo {
           |  def main(args: Array[String]): Unit = {
           |    println(Array(-10.0, 10.0, 10).mkString(", "))
           |    println(linspace(0, 10, 10).mkString(", "))
           |  }
           |}
           |
           |@js.native
           |@JSImport("@stdlib/linspace", JSImport.Default)
           |object linspace extends js.Object {
           |  def apply(start: Double, stop: Double, num: Int): Float64Array = js.native
           |}""".stripMargin,
      os.rel / importmapFile ->
        """{"imports": {"@stdlib/linspace": "https://cdn.skypack.dev/@stdlib/linspace"}}""".stripMargin
    )
    inputs.fromRoot { root =>
      val absOutDir = root / outDir
      val outFile   = absOutDir / "main.js"
      os.makeDir.all(absOutDir)
      stableStdoutOf(
        TestUtil.cli,
        "--power",
        "package",
        fileName,
        "--js",
        "--js-module-kind",
        "ESModule",
        "-o",
        outFile,
        "-f"
      )(cwd = root)
      expect(os.read(outFile).contains("https://cdn.skypack.dev/@stdlib/linspace"))
    }
  }

  defaultScalaVersionOnlyTest("remap imports directive error") {
    val fileName = os.rel / "run.scala"
    val notexist = "I_DONT_EXIST.json"
    val inputs   = TestInputs(
      fileName ->
        s"""//> using jsEsModuleImportMap $notexist
           | //> using jsModuleKind es
           | //> using jsMode fastLinkJS
           | //> using platform js
           |
           |import scala.scalajs.js
           |import scala.scalajs.js.annotation.JSImport
           |import scala.scalajs.js.typedarray.Float64Array
           |
           |object Foo {
           |  def main(args: Array[String]): Unit = {
           |    println(Array(-10.0, 10.0, 10).mkString(", "))
           |    println(linspace(0, 10, 10).mkString(", "))
           |  }
           |}
           |
           |@js.native
           |@JSImport("@stdlib/linspace", JSImport.Default)
           |object linspace extends js.Object {
           |  def apply(start: Double, stop: Double, num: Int): Float64Array = js.native
           |}""".stripMargin
    )
    inputs.fromRoot { root =>
      val absOutDir = root / "outDir"
      val outFile   = absOutDir / "main.js"
      os.makeDir.all(absOutDir)
      val result = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "package",
        fileName,
        "--js",
        "--js-module-kind",
        "ESModule",
        "-o",
        outFile,
        "-f"
      )(cwd = root, check = false, mergeErrIntoOut = true)
      expect(result.contains(notexist))
      expect(result.contains("Invalid path to EsImportMap."))
    }
  }

  defaultScalaVersionOnlyTest("remap imports cmd") {
    val importmapFile = "importmap.json"
    val outDir        = "out"
    val fileName      = os.rel / "run.scala"

    val inputs = TestInputs(
      fileName ->
        s"""
           | //> using jsModuleKind es
           | //> using jsMode fastLinkJS
           | //> using platform js
           |
           |import scala.scalajs.js
           |import scala.scalajs.js.annotation.JSImport
           |import scala.scalajs.js.typedarray.Float64Array
           |
           |object Foo {
           |  def main(args: Array[String]): Unit = {
           |    println(Array(-10.0, 10.0, 10).mkString(", "))
           |    println(linspace(0, 10, 10).mkString(", "))
           |  }
           |}
           |
           |@js.native
           |@JSImport("@stdlib/linspace", JSImport.Default)
           |object linspace extends js.Object {
           |  def apply(start: Double, stop: Double, num: Int): Float64Array = js.native
           |}""".stripMargin,
      os.rel / importmapFile ->
        """{"imports": {"@stdlib/linspace": "https://cdn.skypack.dev/@stdlib/linspace"}}""".stripMargin
    )
    inputs.fromRoot { root =>
      val absOutDir = root / outDir
      val outFile   = absOutDir / "main.js"
      os.makeDir.all(absOutDir)
      TestUtil.stableStdout(
        os.proc(
          TestUtil.cli,
          "--power",
          "package",
          fileName,
          "--js",
          "--js-module-kind",
          "ESModule",
          "-o",
          outFile,
          "-f",
          "--js-es-module-import-map",
          importmapFile
        ).call(cwd = root, stdout = os.Inherit)
      )
      expect(os.read(outFile).contains("https://cdn.skypack.dev/@stdlib/linspace"))
    }
  }

  if (!actualScalaVersion.startsWith("2.12"))
    test("js defaults & toolkit default") {
      val msg = "Hello"
      TestInputs(
        os.rel / "toolkit.scala" ->
          s"""//> using toolkit default
             |//> using toolkit typelevel:default
             |
             |//> using platform scala-js
             |
             |import cats.effect._
             |import scala.scalajs.js
             |
             |object Hello extends IOApp.Simple {
             |
             |  def run =  IO {
             |    val console = js.Dynamic.global.console
             |    val jsonString = "{\\"msg\\": \\"$msg\\"}"
             |    val json: ujson.Value  = ujson.read(jsonString)
             |    console.log(json("msg").str)
             |  }
             |}
             |""".stripMargin
      ).fromRoot { root =>
        val result = stableStdoutOf(TestUtil.cli, "run", "toolkit.scala", extraOptions)(cwd = root)
        expect(result == msg)
      }
    }
}
