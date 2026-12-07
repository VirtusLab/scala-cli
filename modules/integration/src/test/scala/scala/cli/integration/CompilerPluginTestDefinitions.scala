package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.util.CompilerPluginUtil

trait CompilerPluginTestDefinitions { this: CompileTestDefinitions =>
  def compilerPluginInputs(pluginName: String, pluginErrorMsg: String): TestInputs =
    if (actualScalaVersion.startsWith("3"))
      CompilerPluginUtil.compilerPluginForScala3(pluginName, pluginErrorMsg)
    else CompilerPluginUtil.compilerPluginForScala2(pluginName, pluginErrorMsg)

  test("build a custom compiler plugin and use it (via CLI option and via directive)") {
    val pluginName                                      = "divbyzero"
    val outputJar                                       = "div-by-zero.jar"
    val pluginErrorMsg                                  = "definitely division by zero"
    def userCode(objectName: String, directive: String) =
      s"""$directive
         |
         |object $objectName {
         |  val five = 5
         |  val amount = five / 0
         |  def main(args: Array[String]): Unit = {
         |    println(amount)
         |  }
         |}
         |""".stripMargin
    val viaCliOptionFile = "Main.scala"
    val viaDirectiveFile = "MainWithDirective.scala"
    compilerPluginInputs(pluginName, pluginErrorMsg)
      .add(os.rel / viaCliOptionFile -> userCode("Test", ""))
      .add(os.rel / viaDirectiveFile ->
        userCode("TestWithDirective", s"//> using option -Xplugin:$outputJar"))
      .fromRoot { root =>
        // build the compiler plugin once
        os.proc(
          TestUtil.cli,
          "package",
          s"$pluginName.scala",
          "--power",
          "--with-compiler",
          "--library",
          "-o",
          outputJar,
          extraOptions
        ).call(cwd = root)
        expect(os.isFile(root / outputJar))

        // verify the plugin is loaded
        val pluginListResult = os.proc(
          TestUtil.cli,
          "compile",
          s"-Xplugin:$outputJar",
          "-Xplugin-list",
          extraOptions
        ).call(cwd = root, mergeErrIntoOut = true)
        expect(pluginListResult.out.text().contains(pluginName))

        // verify the compiler plugin is working, passed either way
        for (pluginOptions, usePluginFile) <- Seq(
            Seq(s"-Xplugin:$outputJar") -> viaCliOptionFile,
            Nil                         -> viaDirectiveFile
          )
        do {
          // TODO: this shouldn't require running with --server=false
          val res = os.proc(
            TestUtil.cli,
            "compile",
            pluginOptions,
            usePluginFile,
            "--server=false",
            extraOptions
          )
            .call(cwd = root, mergeErrIntoOut = true, check = false)
          expect(res.exitCode == 1)
          expect(res.out.text().contains(pluginErrorMsg))
        }
      }
  }
}
