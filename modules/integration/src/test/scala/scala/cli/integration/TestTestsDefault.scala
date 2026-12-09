package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import java.io.File

import scala.cli.integration.Constants.{allJavaVersions, munitVersion}
import scala.cli.integration.TestUtil.{StringOps, stableStdoutOf}

class TestTestsDefault extends TestTestDefinitions with LazyValTests with TestDefault {

  // Sloth tests - only in default suite since they use hardcoded Scala versions
  private val latestJava  = Constants.allJavaVersions.max
  private val latestJvmId = TestUtil.jvmId(latestJava)

  private def testLazyValsUnsafe(libScalaVersion: String, slothFlag: String): Unit =
    test(
      s"test $libScalaVersion lazy vals dont warn about sun.misc.Unsafe on JDK $latestJava ($slothFlag)"
    ) {
      val expectedMessage = "Hello"
      val marker          = "TEST_BODY_EXECUTED"
      TestInputs.empty.fromRoot { root =>
        val (dep, repoDir) = publishLazyValsLib(libScalaVersion, root)
        os.write(
          root / "LazyValsTests.test.scala",
          s"""//> using dep $dep
             |//> using dep org.scalameta::munit::$munitVersion
             |
             |class LazyValsTests extends munit.FunSuite {
             |  test("lazy val from dependency") {
             |    assertEquals(lazyvalslib.LazyValsLib.greeting, "$expectedMessage")
             |    println("$marker")
             |    println(lazyvalslib.LazyValsLib.greeting)
             |  }
             |}
             |""".stripMargin
        )
        val r = os.proc(
          TestUtil.cli,
          "test",
          extraOptions,
          "--power",
          slothFlag,
          ".",
          "--repository",
          repoDir.toNIO.toUri.toASCIIString,
          "--jvm",
          latestJvmId
        ).call(cwd = root, stderr = os.Pipe)
        val out = TestUtil.stableStdout(r)
        expect(out.contains(marker))
        expect(out.contains(expectedMessage))
        expect(out.contains("1 total"))
        expect(!r.err.trim().contains("sun.misc.Unsafe"))
      }
    }

  private val highest30 = Constants.legacyScala3Versions
    .filter(_.startsWith("3.0."))
    .maxBy(_.coursierVersion)
  for slothFlag <- Seq("--sloth", "--sloth-agent") do
    testLazyValsUnsafe(highest30, slothFlag)
    testLazyValsUnsafe(Constants.scala3LegacyLts, slothFlag)

  // project classes are only patched for Scala < 3.8, so the LTS version is what exercises
  // patching of the very class dirs the test runner scans for suites
  for slothFlag <- Seq("--sloth", "--sloth-agent") do
    test(
      s"test user code ${Constants.scala3LegacyLts} lazy vals dont warn about sun.misc.Unsafe on JDK $latestJava ($slothFlag)"
    ) {
      val expectedMessage = "Hello from user test code"
      val marker          = "TEST_BODY_EXECUTED"
      TestInputs.empty.fromRoot { root =>
        os.write(
          root / "UserLazyVal.scala",
          s"""object UserLazyVal {
             |  lazy val greeting: String = "$expectedMessage"
             |}
             |""".stripMargin
        )
        os.write(
          root / "UserLazyValsTests.test.scala",
          s"""//> using dep org.scalameta::munit::$munitVersion
             |
             |class UserLazyValsTests extends munit.FunSuite {
             |  test("user code lazy val") {
             |    println("$marker")
             |    assertEquals(UserLazyVal.greeting, "$expectedMessage")
             |  }
             |}
             |""".stripMargin
        )
        val r = os.proc(
          TestUtil.cli,
          "test",
          extraOptions,
          "--power",
          slothFlag,
          ".",
          "--scala",
          Constants.scala3LegacyLts,
          "--jvm",
          latestJvmId
        ).call(cwd = root, stderr = os.Pipe)
        val out = TestUtil.stableStdout(r)
        expect(r.exitCode == 0)
        expect(out.contains(marker))
        expect(out.contains("1 total"))
        expect(!r.err.trim().contains("sun.misc.Unsafe"))
      }
    }

  test("test js --sloth warns that sloth is not applicable") {
    TestInputs(
      os.rel / "HelloTests.test.scala" ->
        s"""//> using scala ${Constants.scala3LegacyLts}
           |//> using platform scala-js
           |//> using dep org.scalameta::munit::$munitVersion
           |
           |class HelloTests extends munit.FunSuite {
           |  test("hello") {
           |    assertEquals(1, 1)
           |  }
           |}
           |""".stripMargin
    ).fromRoot { root =>
      val r = os.proc(
        TestUtil.cli,
        "test",
        "--power",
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

  test("test native --sloth warns that sloth is not applicable") {
    TestUtil.retryOnCi() {
      TestInputs(
        os.rel / "HelloTests.test.scala" ->
          s"""//> using scala ${Constants.scala3LegacyLts}
             |//> using platform scala-native
             |//> using dep org.scalameta::munit::$munitVersion
             |
             |class HelloTests extends munit.FunSuite {
             |  test("hello") {
             |    assertEquals(1, 1)
             |  }
             |}
             |""".stripMargin
      ).fromRoot { root =>
        val r = os.proc(
          TestUtil.cli,
          "test",
          "--power",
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

  test("Pure Java with Scala tests") {
    val inputs = TestInputs(
      os.rel / "Messages.java" ->
        """package messages;
          |
          |public final class Messages {
          |  public final static String HELLO = "Hello";
          |}
          |""".stripMargin,
      os.rel / "test" / "MessagesTests.scala" ->
        s"""//> using scala 2.13
           |//> using dep com.lihaoyi::utest::${Constants.utestVersion}
           |package messages
           |package tests
           |import utest._
           |
           |object MessagesTests extends TestSuite {
           |  val tests = Tests {
           |    test("hello") {
           |      assert(Messages.HELLO == "Hello")
           |    }
           |  }
           |}
           |""".stripMargin
    )

    inputs.fromRoot { root =>
      val compileRes = stableStdoutOf(
        TestUtil.cli,
        "compile",
        "--print-class-path",
        extraOptions,
        "."
      )(cwd = root)
      val cp = compileRes.split(File.pathSeparator)
      expect(cp.length == 1) // only class dir, no scala JARs
      os.proc(TestUtil.cli, "test", extraOptions, ".")
        .call(cwd = root, stdout = os.Inherit)
    }
  }

  test(
    s"successful test --cross $actualScalaVersion with ${Constants.scala213} and ${Constants.scala212}"
  ) {
    val crossVersions   = Seq(actualScalaVersion, Constants.scala213, Constants.scala212)
    val expectedMessage = "Hello"
    TestInputs(
      os.rel / "Cross.test.scala" ->
        s"""//> using dep org.scalameta::munit::$munitVersion
           |class MyTests extends munit.FunSuite {
           |  test("foo") {
           |    assert(2 + 2 == 4)
           |    println("$expectedMessage")
           |  }
           |}
           |""".stripMargin,
      os.rel / "project.scala" -> s"//> using scala ${crossVersions.mkString(" ")}"
    ).fromRoot { root =>
      val output = os.proc(TestUtil.cli, "test", extraOptions, ".", "--cross", "--power")
        .call(cwd = root).out.text()
      expect(output.contains(expectedMessage))
      expect(output.countOccurrences(expectedMessage) == crossVersions.length)
    }
  }

  for {
    scalaVersion <- TestUtil.legacyScalaVersionsOnePerMinor
    expectedMessage = "Hello, world!"
    expectedWarning =
      s"Defaulting to a legacy test-runner module version: ${Constants.runnerScala30LegacyVersion}"
  }
    test(s"run a simple test with Scala $scalaVersion (legacy)") {
      TestInputs(os.rel / "example.test.scala" ->
        // using JUnit to work around TASTy and macro incompatibilities
        s"""//> using dep com.novocode:junit-interface:0.11
           |import org.junit.Test
           |
           |class MyTests {
           |  @Test
           |  def foo(): Unit = {
           |    assert(2 + 2 == 4)
           |    println("$expectedMessage")
           |  }
           |}
           |""".stripMargin).fromRoot { root =>
        val res =
          os.proc(TestUtil.cli, "test", ".", "-S", scalaVersion, TestUtil.extraOptions)
            .call(cwd = root, stderr = os.Pipe)
        val out = TestUtil.stableStdout(res)
        expect(out.contains(expectedMessage))
        val err = res.err.trim()
        expect(err.contains(expectedWarning))
        expect(err.countOccurrences(expectedWarning) == 1)
      }
    }

  for {
    buildServerOptions <- Seq(Nil, Seq("--server=false"))
    buildServerDesc =
      if buildServerOptions.isEmpty then "with build server" else "without build server"
  } {
    test(s"pure Java test with JUnit has no Scala on classpath $buildServerDesc") {
      TestInputs(
        os.rel / "test" / "MyTests.java" ->
          """//> using test.dep junit:junit:4.13.2
            |//> using test.dep com.novocode:junit-interface:0.11
            |import org.junit.Test;
            |import static org.junit.Assert.assertEquals;
            |
            |public class MyTests {
            |  @Test
            |  public void foo() {
            |    try {
            |      Class.forName("scala.Predef");
            |      throw new AssertionError("Scala should not be on the classpath");
            |    } catch (ClassNotFoundException e) {
            |      // expected
            |    }
            |    assertEquals(4, 2 + 2);
            |    System.out.println("No Scala on classpath!");
            |  }
            |}
            |""".stripMargin
      ).fromRoot { root =>
        val res =
          os.proc(TestUtil.cli, "test", extraOptions, buildServerOptions, ".").call(cwd = root)
        expect(res.out.text().contains("No Scala on classpath!"))
      }
    }

    for (targetJvm <- Seq(allJavaVersions.min, Constants.minimumJavaTestRunnerJava).distinct)
      test(
        s"pure Java test with JUnit has no Scala on classpath with --jvm $targetJvm $buildServerDesc"
      ) {
        TestInputs(
          os.rel / "test" / "MyTests.java" ->
            s"""//> using test.dep junit:junit:4.13.2
               |//> using test.dep com.novocode:junit-interface:0.11
               |import org.junit.Test;
               |import static org.junit.Assert.assertEquals;
               |
               |public class MyTests {
               |  @Test
               |  public void foo() {
               |    try {
               |      Class.forName("scala.Predef");
               |      throw new AssertionError("Scala should not be on the classpath");
               |    } catch (ClassNotFoundException e) {
               |      // expected
               |    }
               |    assertEquals(4, 2 + 2);
               |    System.out.println("No Scala on classpath with $targetJvm!!");
               |  }
               |}
               |""".stripMargin
        ).fromRoot { root =>
          val res =
            os.proc(
              TestUtil.cli,
              "test",
              extraOptions,
              buildServerOptions,
              ".",
              "--jvm",
              targetJvm
            ).call(cwd = root)
          expect(res.out.text().contains(s"No Scala on classpath with $targetJvm!"))
        }
      }
  }
}
