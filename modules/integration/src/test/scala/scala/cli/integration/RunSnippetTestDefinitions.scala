package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.TestUtil.stableStdoutOf

trait RunSnippetTestDefinitions { this: RunTestDefinitions =>
  test("correctly run a script snippet") {
    emptyInputs.fromRoot { root =>
      val msg       = "Hello world"
      val quotation = TestUtil.argQuotationMark
      val res       =
        stableStdoutOf(
          TestUtil.cli,
          "run",
          "--script-snippet",
          s"println($quotation$msg$quotation)",
          extraOptions
        )(cwd = root)
      expect(res == msg)
    }
  }

  test("correctly run a scala snippet") {
    emptyInputs.fromRoot { root =>
      val msg       = "Hello world"
      val quotation = TestUtil.argQuotationMark
      val res       =
        stableStdoutOf(
          TestUtil.cli,
          "run",
          "--scala-snippet",
          s"object Hello extends App { println($quotation$msg$quotation) }",
          extraOptions
        )(cwd = root)
      expect(res == msg)
    }
  }

  test("correctly run a java snippet") {
    emptyInputs.fromRoot { root =>
      val quotation = TestUtil.argQuotationMark
      val msg       = "Hello world"
      val res       = stableStdoutOf(
        TestUtil.cli,
        "run",
        "--java-snippet",
        s"public class Main { public static void main(String[] args) { System.out.println($quotation$msg$quotation); } }",
        extraOptions
      )(cwd = root)
      expect(res == msg)
    }
  }

  for (javaVersion <- Constants.allJavaVersions.filter(_ >= Constants.jep512MinJavaVersion))
    defaultScalaVersionOnlyTest(s"correctly run a compact java snippet on JDK $javaVersion") {
      TestUtil.retryOnCi() {
        emptyInputs.fromRoot { root =>
          val quotation = TestUtil.argQuotationMark
          val msg       = "snippet"
          val res       = stableStdoutOf(
            TestUtil.cli,
            "run",
            "--java-snippet",
            s"void main() { System.out.println($quotation$msg$quotation); }",
            "--jvm",
            TestUtil.jvmId(javaVersion)
          )(cwd = root)
          expect(res == msg)
        }
      }
    }

  // java-class-name regressions are independent of the Scala version
  if scalaVersionArgs.isEmpty then {

    /** Runs a Java source whose class name has to be inferred by java-class-name. The sources avoid
      * string literals, so that they can be passed on the command line on all platforms.
      */
    def javaSnippetTest(
      description: String,
      source: String,
      expectedOutput: String,
      jvmOptions: Seq[String] = Nil
    ): Unit =
      test(s"java snippet: $description") {
        emptyInputs.fromRoot { root =>
          val res =
            os.proc(TestUtil.cli, "run", "--java-snippet", source, extraOptions, jvmOptions)
              .call(cwd = root, stderr = os.Pipe)
          expect(TestUtil.stableStdout(res) == expectedOutput)
          // java-class-name used to report Java parser errors (e.g. for compact sources) to stderr
          expect(!res.err.text().contains("-- Error:"))
        }
      }

    // https://github.com/VirtusLab/scala-cli/issues/4514
    javaSnippetTest(
      description = "public enum with methods",
      source =
        "public enum Color { RED, GREEN; public static void main(String[] args) { System.out.println(RED); } }",
      expectedOutput = "RED"
    )
    // https://github.com/VirtusLab/scala-cli/issues/4516
    javaSnippetTest(
      description = "public record with primitive components",
      source =
        "public record Point(int x, int y) { public static void main(String[] args) { System.out.println(new Point(1, 2)); } }",
      expectedOutput = "Point[x=1, y=2]"
    )
    // https://github.com/VirtusLab/scala-cli/issues/4515
    javaSnippetTest(
      description = "public class after a package-private one in a package",
      source =
        """package demo;
          |class Helper { static int answer() { return 42; } }
          |public class Main { public static void main(String[] args) { System.out.println(Helper.answer()); } }
          |""".stripMargin,
      expectedOutput = "42"
    )
    // JEP 512: the implicit class of a compact source file is named after the generated source file
    javaSnippetTest(
      description = "compact source file with a public class before main",
      source =
        """public class Helper { static int answer() { return 42; } }
          |void main() { System.out.println(getClass().getName() + ' ' + Helper.answer()); }
          |""".stripMargin,
      expectedOutput = "java_snippet 42",
      jvmOptions = Seq("--jvm", TestUtil.jvmId(Constants.jep512MinJavaVersion))
    )
  }

  test("correctly run a markdown snippet") {
    emptyInputs.fromRoot { root =>
      val msg       = "Hello world"
      val quotation = TestUtil.argQuotationMark
      val res       =
        stableStdoutOf(
          TestUtil.cli,
          "--power",
          "run",
          "--markdown-snippet",
          s"""# A Markdown snippet
             |With some scala code
             |```scala
             |println($quotation$msg$quotation)
             |```""".stripMargin,
          extraOptions
        )(cwd = root)
      expect(res == msg)
    }
  }

  test("correctly run a markdown snippet with a java code block") {
    emptyInputs.fromRoot { root =>
      val msg       = "Hello world"
      val quotation = TestUtil.argQuotationMark
      val res       =
        stableStdoutOf(
          TestUtil.cli,
          "--power",
          "run",
          "--markdown-snippet",
          s"""# A Markdown snippet
             |With some Java code
             |```java
             |public class Main {
             |  public static void main(String[] args) {
             |    System.out.println($quotation$msg$quotation);
             |  }
             |}
             |```""".stripMargin,
          extraOptions
        )(cwd = root)
      expect(res == msg)
    }
  }

  test("correctly run multiple snippets") {
    emptyInputs.fromRoot { root =>
      val quotation = TestUtil.argQuotationMark

      val scriptSnippetOption                                      = "--script-snippet"
      val scriptMessages @ Seq(scriptMsg1, scriptMsg2, scriptMsg3) =
        Seq("hello script 1", "hello script 2", "hello script 3")
      val script0 =
        s"""def printAll(): Unit = println(
           |  Seq(
           |    snippet1.scriptMsg1, snippet2.scriptMsg2, snippet3.scriptMsg3,
           |    ScalaSnippet1.msg, ScalaSnippet2.msg, ScalaSnippet3.msg,
           |    JavaSnippet1.msg, JavaSnippet2.msg, JavaSnippet3.msg
           |  ).mkString($quotation;$quotation)
           |)""".stripMargin
      val script1 = s"def scriptMsg1: String = $quotation$scriptMsg1$quotation"
      val script2 = s"def scriptMsg2: String = $quotation$scriptMsg2$quotation"
      val script3 = s"def scriptMsg3: String = $quotation$scriptMsg3$quotation"

      val scalaSnippetOption                                   = "--scala-snippet"
      val scalaMessages @ Seq(scalaMsg1, scalaMsg2, scalaMsg3) =
        Seq("hello scala 1", "hello scala 2", "hello scala 3")
      val scala0 = "object SnippetMain extends App { snippet.printAll() }"
      val scala1 = s"object ScalaSnippet1 { def msg: String = $quotation$scalaMsg1$quotation }"
      val scala2 = s"object ScalaSnippet2 { def msg: String = $quotation$scalaMsg2$quotation }"
      val scala3 = s"object ScalaSnippet3 { def msg: String = $quotation$scalaMsg3$quotation }"

      val javaSnippetOption                                = "--java-snippet"
      val javaMessages @ Seq(javaMsg1, javaMsg2, javaMsg3) =
        Seq("hello scala 1", "hello scala 2", "hello scala 3")
      val java1 =
        s"public class JavaSnippet1 { public static String msg = $quotation$javaMsg1$quotation; }"
      val java2 =
        s"public class JavaSnippet2 { public static String msg = $quotation$javaMsg2$quotation; }"
      val java3 =
        s"public class JavaSnippet3 { public static String msg = $quotation$javaMsg3$quotation; }"

      val expectedOutput = (scriptMessages ++ scalaMessages ++ javaMessages).mkString(";")

      val res = stableStdoutOf(
        TestUtil.cli,
        "run",
        scriptSnippetOption,
        script0,
        scriptSnippetOption,
        script1,
        scriptSnippetOption,
        script2,
        scriptSnippetOption,
        script3,
        scalaSnippetOption,
        scala0,
        scalaSnippetOption,
        scala1,
        scalaSnippetOption,
        scala2,
        scalaSnippetOption,
        scala3,
        javaSnippetOption,
        java1,
        javaSnippetOption,
        java2,
        javaSnippetOption,
        java3,
        extraOptions
      )(cwd = root)
      expect(res == expectedOutput)
    }
  }
  test("running a script snippet should not create the workspace dir in cwd") {
    emptyInputs.fromRoot { root =>
      val quotation = TestUtil.argQuotationMark
      val msg       = "Hello World from snippet"
      // no sub-command: defaults to `run` when a snippet is passed with -e
      val res = stableStdoutOf(
        TestUtil.cli,
        "-e",
        s"println($quotation$msg$quotation)",
        extraOptions
      )(cwd = root)
      expect(res == msg)
      expect(!os.exists(root / Constants.workspaceDirName))
    }
  }
  test("running a script snippet with one source file should create the workspace dir in cwd") {
    val inputs = TestInputs(
      os.rel / "Hello.scala" ->
        s"""object Hello {
           | val hello = "Hello World"
           |}""".stripMargin
    )
    inputs.fromRoot { root =>
      stableStdoutOf(TestUtil.cli, "-e", s"println(Hello.hello)", ".", extraOptions)(cwd = root)
      expect(os.exists(root / Constants.workspaceDirName))
    }
  }
}
