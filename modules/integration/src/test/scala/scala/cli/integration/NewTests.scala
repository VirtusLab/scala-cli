package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.TestUtil.removeAnsiColors

class NewTests extends ScalaCliSuite {
  override def group: ScalaCliSuite.TestGroup = ScalaCliSuite.TestGroup.First

  val simpleTemplateName = "VirtusLab/scala-cli.g8"

  val expectedTemplateContent =
    """
      |object HelloWorld {
      |  def main(args: Array[String]): Unit = {
      |    println("Hello, world!")
      |  }
      |}""".stripMargin

  test("simple new template") {
    TestInputs.empty.fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "new", simpleTemplateName).call(cwd = root)
      val content = os.read(root / "HelloWorld.scala")
      expect(content.trim == expectedTemplateContent.trim)
    }
  }

  test("error missing template argument") {
    TestInputs.empty.fromRoot { root =>
      val result = os.proc(TestUtil.cli, "--power", "new").call(
        cwd = root,
        check = false,
        mergeErrIntoOut = true
      )
      val lines = removeAnsiColors(result.out.text()).linesIterator.toVector
      assert(result.exitCode == 1)
      expect(lines.contains("Error: Missing argument <template>"))
    }
  }

}
