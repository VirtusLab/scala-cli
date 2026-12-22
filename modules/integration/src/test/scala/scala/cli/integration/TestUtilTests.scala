package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

class TestUtilTests extends ScalaCliSuite {
  test("background thread stack traces are dropped") {
    val lines = Vector(
      "Compiling project (Scala 3.3.8, JVM (17))",
      "Compiled project (Scala 3.3.8, JVM (17))",
      """Exception in thread "delete-bloop-bsp-named-socket" java.nio.file.AccessDeniedException: C:\proc-2656""",
      "\tat java.base@17.0.9/sun.nio.fs.WindowsFileSystemProvider.implDelete(WindowsFileSystemProvider.java:275)",
      "",
      "\tat java.base@17.0.9/java.nio.file.Files.deleteIfExists(Files.java:1191)",
      "\t... 3 more"
    )
    val expected = Vector(
      "Compiling project (Scala 3.3.8, JVM (17))",
      "Compiled project (Scala 3.3.8, JVM (17))"
    )
    assertEquals(TestUtil.dropBackgroundThreadStackTraces(lines), expected)
  }

  test("main thread stack traces are kept") {
    val lines = Vector(
      """Exception in thread "main" java.lang.Exception: boom""",
      "\tat Main$.main(Main.scala:2)"
    )
    assertEquals(TestUtil.dropBackgroundThreadStackTraces(lines), lines)
  }

  test("output following a background thread stack trace is kept") {
    val lines = Vector(
      """Exception in thread "delete-bloop-bsp-named-socket" java.io.IOException: nope""",
      "\tat Foo$.bar(Foo.scala:1)",
      "Compilation failed"
    )
    assertEquals(
      TestUtil.dropBackgroundThreadStackTraces(lines),
      Vector("Compilation failed")
    )
  }

  test("JVM unified logging lines are dropped") {
    val lines = Vector(
      """[9.163s][warning][os,thread] Failed to start thread "Unknown thread" - pthread_create failed (EAGAIN) for attributes: stacksize: 1024k, guardsize: 4k, detached.""",
      "Hello, world!",
      "[0.012s][info ][gc     ] Using G1",
      "[0.5s][error][os] something"
    )
    assertEquals(TestUtil.dropJvmLogLines(lines), Vector("Hello, world!"))
  }

  test("regular output resembling JVM unified logging is kept") {
    val lines = Vector(
      "[warning] not a JVM log line",
      "[1, 2, 3]",
      "[info][gc] missing decorations"
    )
    assertEquals(TestUtil.dropJvmLogLines(lines), lines)
  }

  test("stable stdout drops JVM unified logging lines and keeps line separators") {
    val output =
      "Hello\r\n" +
        """[3.213s][warning][os,thread] Failed to start thread "Unknown thread" - pthread_create failed (EAGAIN) for attributes: stacksize: 1024k, guardsize: 4k, detached.""" +
        "\nworld\n"
    assertEquals(TestUtil.stableStdout(output), "Hello\r\nworld")
  }

  private val projectUrl = s"+https://github.com/${Constants.ghOrg}/${Constants.ghName}"

  for (sbtVersion, sbtProduct) <- Seq("2.1.3" -> "sbt/2.1", "1.13.2" -> "sbt/1.13") do
    test(s"sbt $sbtVersion User-Agent on the CI: sbt's own one, followed by Scala CLI's") {
      val userAgent = TestUtil.sbtUserAgent(sbtVersion, isCi = true)
      expect(userAgent.startsWith(s"$sbtProduct (+https://www.scala-sbt.org/) Scala-CLI/"))
      expect(userAgent.endsWith(s" ($projectUrl; ci; integration-tests)"))
    }

  test("sbt User-Agent off the CI has no ci comment token") {
    val userAgent = TestUtil.sbtUserAgent("2.1.3", isCi = false)
    expect(userAgent.startsWith("sbt/2.1 (+https://www.scala-sbt.org/) Scala-CLI/"))
    expect(userAgent.endsWith(s" ($projectUrl; integration-tests)"))
  }
}
