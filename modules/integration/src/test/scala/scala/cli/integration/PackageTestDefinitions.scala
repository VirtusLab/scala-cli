package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import java.io.{File, InputStream}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util
import java.util.zip.ZipFile

import scala.cli.integration.TestUtil.*
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.{Properties, Using}

abstract class PackageTestDefinitions extends ScalaCliSuite with TestScalaVersionArgs
    with LazyValTests {
  this: TestScalaVersion =>
  protected lazy val extraOptions: Seq[String] = scalaVersionArgs ++ TestUtil.extraOptions
  protected lazy val node: String              = TestUtil.fromPath("node").getOrElse("node")

  test("simple script".ltsSanity) {
    val fileName = "simple.sc"
    val message  = "Hello"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""val msg = "$message"
           |println(msg)
           |""".stripMargin
    )
    val launcherName = {
      val ext = if (Properties.isWin) ".bat" else ""
      fileName.stripSuffix(".sc") + ext
    }
    inputs.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, fileName).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / launcherName

      expect(os.isFile(launcher))
      expect(Files.isExecutable(launcher.toNIO))

      val output = TestUtil.stableStdout(TestUtil.maybeUseBash(launcher)(cwd = root))
      expect(output == message)
    }
  }

  test("current directory as default input") {
    val fileName = "simple.sc"
    val message  = "Hello"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""val msg = "$message"
           |println(msg)
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, ".").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val outputName = if (Properties.isWin) "simple.bat" else "simple"
      val launcher   = root / outputName

      expect(os.isFile(launcher))
      expect(Files.isExecutable(launcher.toNIO))

      val output = TestUtil.stableStdout(TestUtil.maybeUseBash(launcher.toString)(cwd = root))
      expect(output == message)
    }
  }

  test("resource directory for coursier bootstrap launcher") {
    val fileName = "hello.sc"
    val message  = "1,2,3"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""|//> using resourceDir .
            |import scala.io.Source
            |
            |val inputs = Source.fromResource("input").getLines.toSeq
            |println(inputs.mkString)
            |""".stripMargin,
      os.rel / "input" -> message
    )
    inputs.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, ".").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val outputName = if (Properties.isWin) "hello.bat" else "hello"
      val launcher   = root / outputName

      val output = stableStdoutOf(launcher.toString)(cwd = root)
      expect(output == message)
    }
  }

  test("resource directory for library package") {
    val fileName     = "MyLibrary.scala"
    val outputLib    = "my-library.jar"
    val resourceFile = "input"
    val inputs       = TestInputs(
      os.rel / fileName ->
        s"""|//> using resourceDir .
            |
            |class MyLibrary {
            |  def message = "Hello"
            |}
            |""".stripMargin,
      os.rel / resourceFile -> "1,2,3"
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        ".",
        "-o",
        outputLib,
        "--library"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val zf    = new ZipFile((root / outputLib).toIO)
      val entry = zf.getEntry(resourceFile)
      expect(entry != null)
    }
  }

  test("Zip with Scala Script containing resource directive") {
    val inputs = TestInputs(
      os.rel / "hello.sc" ->
        s"""//> using resourceDir ./
           |import scala.io.Source
           |
           |val inputs = Source.fromResource("input").getLines.map(_.toInt).toSeq
           |println(inputs.mkString(","))
           |""".stripMargin,
      os.rel / "input" ->
        s"""1
           |2
           |""".stripMargin
    )
    inputs.asZip { (root, zipPath) =>
      val message = "1,2"

      os.proc(TestUtil.cli, "--power", "package", zipPath, extraOptions, ".").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val outputName = if (Properties.isWin) "hello.bat" else "hello"
      val launcher   = root / outputName

      val output = stableStdoutOf(launcher.toString)(cwd = root)
      expect(output == message)
    }
  }

  def simpleJsTest(): Unit = {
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
    val destName = fileName.stripSuffix(".sc") + ".js"
    inputs.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, fileName, "--js").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / destName
      expect(os.isFile(launcher))

      val nodePath = node
      val output   = stableStdoutOf(nodePath, launcher.toString)(cwd = root)
      expect(output == message)
    }
  }

  def sourceMapJsTest(): Unit = {
    val fileName = "Hello.scala"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""import scala.scalajs.js
           |
           |object Hello extends App {
           |  println("Hello World")
           |}
           |""".stripMargin
    )
    val destName = fileName.stripSuffix(".scala") + ".js"
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        fileName,
        "--js",
        "--js-emit-source-maps"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val expectedSourceMapsPath = root / s"$destName.map"
      val expectedHelloJsPath    = root / destName
      expect(os.isFile(expectedHelloJsPath))
      expect(os.isFile(expectedSourceMapsPath))

      val jsContent        = os.read(expectedHelloJsPath)
      val sourceMappingURL = jsContent.split(System.lineSeparator()).toList.lastOption
      expect(sourceMappingURL.nonEmpty)
      expect(sourceMappingURL.get == s"//# sourceMappingURL=$destName.map")
    }
  }

  def multiModulesJsTest(): Unit = {
    val fileName = "Hello.scala"
    val message  = "Hello World from JS"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""|//> using jsModuleKind es
            |//> using jsModuleSplitStyleStr smallestmodules
            |
            |case class Foo(bar: String)
            |
            |object Hello extends App {
            |  println(Foo("$message").bar)
            |}
            |""".stripMargin
    )
    val destDir = fileName.stripSuffix(".scala")
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        fileName,
        "--js",
        "-o",
        destDir
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / destDir / "main.js"
      val nodePath = node
      os.write(root / "package.json", "{\n\n  \"type\": \"module\"\n\n}") // enable es module
      val output = stableStdoutOf(nodePath, launcher.toString)(cwd = root)
      expect(output == message)
    }
  }

  def smallModulesJsTest(jvm: Boolean): Unit = {
    val fileName = "Hello.scala"
    val message  = "Hello World from JS"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""|//> using jsModuleKind es
            |//> using jsModuleSplitStyleStr smallmodulesfor
            |//> using jsSmallModuleForPackage test
            |
            |package test
            |
            |case class Foo(bar: String)
            |
            |object Hello extends App {
            |  println(Foo("$message").bar)
            |}
            |""".stripMargin
    )
    val destDir = fileName.stripSuffix(".scala")
    inputs.fromRoot { root =>
      val extraArgs = if (jvm) Seq("--js-cli-on-jvm") else Nil
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        fileName,
        "--js",
        "-o",
        destDir,
        extraArgs
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / destDir / "main.js"
      val nodePath = node
      os.write(root / "package.json", "{\n\n  \"type\": \"module\"\n\n}") // enable es module
      val output = stableStdoutOf(nodePath, launcher.toString)(cwd = root)
      expect(output == message)
    }
  }

  def jsHeaderTest(): Unit = {
    val fileName        = "Hello.scala"
    val jsHeader        = "#!/usr/bin/env node"
    val jsHeaderNewLine = s"$jsHeader\\n"
    val inputs          = TestInputs(
      os.rel / fileName ->
        s"""|//> using jsHeader "$jsHeaderNewLine"
            |//> using jsMode release
            |
            |object Hello extends App {
            |  println("Hello")
            |}
            |""".stripMargin
    )
    val destName = fileName.stripSuffix(".sc") + ".js"
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        fileName,
        "--js",
        "-o",
        destName
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher        = root / destName
      val launcherContent = os.read(launcher)
      expect(launcherContent.startsWith(jsHeader))
    }
  }

  def jsWithoutMainTest(): Unit = {
    val fileName = "Hello.scala"
    val msg      = "Hello World"
    val inputs   = TestInputs(
      os.rel / fileName ->
        s"""|import scala.scalajs.js.annotation._
            |
            |@JSExportTopLevel("Hello")
            |object Hello {
            |  @JSExport
            |  def helloWorld: String = "$msg"
            |}
            |""".stripMargin,
      os.rel / "runHello.js" ->
        s"""const { Hello } = require('./Hello.js');
           |console.log(Hello.helloWorld);
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        fileName,
        "--js",
        "--js-module-kind",
        "common"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val runHelloWorld = root / "runHello.js"
      val nodePath      = node
      val output        = stableStdoutOf(nodePath, runHelloWorld.toString)(cwd = root)
      expect(output == msg)
    }
  }

  if (!TestUtil.isNativeCli || !Properties.isWin) {
    test("simple JS") {
      simpleJsTest()
    }
    test("source maps js") {
      sourceMapJsTest()
    }
    test("multi modules js") {
      multiModulesJsTest()
    }
    test("small modules js with native scalajs-cli") {
      smallModulesJsTest(jvm = false)
    }
    test("small modules js with jvm scalajs-cli") {
      smallModulesJsTest(jvm = true)
    }
    test("js header in release mode") {
      jsHeaderTest()
    }
    test("js without main") {
      jsWithoutMainTest()
    }
  }

  def simpleNativeTest(): Unit = {
    val fileName   = "simple.sc"
    val message    = "Hello"
    val platformNl = if (Properties.isWin) "\\r\\n" else "\\n"
    val inputs     = TestInputs(
      os.rel / fileName ->
        s"""import scala.scalanative.libc._
           |import scala.scalanative.unsafe._
           |
           |Zone { implicit z =>
           |   val io = StdioHelpers(stdio)
           |   io.printf(c"%s$platformNl", c"$message")
           |}
           |""".stripMargin
    )
    val destName = {
      val ext = if (Properties.isWin) ".exe" else ""
      fileName.stripSuffix(".sc") + ext
    }
    inputs.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, fileName, "--native").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / destName
      expect(os.isFile(launcher))
      expect(Files.isExecutable(launcher.toNIO))

      val output = stableStdoutOf(launcher.toString)(cwd = root)
      expect(output == message)
    }
  }

  def libraryNativeTest(
    shared: Boolean = false,
    commandLineShared: Option[Boolean] = None
  ): Unit = {
    val fileName              = "simple.sc"
    val directiveNativeTarget = if (shared) "dynamic" else "static"
    val inputs                = TestInputs(
      os.rel / fileName ->
        s"""
           |//> using platform scala-native
           |//> using nativeTarget $directiveNativeTarget
           |import scala.scalanative.unsafe._
           |object myLib{
           |  @exported
           |  def addLongs(l: Long, r: Long): Long = l + r
           |  @exported("mylib_addInts")
           |  def addInts(l: Int, r: Int): Int = l + r
           |}""".stripMargin
    )
    val destName = {
      val ext =
        if (!shared && !commandLineShared.getOrElse(false))
          if (Properties.isWin) ".lib" else ".a"
        else if (Properties.isWin) ".dll"
        else if (Properties.isMac) ".dylib"
        else ".so"
      fileName.stripSuffix(".sc") + ext
    }

    val nativeTargetOpts = commandLineShared match {
      case Some(true)  => Seq("--native-target", "dynamic")
      case Some(false) => Seq("--native-target", "static")
      case None        => Seq.empty
    }

    inputs.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, nativeTargetOpts, fileName).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val library = root / destName
      expect(os.isFile(library))
    }
  }

  if (!Properties.isWin && actualScalaVersion.startsWith("2.13")) {
    test("simple native".scala213Sanity) {
      TestUtil.retryOnCi() {
        simpleNativeTest()
      }
    }
    test("dynamic library native".scala213Sanity) {
      TestUtil.retryOnCi() {
        libraryNativeTest(shared = true)
      }
    }

    test("dynamic library native override from command line") {
      TestUtil.retryOnCi() {
        libraryNativeTest(shared = false, commandLineShared = Some(true))
      }
    }

    // To produce a static library, `LLVM_BIN` environment variable needs to be
    // present (for `llvm-ar` utility)
    if (sys.env.contains("LLVM_BIN"))
      test("shared library native") {
        TestUtil.retryOnCi() {
          libraryNativeTest(shared = false)
        }
      }

  }

  test("assembly") {
    TestUtil.retryOnCi() {
      val fileName = "simple.sc"
      val message  = "Hello"
      val inputs   = TestInputs(
        os.rel / fileName ->
          s"""//> using dep org.typelevel::cats-kernel:2.6.1
             |import cats.kernel._
             |val m = Monoid.instance[String]("", (a, b) => a + b)
             |val msgStuff = m.combineAll(List("$message", "", ""))
             |println(msgStuff)
             |""".stripMargin
      )
      val launcherName = fileName.stripSuffix(".sc") + ".jar"
      inputs.fromRoot { root =>
        os.proc(TestUtil.cli, "--power", "package", extraOptions, "--assembly", fileName).call(
          cwd = root,
          stdin = os.Inherit,
          stdout = os.Inherit
        )

        val launcher = root / launcherName
        expect(os.isFile(launcher))

        var zf: ZipFile = null
        try {
          zf = new ZipFile(launcher.toIO)
          expect(zf.getEntry("cats/kernel/Monoid.class") != null)
        }
        finally if (zf != null) zf.close()

        val runnableLauncher =
          if (Properties.isWin) {
            val bat = root / "assembly.bat"
            os.copy(launcher, bat)
            bat
          }
          else {
            expect(Files.isExecutable(launcher.toNIO))
            launcher
          }
        val runnableLauncherSize = os.size(runnableLauncher)

        val output =
          TestUtil.stableStdout(TestUtil.maybeUseBash(runnableLauncher.toString)(cwd = root))
        val maxRunnableLauncherSize = 1024 * 1024 * 12 // should be smaller than 12MB
        expect(output == message)
        expect(runnableLauncherSize < maxRunnableLauncherSize)
      }
    }
  }

  test("assembly no preamble") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        s"""package hello
           |
           |object Hello {
           |  def main(args: Array[String]): Unit =
           |    println("Hello from " + "assembly")
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        "--assembly",
        "-o",
        "hello",
        "--preamble=false",
        "."
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / "hello"
      expect(os.isFile(launcher))

      val preambleStart = "#".getBytes(StandardCharsets.UTF_8)
      val contentStart  = os.read.bytes(launcher).take(preambleStart.length)
      expect(!util.Arrays.equals(contentStart, preambleStart))

      val output = stableStdoutOf("java", "-cp", launcher, "hello.Hello")(cwd = root)
      expect(output == "Hello from assembly")
    }
  }

  test("assembly no preamble nor main class") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        s"""package hello
           |
           |object Hello {
           |  def message: String =
           |    "Hello from " + "assembly"
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        "--assembly",
        "-o",
        "hello.jar",
        "--preamble=false",
        "."
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / "hello.jar"
      expect(os.isFile(launcher))

      Using.resource(new ZipFile(launcher.toIO)) { zf =>
        val entries = zf.entries()
          .asScala
          .iterator
          .map(_.getName)
          .filter(_.startsWith("hello/"))
          .toVector
        expect(entries.contains("hello/Hello.class"))
      }
    }
  }

  test("assembly classpath") {
    val lib    = os.rel / "lib"
    val app    = os.rel / "app"
    val inputs = TestInputs(
      lib / "lib" / "Message.scala" ->
        s"""package lib
           |
           |object Message {
           |  def hello(name: String) = s"Hello $$name"
           |}
           |""".stripMargin,
      app / "app" / "Hello.scala" ->
        s"""package app
           |
           |import lib.Message.hello
           |
           |object Hello {
           |  def main(args: Array[String]): Unit = println(hello("assembly"))
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val classpath = stableStdoutOf(
        TestUtil.cli,
        "compile",
        extraOptions,
        "--print-classpath",
        lib.toString
      )(
        cwd = root,
        stdin = os.Inherit
      )

      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        "--main-class",
        "app.Hello",
        "--assembly",
        "-o",
        "hello.jar",
        s"--classpath=$classpath",
        app.toString
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / "hello.jar"
      expect(os.isFile(launcher))

      Using.resource(new ZipFile(launcher.toIO)) { zf =>
        val entries = zf.entries()
          .asScala
          .iterator
          .map(_.getName)
          .toVector
        expect(entries.exists(_.endsWith("lib/Message.class")))
        expect(entries.contains("app/Hello.class"))
      }
    }
  }

  test("assembly provided") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        s"""package hello
           |
           |object Hello {
           |  def main(args: Array[String]): Unit =
           |    println("Hello from Scala " + scala.util.Properties.versionNumberString)
           |}
           |""".stripMargin
    )
    val providedModule =
      if (actualScalaVersion.startsWith("2.")) "org.scala-lang:scala-library"
      else "org.scala-lang:scala3-library_3"
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        "--assembly",
        "-o",
        "hello",
        "--provided",
        providedModule,
        "."
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val launcher = root / "hello"
      expect(os.isFile(launcher))

      var zf: ZipFile = null
      val entries     =
        try {
          zf = new ZipFile(launcher.toIO)
          expect(zf.getEntry("hello/Hello.class") != null)
          expect(zf.getEntry("scala/Function.class") == null) // no scala-library
          expect(zf.getEntry("scala/Tuple.class") == null)    // no scala3-library

          zf.entries().asScala.map(_.getName).toVector.sorted
        }
        finally if (zf != null) zf.close()

      val noMetaEntries = entries.filter(!_.startsWith("META-INF/"))
      expect(noMetaEntries.nonEmpty)
      expect(noMetaEntries.forall(_.startsWith("hello/")))

      val scalaLibCp =
        stableStdoutOf(
          TestUtil.cs,
          "fetch",
          "--classpath",
          s"$providedModule:$actualScalaVersion"
        )(cwd = root)
      val output =
        stableStdoutOf(
          "java",
          "-cp",
          s"$launcher${File.pathSeparator}$scalaLibCp",
          "hello.Hello"
        )(cwd = root)
      val expectedScalaVerInOutput =
        if (actualScalaVersion.startsWith("2.")) actualScalaVersion
        else {
          val scalaLibJarName = scalaLibCp.split(File.pathSeparator)
            .map(_.split("[\\\\/]+").last).find(_.startsWith("scala-library-"))
            .getOrElse {
              sys.error(s"scala-library not found in provided class path $scalaLibCp")
            }
          scalaLibJarName
            .stripPrefix("scala-library-")
            .stripSuffix(".jar")
        }
      expect(output == "Hello from Scala " + expectedScalaVerInOutput)
    }
  }

  test("ignore test scope") {
    val inputs = TestInputs(
      os.rel / "Main.scala" ->
        """|object Main {
           |  def main(args: Array[String]): Unit = {
           |    println("Hello World")
           |  }
           |}""".stripMargin,
      os.rel / "Tests.test.scala" ->
        """|import utest._ // compilation error, not included test library
           |
           |object Tests extends TestSuite {
           |  val tests = Tests {
           |    test("message") {
           |      assert(1 == 1)
           |    }
           |  }
           |}""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, ".").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val outputName = if (Properties.isWin) "Main.bat" else "Main"
      val launcher   = root / outputName

      val output = stableStdoutOf(launcher.toString)(cwd = root)
      expect(output == "Hello World")
    }
  }

  private def readEntry(zf: ZipFile, name: String): Array[Byte] = {
    val ent             = zf.getEntry(name)
    var is: InputStream = null
    try {
      is = zf.getInputStream(ent)
      is.readAllBytes()
    }
    finally
      if (is != null)
        is.close()
  }

  private val simpleInputWithScalaAndSc = TestInputs(
    os.rel / "lib" / "Messages.scala" ->
      """package lib
        |
        |object Messages {
        |  def msg = "Hello"
        |}
        |""".stripMargin,
    os.rel / "simple.sc" ->
      """val msg = lib.Messages.msg
        |println(msg)
        |""".stripMargin
  )
  test("source JAR") {
    val dest = os.rel / "sources.jar"
    simpleInputWithScalaAndSc.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        ".",
        "-o",
        dest,
        "--with-sources"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      expect(os.isFile(root / dest))

      val zf                 = new ZipFile((root / dest).toIO)
      val genSourceEntryName = "META-INF/generated/simple.scala"
      val expectedEntries    = Set(
        "lib/Messages.scala",
        genSourceEntryName,
        "simple.sc"
      )
      val entries = zf.entries().asScala.iterator.map(_.getName).toSet
      expect(entries == expectedEntries)

      for ((relPath, expectedStrContent) <- simpleInputWithScalaAndSc.files) {
        val content    = readEntry(zf, relPath.toString)
        val strContent = new String(content, StandardCharsets.UTF_8)
        expect(strContent == expectedStrContent)
      }

      val genContent    = readEntry(zf, genSourceEntryName)
      val genContentStr = new String(genContent, StandardCharsets.UTF_8)
      if (actualScalaVersion.startsWith("2."))
        expect(genContentStr.contains("object simple"))
      else
        expect(genContentStr.contains("class `simple$_`"))
    }
  }

  test("doc JAR") {
    val dest = os.rel / "doc.jar"
    simpleInputWithScalaAndSc.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, ".", "-o", dest, "--doc").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      expect(os.isFile(root / dest))
      val zf              = new ZipFile((root / dest).toIO)
      val expectedEntries =
        if (actualScalaVersion.startsWith("2."))
          Seq(
            "index.html",
            "lib/Messages$.html",
            "simple$.html"
          )
        else if (
          actualScalaVersion.coursierVersion >= "3.5.0".coursierVersion ||
          (actualScalaVersion.coursierVersion >= "3.3.4".coursierVersion &&
          actualScalaVersion.coursierVersion < "3.4.0".coursierVersion) ||
          actualScalaVersion.startsWith("3.3.4") ||
          actualScalaVersion.startsWith("3.5")
        )
          Seq(
            "index.html",
            "inkuire-db.json",
            "$lessempty$greater$/simple$_.html",
            "lib/Messages$.html"
          )
        else
          Seq(
            "index.html",
            "inkuire-db.json",
            "_empty_/simple$_.html",
            "lib/Messages$.html"
          )
      val entries = zf.entries().asScala.iterator.map(_.getName).toSet

      expect(expectedEntries.forall(e => entries.contains(e)))
    }
  }

  test("native image") {
    val message    = "Hello from native-image"
    val dest       = "hello"
    val actualDest =
      if (Properties.isWin) "hello.exe"
      else "hello"
    // the lambda is relevant, as it makes the compiler generate a $deserializeLambda$ call site,
    // whose bootstrap initializes scala.collection.ArrayOps$ when the image is built
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        s"""object Hello {
           |  def main(args: Array[String]): Unit =
           |    Seq("$message").map(m => m.trim).foreach(println)
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        ".",
        "--native-image",
        "-o",
        dest,
        "--",
        "--no-fallback"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      expect(os.isFile(root / actualDest))

      // FIXME Check that dest is indeed a binary?

      val res    = stableStdoutOf(root / actualDest)(cwd = root)
      val output = res
      expect(output == message)
    }
  }

  if (Properties.isWin)
    test("availableDriveLetter") {
      val message    = "Hello from native-image"
      val dest       = "hello"
      val actualDest =
        if (Properties.isWin) "hello.exe"
        else "hello"
      val inputs = TestInputs(
        os.rel / "Hello.scala" ->
          s"""object Hello {
             |  def main(args: Array[String]): Unit =
             |    println("$message")
             |}
             |""".stripMargin
      )
      setCodePage("65001")
      val codePageBefore = getCodePage
      val driveLetter    = availableDriveLetter()
      val substedBefore  = substedDrives
      aliasDriveLetter(driveLetter, "C:\\Windows\\Temp") // trigger for #4005

      inputs.fromRoot { root =>
        os.proc(
          TestUtil.cli,
          "--power",
          "package",
          extraOptions,
          ".",
          "--native-image",
          "-o",
          dest,
          "--",
          "--no-fallback"
        ).call(
          cwd = root,
          stdin = os.Inherit,
          stdout = os.Inherit
        )

        expect(os.isFile(root / actualDest))

        val res    = stableStdoutOf(root / actualDest)(cwd = root)
        val output = res
        expect(output == message)

        unaliasDriveLetter(driveLetter) // undo test condition
        val substedAfter = substedDrives
        expect(substedBefore == substedAfter)
        val codePageAfter = getCodePage
        expect(codePageBefore == codePageAfter)
      }
    }

  test("correctly list main classes") {
    val (scalaFile1, scalaFile2, scriptName) = ("ScalaMainClass1", "ScalaMainClass2", "ScalaScript")
    val scriptsDir                           = "scripts"
    val inputs                               = TestInputs(
      os.rel / s"$scalaFile1.scala"           -> s"object $scalaFile1 extends App { println() }",
      os.rel / s"$scalaFile2.scala"           -> s"object $scalaFile2 extends App { println() }",
      os.rel / scriptsDir / s"$scriptName.sc" -> "println()"
    )
    inputs.fromRoot { root =>
      val res = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        ".",
        "--list-main-classes"
      )(cwd = root)
      val output      = res
      val mainClasses = output.split(" ").toSet

      val scriptMainClassName = if (actualScalaVersion.startsWith("3"))
        s"$scriptsDir.${scriptName}_sc"
      else
        s"$scriptsDir.$scriptName"

      expect(mainClasses == Set(scalaFile1, scalaFile2, scriptMainClassName))
    }
  }

  test("pass java and javac options") {
    val fileName           = "Hello.scala"
    val destFile           = if (Properties.isWin) "hello.bat" else "hello"
    val (fooProp, barProp) = ("abc", "xyz")
    val inputs             = TestInputs(
      os.rel / fileName ->
        s"""object Hello {
           |  def main(args: Array[String]): Unit =
           |    println(s"$${sys.props("foo")}$${sys.props("bar")}")
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        fileName,
        "-o",
        destFile,
        "--java-prop",
        s"foo=$fooProp",
        "--java-opt",
        s"-Dbar=$barProp",
        "--javac-option",
        "-source",
        "--javac-option",
        "1.8",
        "--javac-option",
        "-target",
        "--javac-option",
        "1.8",
        "-f"
      ).call(cwd = root)
      val output = stableStdoutOf(root / destFile)(cwd = root)
      expect(output == s"$fooProp$barProp")
    }
  }

  test("ensure directories are created recursively when packaging a jar") {
    TestInputs(
      os.rel / "Simple.scala" -> s"""object Simple extends App { println() }"""
    ).fromRoot { (root: os.Path) =>
      val jarPath =
        os.rel / "out" / "inner-out" /
          "Simple.jar" // the `out` directory doesn't exist and should be created
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        ".",
        "--library",
        "-o",
        jarPath,
        extraOptions
      ).call(cwd = root)
    }
  }

  def javaOptionsDockerTest(): Unit = {
    val fileName           = "Hello.scala"
    val imageName          = "hello"
    val (fooProp, barProp) = ("abc", "xyz")
    val inputs             = TestInputs(
      os.rel / fileName ->
        s"""object Hello {
           |  def main(args: Array[String]): Unit =
           |    println(s"$${sys.props("foo")}$${sys.props("bar")}")
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        fileName,
        "--docker",
        "--docker-image-repository",
        imageName,
        "--java-prop",
        s"foo=$fooProp",
        "--java-opt",
        s"-Dbar=$barProp",
        "-f"
      ).call(cwd = root)
      val output = stableStdoutOf("docker", "run", imageName)(cwd = root)
      expect(output == s"$fooProp$barProp")
    }
  }

  def dockerWithExtraDirsTest(): Unit = {
    val codePath       = os.rel / "src" / "Hello.scala"
    val extraFileName  = "extraFile.txt"
    val extraFileDir   = os.rel / "extraDir"
    val extraFilePath  = extraFileDir / extraFileName
    val imageName      = "extradir"
    val expectedOutput = "hello"
    val inputs         = TestInputs(
      codePath ->
        s"""//> using toolkit default
           |
           |object Smth extends App {
           |  val content = 
           |   os.walk(os.pwd)
           |     .filter(os.isFile)
           |     .filter(_.endsWith(os.rel / "$extraFileName"))
           |     .headOption
           |     .map(file => os.read(file).trim())
           |     .getOrElse("No matching files found")
           |  println(content)
           |}
           |""".stripMargin,
      extraFilePath -> expectedOutput
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        codePath,
        "--docker",
        "--docker-image-repository",
        imageName,
        "--docker-extra-directories",
        root / extraFileDir,
        "-f"
      ).call(cwd = root)
      val output = stableStdoutOf("docker", "run", imageName)(cwd = root)
      expect(output == expectedOutput)
    }
  }

  def dockerWithExposedPortsTest(): Unit = {
    val fileName  = "Hello.scala"
    val imageName = "exposedports"
    val inputs    = TestInputs(
      os.rel / fileName ->
        """//> using packaging.dockerExposedPorts 8080 9000-9001
          |
          |object Hello extends App {
          |  println("hello")
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        fileName,
        "--docker",
        "--docker-image-repository",
        imageName,
        "--docker-exposed-ports",
        "53/udp",
        "-f"
      ).call(cwd = root)
      val exposedPorts = os.proc(
        "docker",
        "image",
        "inspect",
        "--format",
        "{{range $port, $_ := .Config.ExposedPorts}}{{$port}} {{end}}",
        imageName
      ).call(cwd = root)
        .out.trim()
        .split("\\s+")
        .filter(_.nonEmpty)
        .toSet
      expect(exposedPorts == Set("8080/tcp", "9000/tcp", "9001/tcp", "53/udp"))
    }
  }

  if (Properties.isLinux) {
    // TODO: restore this test when `registry-1.docker.io` is stable again
    test("pass java options to docker".flaky) {
      TestUtil.retryOnCi() {
        javaOptionsDockerTest()
      }
    }

    // TODO: restore this test when `registry-1.docker.io` is stable again
    test("pass extra directory to docker".flaky) {
      TestUtil.retryOnCi() {
        dockerWithExtraDirsTest()
      }
    }

    // TODO: restore this test when `registry-1.docker.io` is stable again
    test("expose ports in docker image".flaky) {
      TestUtil.retryOnCi() {
        dockerWithExposedPortsTest()
      }
    }
  }

  test("default values in help") {
    TestInputs.empty.fromRoot { root =>
      val res = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        "--help"
      )(cwd = root)
      val lines = removeAnsiColors(res).linesIterator.toVector

      val graalVmVersionHelp     = lines.find(_.contains("--graalvm-version")).getOrElse("")
      val graalVmJavaVersionHelp = lines.find(_.contains("--graalvm-java-version")).getOrElse("")

      expect(graalVmVersionHelp.contains(
        s"(${Constants.defaultGraalVMVersion} by default, ${Constants.defaultGraalVMMacosX64Version} on macOS x64)"
      ))
      expect(
        graalVmJavaVersionHelp.contains(s"(${Constants.defaultGraalVMJavaVersion} by default)")
      )
    }
  }

  test("scalapy") {

    def maybeScalapyPrefix =
      if (actualScalaVersion.startsWith("2.13.")) ""
      else "import me.shadaj.scalapy.py" + System.lineSeparator()

    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        s"""$maybeScalapyPrefix
           |object Hello {
           |  def main(args: Array[String]): Unit = {
           |    py.Dynamic.global.print("Hello from Python", flush = true)
           |  }
           |}
           |""".stripMargin
    )

    val dest =
      if (Properties.isWin) "hello.bat"
      else "hello"

    inputs.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", "--python", ".", "-o", dest, extraOptions)
        .call(cwd = root, stdin = os.Inherit, stdout = os.Inherit)

      val launcher = root / dest
      val res      = stableStdoutOf(launcher)(cwd = root)
      val output   = res
      expect(output == "Hello from Python")
    }
  }

  test("fat jar") {
    val inputs = TestInputs(
      os.rel / "OsLibFatJar.scala" -> s"""//> using dep com.lihaoyi::os-lib:0.9.0""",
      os.rel / "Hello.scala"       ->
        s"""object Main extends App {
           |  println(os.pwd)
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val fatJarPath = root / "OsLibFatJar.jar"
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        "OsLibFatJar.scala",
        "-o",
        fatJarPath,
        "--assembly",
        "--preamble=false",
        extraOptions
      ).call(cwd = root, stdin = os.Inherit, stdout = os.Inherit)

      val outputName  = if (Properties.isWin) "hello.bat" else "hello"
      val launcher    = root / outputName
      val packageCmds = Seq[os.Shellable](
        TestUtil.cli,
        "--power",
        "package",
        "Hello.scala",
        "-M",
        "Main",
        "--jar",
        fatJarPath,
        "-o",
        launcher,
        extraOptions
      )

      // bootstrap
      stableStdoutOf(packageCmds)(cwd = root)
      val output = TestUtil.stableStdout(TestUtil.maybeUseBash(launcher.toString)(cwd = root))
      expect(os.Path(output) == root)

      // assembly
      stableStdoutOf(packageCmds, "--assembly", "-f")(cwd = root)
      val outputAssembly =
        TestUtil.stableStdout(TestUtil.maybeUseBash(launcher.toString)(cwd = root))
      expect(os.Path(outputAssembly) == root)
    }
  }

  if (actualScalaVersion.startsWith("2")) {
    test(
      "resolution is kept for assemblies with provided spark deps (packaging.provided)".scala2Sanity
    ) {
      TestUtil.retryOnCi() {
        val msg       = "Hello"
        val inputPath = os.rel / "Hello.scala"
        TestInputs(
          inputPath ->
            s"""//> using lib org.apache.spark::spark-sql:3.3.2
               |//> using lib org.apache.spark::spark-hive:3.3.2
               |//> using lib org.apache.spark::spark-sql-kafka-0-10:3.3.2
               |//> using packaging.packageType assembly
               |//> using packaging.provided org.apache.spark::spark-sql
               |//> using packaging.provided org.apache.spark::spark-hive
               |
               |object Main extends App {
               |  println("$msg")
               |}
               |""".stripMargin
        ).fromRoot { root =>
          val outputJarPath = root / "Hello.jar"
          val res           = os.proc(
            TestUtil.cli,
            "--power",
            "package",
            inputPath,
            "-o",
            outputJarPath,
            extraOptions
          ).call(cwd = root, stderr = os.Pipe)
          expect(os.isFile(outputJarPath))
          expect(res.err.trim().contains(s"Wrote $outputJarPath"))
        }
      }
    }

    test(
      "resolution is kept for assemblies with provided spark deps (packaging.packageType spark)"
    ) {
      val msg       = "Hello"
      val inputPath = os.rel / "Hello.scala"
      TestInputs(
        inputPath ->
          s"""//> using lib org.apache.spark::spark-sql:3.3.2
             |//> using lib org.apache.spark::spark-hive:3.3.2
             |//> using lib org.apache.spark::spark-sql-kafka-0-10:3.3.2
             |//> using packaging.packageType spark
             |
             |object Main extends App {
             |  println("$msg")
             |}
             |""".stripMargin
      ).fromRoot { root =>
        val outputJarPath = root / "Hello.jar"
        val res           = os.proc(
          TestUtil.cli,
          "--power",
          "package",
          inputPath,
          "-o",
          outputJarPath,
          extraOptions
        ).call(cwd = root, stderr = os.Pipe)
        expect(os.isFile(outputJarPath))
        expect(res.err.trim().contains(s"Wrote $outputJarPath"))
      }
    }
  }

  test("pass resource dir with command line option") {
    val child       = "<name>exampleResource</name>"
    val mainClass   = "Hello"
    val xmlFileName = "example.xml"
    val resourceDir = "resources"
    TestInputs(
      os.rel / resourceDir / xmlFileName -> s"<example>$child</example>",
      os.rel / s"$mainClass.scala"       ->
        s"""//> using dep org.scala-lang.modules::scala-xml:2.2.0
           |object $mainClass {
           |  def main(args: Array[String]): Unit = {
           |    val xml = scala.xml.XML.load(getClass.getResourceAsStream("$xmlFileName"))
           |    xml.child.foreach(println)
           |  }
           |}
           |""".stripMargin
    ).fromRoot { root =>
      val outputJarPath = root / "hello.jar"
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        "--library",
        s"$mainClass.scala",
        "--resource-dir",
        resourceDir,
        "-o",
        outputJarPath
      )
        .call(cwd = root)
      expect(os.isFile(outputJarPath))
      val res =
        stableStdoutOf(
          TestUtil.cli,
          "run",
          "--jar",
          outputJarPath,
          "--main-class",
          mainClass,
          "--dep",
          "org.scala-lang.modules::scala-xml:2.2.0",
          extraOptions
        )(cwd = root)
      expect(res == child)
    }
  }

  {
    val libraryArg = "--library"
    val jsArg      = "--js"
    for {
      (packageOpts, extension) <- Seq(
        Seq("--native") -> (if (Properties.isWin) ".exe" else ""),
        Nil             -> (if (Properties.isWin) ".bat" else ""),
        Seq(libraryArg) -> ".jar"
      ) ++
        (if (!TestUtil.isNativeCli || !Properties.isWin) Seq(
           Seq("--assembly")     -> ".jar",
           Seq("--native-image") -> (if (Properties.isWin) ".exe" else ""),
           Seq(jsArg)            -> ".js"
         )
         else Nil)
      packageDescription = packageOpts.headOption.getOrElse("bootstrap")
    } {
      test(s"package with main method in test scope ($packageDescription)") {
        TestUtil.retryOnCi() {
          val mainClass         = "TestScopeMain"
          val testScopeFileName = s"$mainClass.test.scala"
          val message           = "Hello"
          val outputFile        = mainClass + extension
          TestInputs(
            os.rel / "Messages.scala"  -> s"""object Messages { val msg = "$message" }""",
            os.rel / testScopeFileName ->
              s"""object $mainClass extends App { println(Messages.msg) }"""
          ).fromRoot { root =>
            os.proc(
              TestUtil.cli,
              "--power",
              "package",
              "--test",
              extraOptions,
              ".",
              packageOpts
            )
              .call(cwd = root)
            val outputFilePath = root / outputFile
            expect(os.isFile(outputFilePath))
            val output =
              if (packageDescription == libraryArg)
                stableStdoutOf(TestUtil.cli, "run", outputFilePath)(cwd = root)
              else if (packageDescription == jsArg)
                stableStdoutOf(node, outputFilePath)(cwd = root)
              else {
                expect(Files.isExecutable(outputFilePath.toNIO))
                TestUtil.stableStdout(TestUtil.maybeUseBash(outputFilePath)(cwd = root))
              }
            expect(output == message)
          }
        }
      }

      if (actualScalaVersion == Constants.scala3Next) {
        val crossScalaVersions =
          Seq(actualScalaVersion, Constants.scala213, Constants.scala212)
        val numberOfBuilds = crossScalaVersions.size
        test(s"package ($packageDescription, --cross) produces $numberOfBuilds artifacts") {
          TestUtil.retryOnCi(
            maxAttempts = if packageDescription == "--native-image" then 5 else 3,
            waitDuration = if packageDescription == "--native-image" then 15.seconds else 5.seconds
          ) {
            val crossDirective =
              s"//> using scala ${crossScalaVersions.mkString(" ")}"
            val mainClass = "TestScopeMain"
            val mainFile  = s"$mainClass.scala"
            val message   = "Hello"
            TestInputs(
              os.rel / "Messages.scala" ->
                s"""$crossDirective
                   |object Messages { val msg = "$message" }""".stripMargin,
              os.rel / mainFile ->
                s"""object $mainClass extends App { println(Messages.msg) }""".stripMargin
            ).fromRoot { root =>
              os.proc(
                TestUtil.cli,
                "--power",
                "package",
                "--cross",
                extraOptions,
                ".",
                packageOpts
              )
                .call(cwd = root)

              crossScalaVersions.foreach { version =>
                val outputFilePath = root / s"${mainClass}_$version$extension"
                expect(os.isFile(outputFilePath))
              }
            }
          }
        }
      }
    }
  }

  if actualScalaVersion.startsWith("3") then
    test("package Scala.js without a main method") {
      val moduleName = "whatever"
      TestInputs(
        os.rel / s"$moduleName.scala" ->
          s"""import scala.scalajs.js.annotation.*
             |
             |object $moduleName {
             |  @JSExportTopLevel(name = "handler", moduleID = "$moduleName")
             |  def handler(): Unit = {
             |    println("Hello world!")
             |  }
             |}
             |""".stripMargin
      ).fromRoot { root =>
        val res =
          os.proc(TestUtil.cli, "package", ".", "--js", "--power", extraOptions)
            .call(cwd = root, mergeErrIntoOut = true, stderr = os.Pipe)
        expect(res.out.trim().contains(s"$moduleName.js"))
      }
    }

  if (!Properties.isMac || !TestUtil.isCI)
    test("--watching with --watch re-packages on external file change") {
      val sourceFile   = os.rel / "Main.scala"
      val externalFile = os.rel / "data" / "input.txt"
      TestInputs(
        sourceFile ->
          """object Main extends App {
            |  println("Hello")
            |}
            |""".stripMargin,
        externalFile -> "Hello"
      ).fromRoot { root =>
        TestUtil.withProcessWatching(
          proc = os.proc(
            TestUtil.cli,
            "--power",
            "package",
            ".",
            "--watch",
            "--watching",
            "data",
            "-o",
            "app",
            extraOptions
          )
            .spawn(cwd = root, mergeErrIntoOut = true),
          timeout = 120.seconds
        ) { (proc, timeout, ec) =>
          implicit val ec0  = ec
          val initialOutput = proc.readOutputUntilWatchingMessage(timeout)
          expect(initialOutput.exists(_.contains("Wrote")))

          Thread.sleep(2000L)
          os.write.over(root / externalFile, "World")

          val rerunOutput = proc.readOutputUntilWatchingMessage(timeout)
          expect(rerunOutput.nonEmpty)
        }
      }
    }

  test("sbt file in directory does not break package") {
    val message = "Hello from package"
    TestInputs(
      os.rel / "Main.scala" ->
        s"""object Main {
           |  def main(args: Array[String]): Unit = println("$message")
           |}
           |""".stripMargin,
      os.rel / "build.sbt" -> """name := "my-project""""
    ).fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, ".").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )
      val launcher = root / (if Properties.isWin then "Main.bat" else "Main")
      expect(os.isFile(launcher))
      val output = TestUtil.stableStdout(TestUtil.maybeUseBash(launcher)(cwd = root))
      expect(output == message)
    }
  }

  test("mill file in directory is not compiled by package") {
    val message = "Hello from package"
    TestInputs(
      os.rel / "Main.scala" ->
        s"""object Main {
           |  def main(args: Array[String]): Unit = println("$message")
           |}
           |""".stripMargin,
      os.rel / "build.mill" ->
        """package build
          |import mill.*, scalalib.*
          |object foo extends ScalaModule
          |""".stripMargin
    ).fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, ".").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )
      val launcher = root / (if Properties.isWin then "Main.bat" else "Main")
      expect(os.isFile(launcher))
      val output = TestUtil.stableStdout(TestUtil.maybeUseBash(launcher)(cwd = root))
      expect(output == message)
    }
  }

  test("package --library preserves user META-INF/MANIFEST.MF from resources") {
    val message = "Hello from library"
    TestInputs(
      os.rel / "Main.scala" ->
        s"""//> using resourceDir resources
           |object Main {
           |  def main(args: Array[String]): Unit = println("$message")
           |}
           |""".stripMargin,
      os.rel / "resources" / "META-INF" / "MANIFEST.MF" -> userManifestResourceContent
    ).fromRoot { root =>
      val appJar = root / "app.jar"
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        "--library",
        ".",
        "-o",
        appJar
      ).call(cwd = root, stdin = os.Inherit, stdout = os.Inherit)

      val attrs = jarManifestMainAttributes(appJar)
      expect(attrs.get("X-Custom").contains("yes"))
      expect(attrs.get("Main-Class").contains("Main"))
      val r = stableStdoutOf(TestUtil.cli, "run", extraOptions, appJar)(cwd = root)
      expect(r == message)
    }
  }

  test("package --assembly preserves user META-INF/MANIFEST.MF from resources") {
    val message = "Hello from assembly"
    TestInputs(
      os.rel / "Main.scala" ->
        s"""//> using resourceDir resources
           |object Main {
           |  def main(args: Array[String]): Unit = println("$message")
           |}
           |""".stripMargin,
      os.rel / "resources" / "META-INF" / "MANIFEST.MF" -> userManifestResourceContent
    ).fromRoot { root =>
      val appJar = root / "app.jar"
      os.proc(
        TestUtil.cli,
        "--power",
        "package",
        extraOptions,
        "--assembly",
        "--preamble=false",
        ".",
        "-o",
        appJar
      ).call(cwd = root, stdin = os.Inherit, stdout = os.Inherit)

      val attrs = jarManifestMainAttributes(appJar)
      expect(attrs.get("X-Custom").contains("yes"))
      expect(attrs.get("Main-Class").contains("Main"))
      val r = stableStdoutOf(TestUtil.cli, "run", extraOptions, appJar, "-M", "Main")(cwd = root)
      expect(r == message)
    }
  }

  test("package bootstrap preserves user META-INF/MANIFEST.MF from resources") {
    val message = "Hello from bootstrap"
    TestInputs(
      os.rel / "Main.scala" ->
        s"""//> using resourceDir resources
           |object Main {
           |  def main(args: Array[String]): Unit = {
           |    val manifests = getClass.getClassLoader.getResources("META-INF/MANIFEST.MF")
           |    var userManifestFound = false
           |    while (manifests.hasMoreElements) {
           |      val is = manifests.nextElement().openStream()
           |      try {
           |        val attrs = new java.util.jar.Manifest(is).getMainAttributes
           |        if (attrs.getValue("X-Custom") == "yes") userManifestFound = true
           |      }
           |      finally is.close()
           |    }
           |    println(s"$message, user manifest found: $$userManifestFound")
           |  }
           |}
           |""".stripMargin,
      os.rel / "resources" / "META-INF" / "MANIFEST.MF" -> userManifestResourceContent
    ).fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "package", extraOptions, ".").call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )
      val launcher = root / (if Properties.isWin then "Main.bat" else "Main")
      expect(os.isFile(launcher))
      val output = TestUtil.stableStdout(TestUtil.maybeUseBash(launcher)(cwd = root))
      expect(output == s"$message, user manifest found: true")
    }
  }

  for (javaVersion <- Constants.allJavaVersions.filter(_ >= Constants.jep512MinJavaVersion)) {
    test(s"package --assembly of an instance main runs on JDK $javaVersion") {
      TestUtil.retryOnCi() {
        TestInputs(
          os.rel / "A.scala" -> "class A { def main(): Unit = println(1) }"
        ).fromRoot { root =>
          os.proc(
            TestUtil.cli,
            "--power",
            "package",
            extraOptions,
            ".",
            "--assembly",
            "--jvm",
            TestUtil.jvmId(javaVersion),
            "-o",
            "app.jar"
          ).call(cwd = root, stdin = os.Inherit, stdout = os.Inherit)
          val javaHome = os.Path(
            stableStdoutOf(TestUtil.cs, "java-home", "--jvm", TestUtil.jvmId(javaVersion))(),
            os.pwd
          )
          val res = stableStdoutOf(javaHome / "bin" / "java", "-jar", root / "app.jar")(cwd = root)
          expect(res == "1")
        }
      }
    }

    test(s"package bootstrap rejects an instance main on JDK $javaVersion") {
      TestUtil.retryOnCi() {
        TestInputs(
          os.rel / "A.scala" -> "class A { def main(): Unit = println(1) }"
        ).fromRoot { root =>
          val res = os.proc(
            TestUtil.cli,
            "--power",
            "package",
            extraOptions,
            ".",
            "--jvm",
            TestUtil.jvmId(javaVersion),
            "-o",
            "app"
          ).call(cwd = root, mergeErrIntoOut = true, check = false)
          expect(res.exitCode != 0)
          val out = res.out.text()
          expect(out.contains("JEP 512") || out.contains("instance/no-arg"))
          expect(out.contains("--assembly") || out.contains("--library"))
        }
      }
    }
  }
}
