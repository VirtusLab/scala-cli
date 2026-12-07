package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.TestUtil.stableStdoutOf

class MarkdownTests extends ScalaCliSuite {
  test("run a simple .md file with a scala script snippet") {
    val expectedOutput = "Hello"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |A simple scala script snippet.
           |```scala
           |println("$expectedOutput")
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == expectedOutput)
    }
  }

  test("run a simple .md file with a scala raw snippet") {
    val expectedOutput = "Hello"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |A simple scala raw snippet.
           |```scala raw
           |object Hello extends App {
           |  println("$expectedOutput")
           |}
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == expectedOutput)
    }
  }

  test("run a simple .md file with multiple interdependent scala snippets") {
    val expectedOutput = "Hello"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |## 1
           |message case class
           |```scala
           |case class Message(value: String)
           |```
           |## 2
           |message declaration
           |```scala
           |val message = Message("$expectedOutput")
           |```
           |
           |## 3
           |output
           |```scala
           |println(message.value)
           |```
           |
           |##
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == expectedOutput)
    }
  }

  test("run a simple .md file with multiple scala snippets resetting the context") {
    val msg1           = "Hello"
    val msg2           = "world"
    val expectedOutput = s"$msg1 $msg2"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |## Scope 0
           |```scala
           |val msg = "$msg1"
           |```
           |
           |## Scope 1
           |```scala reset
           |val msg = " "
           |```
           |
           |## Scope 2
           |```scala reset
           |val msg = "$msg2"
           |```
           |
           |## Output
           |```scala reset
           |val msg = Scope.msg + Scope1.msg + Scope2.msg
           |println(msg)
           |```
           |##
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == expectedOutput)
    }
  }

  test("run markdown alongside other sources") {
    val msg1           = "Hello"
    val msg2           = " "
    val msg3           = "world"
    val msg4           = "!"
    val expectedOutput = msg1 + msg2 + msg3 + msg4
    TestInputs(
      os.rel / "ScalaMessage.scala" -> "case class ScalaMessage(value: String)",
      os.rel / "JavaMessage.java"   ->
        """public class JavaMessage {
          |  public String value;
          |  public JavaMessage(String value) {
          |    this.value = value;
          |  }
          |}
          |""".stripMargin,
      os.rel / "scripts" / "script.sc" -> "case class ScriptMessage(value: String)",
      os.rel / "Main.md"               ->
        s"""# Main
           |Run it all from a snippet.
           |```scala
           |val javaMsg = new JavaMessage("$msg1")
           |val scalaMsg = ScalaMessage("$msg2")
           |val snippetMsg = snippet.SnippetMessage("$msg3")
           |val scriptMsg = scripts.script.ScriptMessage("$msg4")
           |val msg = javaMsg.value + scalaMsg.value + snippetMsg.value + scriptMsg.value
           |println(msg)
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val snippetCode = "case class SnippetMessage(value: String)"
      val result      =
        stableStdoutOf(
          TestUtil.cli,
          "--power",
          ".",
          "-e",
          snippetCode,
          "--markdown",
          "--main-class",
          "Main_md"
        )(cwd = root)
      expect(result == expectedOutput)
    }
  }
  test("run a simple .md file with a using directive in a scala script snippet") {
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |A simple scala script snippet.
           |```scala
           |//> using dep com.lihaoyi::os-lib:${Constants.osLibVersion}
           |println(os.pwd)
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == root.toString())
    }
  }

  test("run a simple .md file with a using directive in a scala raw snippet") {
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |A simple scala raw snippet.
           |```scala raw
           |//> using dep com.lihaoyi::os-lib:${Constants.osLibVersion}
           |object Hello extends App {
           |  println(os.pwd)
           |}
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == root.toString())
    }
  }

  test("run a simple .md file with multiple using directives spread across scala script snippets") {
    val msg1 = "Hello"
    val msg2 = "world"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |Let's try to spread the using directives into multiple simple `scala` code blocks of various kinds.
           |
           |## Circe
           |Let's depend on `circe-parser` in this one.
           |```scala
           |//> using dep io.circe::circe-parser:0.14.3
           |import io.circe._, io.circe.parser._
           |val json = \"\"\"{ "message": "$msg1"}\"\"\"
           |val parsed = parse(json).getOrElse(Json.Null)
           |val msg = parsed.hcursor.downField("message").as[String].getOrElse("")
           |println(msg)
           |```
           |
           |## `pprint`
           |And `pprint`, too.
           |```scala
           |//> using dep com.lihaoyi::pprint:${Constants.pprintVersion}
           |pprint.PPrinter.BlackWhite.pprintln("$msg2")
           |```
           |
           |## `os-lib`
           |And then on `os-lib`, just because.
           |And let's reset the scope for good measure, too.
           |```scala reset
           |//> using dep com.lihaoyi::os-lib:${Constants.osLibVersion}
           |val msg = os.pwd.toString
           |println(msg)
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result         = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      val expectedOutput =
        s"""$msg1
           |"$msg2"
           |$root""".stripMargin
      expect(result == expectedOutput)
    }
  }

  test("run a simple .md file with multiple using directives spread across scala raw snippets") {
    val msg1 = "Hello"
    val msg2 = "world"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |Let's try to spread the using directives into multiple simple `scala` code blocks of various kinds.
           |
           |## Circe
           |Let's depend on `circe-parser` in this one.
           |```scala raw
           |//> using dep io.circe::circe-parser:0.14.3
           |
           |object CirceSnippet {
           |  import io.circe._, io.circe.parser._
           |
           |  def printStuff(): Unit = {
           |    val json = \"\"\"{ "message": "$msg1"}\"\"\"
           |    val parsed = parse(json).getOrElse(Json.Null)
           |    val msg = parsed.hcursor.downField("message").as[String].getOrElse("")
           |    println(msg)
           |  }
           |}
           |```
           |
           |## `pprint`
           |And `pprint`, too.
           |```scala raw
           |//> using dep com.lihaoyi::pprint:${Constants.pprintVersion}
           |object PprintSnippet {
           |  def printStuff(): Unit =
           |    pprint.PPrinter.BlackWhite.pprintln("$msg2")
           |}
           |```
           |
           |## `os-lib`
           |And then on `os-lib`, just because.
           |And let's reset the scope for good measure, too.
           |```scala raw
           |//> using dep com.lihaoyi::os-lib:${Constants.osLibVersion}
           |
           |object OsLibSnippet extends App {
           |  CirceSnippet.printStuff()
           |  PprintSnippet.printStuff()
           |  println(os.pwd)
           |}
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result         = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      val expectedOutput =
        s"""$msg1
           |"$msg2"
           |$root""".stripMargin
      expect(result == expectedOutput)
    }
  }
  test("run a simple .md file with a java snippet") {
    val expectedOutput = "Hello from Java"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |A simple Java snippet.
           |```java
           |public class Main {
           |  public static void main(String[] args) {
           |    System.out.println("$expectedOutput");
           |  }
           |}
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == expectedOutput)
    }
  }

  for (javaVersion <- Constants.allJavaVersions.filter(_ >= Constants.jep512MinJavaVersion))
    test(s"run a .md file with a compact java snippet on JDK $javaVersion") {
      TestUtil.retryOnCi() {
        TestInputs(
          os.rel / "sample.md" ->
            """# Sample
              |```java
              |void main() { System.out.println("md-compact"); }
              |```
              |""".stripMargin
        ).fromRoot { root =>
          val result =
            stableStdoutOf(
              TestUtil.cli,
              "sample.md",
              "--jvm",
              TestUtil.jvmId(javaVersion)
            )(cwd =
              root
            )
          expect(result == "md-compact")
        }
      }
    }

  /** Runs a Markdown file with a Java snippet whose class name has to be inferred by
    * java-class-name.
    */
  private def javaSnippetTest(
    description: String,
    source: String,
    expectedOutput: String,
    jvmOptions: Seq[String] = Nil
  ): Unit =
    test(s"run a .md file with a java snippet: $description") {
      TestInputs(
        os.rel / "sample.md" ->
          s"""# Sample
             |```java
             |$source
             |```
             |""".stripMargin
      ).fromRoot { root =>
        val res = os.proc(TestUtil.cli, "sample.md", jvmOptions)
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
    expectedOutput = "sample_md_snippet0 42",
    jvmOptions = Seq("--jvm", TestUtil.jvmId(Constants.jep512MinJavaVersion))
  )

  test("run a .md file with scala and java snippets") {
    val expectedOutput = "Hello world"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |```java
           |public class Greeter {
           |  public static String greet() { return "world"; }
           |}
           |```
           |
           |```scala
           |println("Hello " + Greeter.greet())
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == expectedOutput)
    }
  }

  test("run a .md file with scala and java snippets, both with main methods, main by directive") {
    val expectedOutput  = "Hello from Java"
    val mainClassToPick = "JavaMain"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |```java
           |//> using mainClass $mainClassToPick
           |public class $mainClassToPick {
           |  public static void main(String[] args) {
           |    System.out.println("$expectedOutput");
           |  }
           |}
           |```
           |
           |```scala raw
           |@main def main() = println("Hello from Scala")
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      println(result)
      expect(result == expectedOutput)
    }
  }

  test("test a .md file with a java test snippet") {
    TestInputs(
      os.rel / "sample.md" ->
        """# Sample Markdown file
          |```java test
          |//> using test.dep junit:junit:4.13.2
          |//> using test.dep com.novocode:junit-interface:0.11
          |import org.junit.Test;
          |import static org.junit.Assert.assertEquals;
          |
          |public class ExampleTest {
          |  @Test public void foo() { assertEquals(4, 2 + 2); }
          |}
          |```""".stripMargin
    ).fromRoot { root =>
      val result = os.proc(TestUtil.cli, "test", "sample.md").call(cwd = root)
      val output = result.out.text()
      expect(output.contains("ExampleTest"))
      expect(output.contains("foo"))
      expect(output.contains("0 failed"))
    }
  }

  test("run a .md file with an ignored java snippet") {
    val expectedOutput = "Hello"
    TestInputs(
      os.rel / "sample.md" ->
        s"""# Sample Markdown file
           |```java ignore
           |public class Ignored {
           |  public static void main(String[] args) {
           |    System.out.println("ignored");
           |  }
           |}
           |```
           |
           |```scala
           |println("$expectedOutput")
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, "sample.md")(cwd = root)
      expect(result == expectedOutput)
    }
  }

  test("source file name start with a number") {
    val fileNameWithNumber = "01-intro.md"
    TestInputs(
      os.rel / fileNameWithNumber ->
        s"""# Introduction
           |
           |Welcome to the tutorial!
           |
           |```scala
           |println("Hello")
           |```
           |""".stripMargin
    ).fromRoot { root =>
      val result = stableStdoutOf(TestUtil.cli, fileNameWithNumber)(cwd = root)
      expect(result == "Hello")
    }
  }
}
