package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.TestUtil.stableStdoutOf
import scala.util.Properties

class RunTestsDefault extends RunTestDefinitions
    with RunWithWatchTestDefinitions
    with TestDefault {

  private def lazyValsUnsafeTest(libScalaVersion: String, slothFlag: String): Unit =
    test(
      s"$libScalaVersion lazy vals dont warn about sun.misc.Unsafe on JDK $latestJava ($slothFlag)"
    ) {
      val expectedMessage = "Hello"
      TestInputs.empty.fromRoot { root =>
        val (dep, repoDir) = publishLazyValsLib(libScalaVersion, root)
        os.write(
          root / "script.sc",
          s"""//> using dep $dep
             |println(lazyvalslib.LazyValsLib.greeting)
             |""".stripMargin
        )
        val r = os.proc(
          TestUtil.cli,
          extraOptions,
          "--power",
          slothFlag,
          "script.sc",
          "--repository",
          repoDir.toNIO.toUri.toASCIIString,
          "--jvm",
          latestJvmId
        ).call(cwd = root, stderr = os.Pipe)
        expect(TestUtil.stableStdout(r) == expectedMessage)
        expect(!r.err.trim().contains("sun.misc.Unsafe"))
      }
    }

  private val highest30 = Constants.legacyScala3Versions
    .filter(_.startsWith("3.0."))
    .maxBy(_.coursierVersion)
  for slothFlag <- Seq("--sloth", "--sloth-agent") do
    lazyValsUnsafeTest(highest30, slothFlag)
    lazyValsUnsafeTest(Constants.scala3LegacyLts, slothFlag)

  test("--sloth and --sloth-agent together warn they are mutually redundant") {
    val expectedMessage = "Hello"
    TestInputs(
      os.rel / "hello.sc" -> s"""println("$expectedMessage")"""
    ).fromRoot { root =>
      val r = os.proc(
        TestUtil.cli,
        "--power",
        "--sloth",
        "--sloth-agent",
        "--suppress-experimental-feature-warning",
        "hello.sc"
      ).call(cwd = root, mergeErrIntoOut = true)
      expect(r.out.trim().contains(expectedMessage))
      expect(r.out.trim().contains("mutually redundant"))
    }
  }

  test(
    s"user code ${Constants.scala3LegacyLts} lazy vals dont warn about sun.misc.Unsafe on JDK $latestJava (--sloth)"
  ) {
    val expectedMessage = "Hello from user code"
    TestInputs.empty.fromRoot { root =>
      os.write(
        root / "Main.scala",
        s"""object Main {
           |  lazy val greeting: String = "$expectedMessage"
           |  def main(args: Array[String]): Unit = println(greeting)
           |}
           |""".stripMargin
      )
      val r = os.proc(
        TestUtil.cli,
        "--power",
        "--sloth",
        ".",
        "--scala",
        Constants.scala3LegacyLts,
        "--jvm",
        latestJvmId
      ).call(cwd = root, mergeErrIntoOut = true)
      expect(r.out.trim().contains(expectedMessage))
      expect(!r.out.trim().contains("sun.misc.Unsafe"))
    }
  }

  test(
    s"run reflects --sloth toggle for ${Constants.scala3LegacyLts} lazy vals on JDK $latestJava"
  ) {
    val expectedMessage = "Hello from toggle"
    TestInputs(
      os.rel / "Main.scala" ->
        s"""object Main {
           |  lazy val greeting: String = "$expectedMessage"
           |  def main(args: Array[String]): Unit = println(greeting)
           |}
           |""".stripMargin
    ).fromRoot { root =>
      val withSloth = os.proc(
        TestUtil.cli,
        "--power",
        "run",
        extraOptions,
        slothOptions,
        "--scala",
        Constants.scala3LegacyLts,
        "--jvm",
        latestJvmId,
        "."
      ).call(cwd = root, stderr = os.Pipe)
      expect(withSloth.out.trim().contains(expectedMessage))
      expect(!withSloth.err.trim().contains("sun.misc.Unsafe"))

      val withoutSloth = os.proc(
        TestUtil.cli,
        "--power",
        "run",
        extraOptions,
        "--scala",
        Constants.scala3LegacyLts,
        "--jvm",
        latestJvmId,
        "."
      ).call(cwd = root, stderr = os.Pipe)
      expect(withoutSloth.out.trim().contains(expectedMessage))
      expect(withoutSloth.err.trim().contains("sun.misc.Unsafe"))
    }
  }

  test("run js --sloth warns that sloth is not applicable") {
    TestInputs(
      os.rel / "Main.scala" ->
        s"""//> using scala ${Constants.scala3LegacyLts}
           |//> using platform scala-js
           |import scala.scalajs.js
           |
           |object Main {
           |  def main(args: Array[String]): Unit =
           |    js.Dynamic.global.console.log("Hello")
           |}
           |""".stripMargin
    ).fromRoot { root =>
      val r = os.proc(
        TestUtil.cli,
        "--power",
        "run",
        extraOptions,
        "--sloth",
        "--suppress-experimental-feature-warning",
        "--js",
        "."
      ).call(cwd = root, mergeErrIntoOut = true)
      expect(r.out.trim().contains(slothNoOpWarnPrefix))
      expect(r.out.trim().contains("Scala.js"))
    }
  }

  test("run native --sloth warns that sloth is not applicable") {
    TestUtil.retryOnCi() {
      TestInputs(
        os.rel / "Main.scala" ->
          s"""//> using scala ${Constants.scala3LegacyLts}
             |//> using platform scala-native
             |object Main {
             |  def main(args: Array[String]): Unit = println("Hello")
             |}
             |""".stripMargin
      ).fromRoot { root =>
        val r = os.proc(
          TestUtil.cli,
          "--power",
          "run",
          extraOptions,
          "--sloth",
          "--suppress-experimental-feature-warning",
          "--native",
          "."
        ).call(cwd = root, mergeErrIntoOut = true)
        expect(r.out.trim().contains(slothNoOpWarnPrefix))
        expect(r.out.trim().contains("Scala Native"))
      }
    }
  }

  test(
    s"run --sloth preserves user META-INF/MANIFEST.MF for ${Constants.scala3LegacyLts}"
  ) {
    val expectedMessage = "Hello with manifest"
    TestInputs(
      os.rel / "Main.scala" ->
        s"""//> using resourceDir resources
           |object Main {
           |  lazy val greeting: String = "$expectedMessage"
           |  def main(args: Array[String]): Unit = println(greeting)
           |}
           |""".stripMargin,
      os.rel / "resources" / "META-INF" / "MANIFEST.MF" -> userManifestResourceContent
    ).fromRoot { root =>
      val r = os.proc(
        TestUtil.cli,
        "--power",
        "run",
        extraOptions,
        slothOptions,
        "--scala",
        Constants.scala3LegacyLts,
        "."
      ).call(cwd = root, stderr = os.Pipe)
      expect(r.out.trim().contains(expectedMessage))
    }
  }

  test(
    s"run --sloth --classpath non-.jar archive patches lazy vals on JDK $latestJava"
  ) {
    TestInputs(
      os.rel / "Main.scala" ->
        """import extlesslib.ExtLessLib
          |object Main {
          |  def main(args: Array[String]): Unit = println(ExtLessLib.greeting)
          |}
          |""".stripMargin
    ).fromRoot { root =>
      // Use a .zip suffix so the compiler accepts the archive on --classpath, while Sloth
      // must still recognize it by content rather than a `.jar` extension.
      val lib = packageLazyValsLibrary(Constants.scala3LegacyLts, root, root / "lib.zip")
      val r   = os.proc(
        TestUtil.cli,
        "--power",
        "run",
        extraOptions,
        slothOptions,
        "--classpath",
        lib,
        "--jvm",
        latestJvmId,
        "."
      ).call(cwd = root, stderr = os.Pipe)
      expect(r.out.trim().contains(signedLibMessage))
      expect(!r.err.trim().contains("sun.misc.Unsafe"))
    }
  }

  if !Properties.isWin then
    test(
      s"run --sloth --classpath preamble-carrying assembly patches and preserves preamble on JDK $latestJava"
    ) {
      TestInputs(
        os.rel / "Main.scala" ->
          """import extlesslib.ExtLessLib
            |object Main {
            |  def main(args: Array[String]): Unit = println(ExtLessLib.greeting)
            |}
            |""".stripMargin
      ).fromRoot { root =>
        val plainLib = packageLazyValsLibrary(Constants.scala3LegacyLts, root, root / "lib.jar")
        val preamble =
          """#!/usr/bin/env sh
            |exec java -jar "$0" "$@"
            |""".stripMargin
        val preambleJar = root / "lib-with-preamble.jar"
        os.write(
          preambleJar,
          preamble.getBytes(java.nio.charset.StandardCharsets.UTF_8) ++ os.read.bytes(plainLib)
        )
        os.perms.set(preambleJar, "rwxr-xr-x")

        val r = os.proc(
          TestUtil.cli,
          "--power",
          "run",
          extraOptions,
          slothOptions,
          "--classpath",
          preambleJar,
          "--jvm",
          latestJvmId,
          "."
        ).call(cwd = root, stderr = os.Pipe)
        expect(r.out.trim().contains(signedLibMessage))
        expect(!r.err.trim().contains("sun.misc.Unsafe"))

        val cp = stableStdoutOf(
          TestUtil.cli,
          "--power",
          "compile",
          extraOptions,
          slothOptions,
          "--print-class-path",
          "--classpath",
          preambleJar,
          "."
        )(cwd = root)
        val patchedEntry = cp.split(java.io.File.pathSeparator).toSeq
          .map(os.Path(_, root))
          .find(p => p.last == preambleJar.last && p.toString.contains(slothCacheSegment))
        expect(patchedEntry.isDefined)
        val patchedHead = os.read.bytes(patchedEntry.get, offset = 0, count = 2)
        expect(java.util.Arrays.equals(
          patchedHead,
          "#!".getBytes(java.nio.charset.StandardCharsets.UTF_8)
        ))
        expect(os.perms(patchedEntry.get).toString.contains("x"))
      }
    }

  def archLinuxTest(): Unit = {
    val message = "Hello from Scala CLI on Arch Linux"
    val inputs  = TestInputs(
      os.rel / "hello.sc" ->
        s"""println("$message")
           |""".stripMargin
    )
    val extraOptsStr = extraOptions.mkString(" ") /* meh escaping */
    inputs.fromRoot { root =>
      os.copy(os.Path(TestUtil.cli.head, os.pwd), root / "scala")
      val script =
        s"""#!/usr/bin/env sh
           |set -e
           |./scala --server=false $extraOptsStr . | tee -a output
           |""".stripMargin
      os.write(root / "script.sh", script)
      os.perms.set(root / "script.sh", "rwxr-xr-x")
      val termOpt = if (System.console() == null) Nil else Seq("-t")
      val cmd     = Seq[os.Shellable](
        "docker",
        "run",
        "--rm",
        termOpt,
        "-e",
        "SCALA_CLI_VENDORED_ZIS=true",
        "-v",
        s"$root:/data",
        "-w",
        "/data",
        ciOpt,
        Constants.dockerArchLinuxImage,
        "/data/script.sh"
      )
      val res = os.proc(cmd).call(cwd = root)
      System.err.println(res.out.text())
      val output = os.read(root / "output").trim
      expect(output == message)
    }
  }

  if (Properties.isLinux && TestUtil.isNativeCli)
    // TODO: restore this test once it gets reliable again
    test("arch linux".ignore) {
      archLinuxTest()
    }

  test("3.nightly") { // should run code using scala 3 nightly version
    TestInputs(os.rel / "sample.sc" -> """println("Hello World")""").fromRoot {
      root =>
        val res =
          stableStdoutOf(
            TestUtil.cli,
            "run",
            ".",
            "-S",
            "3.nightly",
            TestUtil.extraOptions
          )(cwd = root)
        expect(res == "Hello World")
    }
  }

  test("run a Java main class from the class path offline without fetching a Scala compiler") {
    val inputs = TestInputs(
      os.rel / "Hello.java" ->
        """public class Hello {
          |  public static void main(String[] args) {
          |    System.out.println("Hello from Java");
          |  }
          |}
          |""".stripMargin
    )
    inputs.fromRoot { root =>
      val jarPath = root / "hello.jar"
      os.proc(TestUtil.cli, "--power", "package", "Hello.java", "--library", "-o", jarPath)
        .call(cwd = root)
      val emptyCache = root / "empty-cache"
      os.makeDir(emptyCache)
      val res = os.proc(
        TestUtil.cli,
        "--power",
        "run",
        "--server=false",
        "--offline",
        "--java",
        "-cp",
        jarPath,
        "--main-class",
        "Hello"
      ).call(
        cwd = root,
        env = Map("COURSIER_CACHE" -> emptyCache.toString),
        stderr = os.Pipe,
        check = false
      )
      expect(res.exitCode == 0)
      expect(res.out.trim() == "Hello from Java")
      expect(!res.err.text().contains("scala3-compiler"))
    }
  }

  test("as jar") {
    val inputs = TestInputs(
      os.rel / "CheckCp.scala" ->
        s"""//> using dep com.lihaoyi::os-lib:${Constants.osLibVersion}
           |object CheckCp {
           |  def main(args: Array[String]): Unit = {
           |    val cp = sys.props("java.class.path")
           |      .split(java.io.File.pathSeparator)
           |      .toVector
           |      .map(os.Path(_, os.pwd))
           |    assert(cp.forall(os.isFile(_)), "Not only files")
           |  }
           |}
           |""".stripMargin
    )
    inputs.fromRoot { root =>
      val res = os.proc(TestUtil.cli, "run", extraOptions, ".")
        .call(cwd = root, mergeErrIntoOut = true, check = false)
      expect(res.exitCode != 0)
      val output = res.out.text()
      expect(output.contains("java.lang.AssertionError: assertion failed: Not only files"))

      os.proc(TestUtil.cli, "--power", "run", extraOptions, ".", "--as-jar")
        .call(cwd = root)
    }
  }

  test("as jar with user META-INF/MANIFEST.MF resource") {
    val message = "Hello from as-jar"
    val inputs  = TestInputs(
      os.rel / "Main.scala" ->
        s"""//> using resourceDir resources
           |object Main {
           |  def main(args: Array[String]): Unit = println("$message")
           |}
           |""".stripMargin,
      os.rel / "resources" / "META-INF" / "MANIFEST.MF" -> userManifestResourceContent
    )
    inputs.fromRoot { root =>
      val r =
        stableStdoutOf(TestUtil.cli, "--power", "run", extraOptions, ".", "--as-jar")(
          cwd = root,
          stderr = os.Pipe
        )
      expect(r == message)
    }
  }

  test("meaningful commas dont have to be escaped in using directive values") {
    val inputPath = os.rel / "example.scala"
    TestInputs(inputPath ->
      """//> using dep tabby:tabby:0.2.3,url=https://github.com/bjornregnell/tabby/releases/download/v0.2.3/tabby_3-0.2.3.jar
        |import tabby.Grid
        |@main def main = println(Grid("a", "b", "c")(1, 2, 3))
        |""".stripMargin).fromRoot { root =>
      val res = stableStdoutOf(TestUtil.cli, "run", extraOptions, inputPath)(cwd = root)
      val out = res
      expect(out.contains("a, b, c"))
    }
  }

  for {
    suppressDeprecatedWarnings <- Seq(true, false)
    suppressByConfig           <- if (suppressDeprecatedWarnings) Seq(true, false) else Seq(false)
    suppressWarningOptions =
      if (suppressDeprecatedWarnings && !suppressByConfig) Seq("--suppress-deprecated-warnings")
      else Seq.empty
    suppressedWarningText =
      suppressDeprecatedWarnings -> suppressByConfig match {
        case (true, true)  => "suppressed (by config)"
        case (true, false) => "suppressed (by command line option)"
        case (false, _)    => "reported"
      }
  }
    test(
      s"a deprecation warning should be $suppressedWarningText when using commas with space as separators in using directives"
    ) {
      val configFile = os.rel / "config" / "config.json"
      val configEnvs = Map("SCALA_CLI_CONFIG" -> configFile.toString())
      val inputPath  = os.rel / "example.sc"
      TestInputs(inputPath ->
        """//> using options -Werror, -Wconf:cat=deprecation:e, -Wconf:cat=unused:e
          |println("Deprecation warnings should have been printed")
          |""".stripMargin)
        .fromRoot { root =>
          if (suppressByConfig)
            os.proc(TestUtil.cli, "config", "suppress-warning.deprecated-features", "true")
              .call(cwd = root, env = configEnvs)
          val res = os.proc(TestUtil.cli, "run", extraOptions, inputPath, suppressWarningOptions)
            .call(cwd = root, stderr = os.Pipe, env = configEnvs)
          val err             = res.err.trim()
          val expectedWarning = "Use of commas as separators is deprecated"
          if (suppressDeprecatedWarnings) expect(!err.contains("deprecated"))
          else {
            expect(err.contains("deprecated"))
            expect(err.linesIterator.count(_.contains(expectedWarning)) == 2)
          }
        }
    }

  for {
    useTestScope <- Seq(true, false)
    fileName        = if (useTestScope) "example.test.scala" else "example.scala"
    scopeOptions    = if (useTestScope) Seq("--test") else Seq.empty
    scopeDesc       = if (useTestScope) "test" else "main"
    expectedMessage = "Hello, World!"
    platformOptions <- Seq(Seq("--native"), Seq("--js"), Nil)
    platformDesc = platformOptions.headOption.map {
      case "--native" => "Native"
      case "--js"     => "JS"
      case other      => other
    }.getOrElse("JVM")
    // the test scope only adds --test, which the JVM and JS cases cover: no need for a Native link
    if !(useTestScope && platformDesc == "Native")
    crossScalaVersions = Seq(actualScalaVersion, Constants.scala213, Constants.scala212)
    numberOfBuilds     = crossScalaVersions.size
    testInputs         = TestInputs(
      os.rel / "project.scala" -> s"//> using scala ${crossScalaVersions.mkString(" ")}",
      os.rel / fileName        ->
        s"""object Main extends App {
           |  println("$expectedMessage")
           |}
           |""".stripMargin
    )
  } {
    test(
      s"run --cross platform $platformDesc Scala ${crossScalaVersions.mkString(" ")} ($scopeDesc scope)"
    ) {
      TestUtil.retryOnCi() {
        testInputs.fromRoot { root =>
          val r =
            stableStdoutOf(
              TestUtil.cli,
              "run",
              ".",
              "--cross",
              "--power",
              extraOptions,
              scopeOptions,
              platformOptions
            )(cwd = root)
          expect(r.linesIterator.count(_.trim() == expectedMessage) ==
            numberOfBuilds)
        }
      }
    }

    test(
      s"run without --cross $platformDesc ${crossScalaVersions.mkString(" ")} ($scopeDesc scope)"
    ) {
      TestUtil.retryOnCi() {
        testInputs.fromRoot { root =>
          val r =
            os.proc(
              TestUtil.cli,
              "run",
              ".",
              extraOptions,
              scopeOptions,
              platformOptions
            )
              .call(cwd = root, stderr = os.Pipe)
          println(r.err.trim())
          expect(r.err.trim().contains(s"Defaulting to Scala $actualScalaVersion, $platformDesc"))
          expect(r.err.trim().contains(s"ignoring ${numberOfBuilds - 1} builds"))
          expect(TestUtil.stableStdout(r) == expectedMessage)
        }
      }
    }
  }

  for {
    scalaVersion <- TestUtil.legacyScalaVersionsOnePerMinor
    expectedMessage = "Hello, world!"
    expectedWarning =
      s"Defaulting to a legacy runner module version: ${Constants.runnerScala30LegacyVersion}"
  }
    test(
      s"run a simple hello world with the runner module on the classpath and Scala $scalaVersion (legacy)"
    ) {
      TestInputs(os.rel / "script.sc" -> s"""println("$expectedMessage")""").fromRoot { root =>
        val res =
          os.proc(TestUtil.cli, "run", ".", "-S", scalaVersion, TestUtil.extraOptions, "--runner")
            .call(cwd = root, stderr = os.Pipe)
        expect(TestUtil.stableStdout(res) == expectedMessage)
        expect(res.err.trim().contains(expectedWarning))
      }
    }

  for {
    buildServerOptions <- Seq(Nil, Seq("--server=false"))
    buildServerDesc =
      if buildServerOptions.isEmpty then "with build server" else "without build server"
  } {
    test(s"pure Java run has no Scala on classpath $buildServerDesc") {
      TestInputs(
        os.rel / "Main.java" ->
          """public class Main {
            |  public static void main(String[] args) {
            |    try {
            |      Class.forName("scala.Predef");
            |      throw new RuntimeException("Scala should not be on the classpath");
            |    } catch (ClassNotFoundException e) {
            |      System.out.println("No Scala on classpath!");
            |    }
            |  }
            |}
            |""".stripMargin
      ).fromRoot { root =>
        val res =
          os.proc(TestUtil.cli, "run", buildServerOptions, extraOptions, ".").call(cwd = root)
        expect(res.out.text().contains("No Scala on classpath!"))
      }
    }

    test(
      s"pure Java run has no Scala on classpath --jvm ${Constants.minimumJavaTestRunnerJava} $buildServerDesc"
    ) {
      val targetJvm = Constants.minimumJavaTestRunnerJava
      TestInputs(
        os.rel / "Main.java" ->
          s"""public class Main {
             |  public static void main(String[] args) {
             |    try {
             |      Class.forName("scala.Predef");
             |      throw new RuntimeException("Scala should not be on the classpath");
             |    } catch (ClassNotFoundException e) {
             |      System.out.println("No Scala on classpath with $targetJvm!");
             |    }
             |  }
             |}
             |""".stripMargin
      ).fromRoot { root =>
        val res =
          os.proc(
            TestUtil.cli,
            "run",
            buildServerOptions,
            extraOptions,
            ".",
            "--jvm",
            targetJvm
          ).call(cwd = root)
        expect(res.out.text().contains(s"No Scala on classpath with $targetJvm!"))
      }
    }
  }

  for {
    jvm <- Seq(
      Constants.allJavaVersions.filter(_ >= Constants.minimumRunnerJavaVersion).min,
      Constants.allJavaVersions.filter(_ < Constants.minimumRunnerJavaVersion).max
    )
    isLegacyJvm     = jvm < Constants.minimumRunnerJavaVersion
    legacyWarning   = "Defaulting to a legacy runner module version"
    expectationDesc = if isLegacyJvm then "falls back to a legacy version" else "runs"
  }
    test(s"runner module $expectationDesc on an older JVM ($jvm)") {
      TestUtil.retryOnCi() {
        val expectedMessage = "Hello, world!"
        TestInputs(os.rel / "script.sc" -> s"""println("$expectedMessage")""").fromRoot { root =>
          val res = os.proc(
            TestUtil.cli,
            "run",
            ".",
            "--runner",
            "-S",
            Constants.scala3LegacyLts,
            "--jvm",
            jvm,
            TestUtil.extraOptions
          ).call(cwd = root, stderr = os.Pipe)
          expect(TestUtil.stableStdout(res) == expectedMessage)
          if isLegacyJvm then
            expect(
              res.err.trim().contains(s"$legacyWarning: ${Constants.runnerJava8LegacyVersion}")
            )
          else expect(!res.err.trim().contains(legacyWarning))
        }
      }
    }
}
