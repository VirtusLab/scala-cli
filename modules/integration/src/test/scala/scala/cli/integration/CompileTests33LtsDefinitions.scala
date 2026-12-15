package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

/** Tests specific to the Scala 3.3 LTS line, shared by its stable and RC suites. */
trait CompileTests33LtsDefinitions { this: CompileTestDefinitions =>
  test("compile --print-class-path reflects --sloth toggle in the same workspace") {
    TestInputs(
      os.rel / "Main.scala" ->
        s"""object Main {
           |  lazy val greeting: String = "Hello"
           |  def main(args: Array[String]): Unit = println(greeting)
           |}
           |""".stripMargin
    ).fromRoot { root =>
      val withSloth = os.proc(
        TestUtil.cli,
        "--power",
        "compile",
        extraOptions,
        slothOptions,
        "--print-class-path",
        "."
      ).call(cwd = root, stderr = os.Pipe)
      expect(withSloth.out.trim().contains(slothCacheSegment))

      val withoutSloth = os.proc(
        TestUtil.cli,
        "--power",
        "compile",
        extraOptions,
        "--print-class-path",
        "."
      ).call(cwd = root, stderr = os.Pipe)
      expect(!withoutSloth.out.trim().contains(slothCacheSegment))

      val withSlothAgain = os.proc(
        TestUtil.cli,
        "--power",
        "compile",
        extraOptions,
        slothOptions,
        "--print-class-path",
        "."
      ).call(cwd = root, stderr = os.Pipe)
      expect(withSlothAgain.out.trim().contains(slothCacheSegment))
    }
  }
}
