package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.TestUtil.ProcOps
import scala.concurrent.duration.DurationInt
import scala.util.Properties

/** Tests specific to the Scala 3.3 LTS line, shared by its stable and RC suites. */
trait RunTests33LtsDefinitions { this: RunTestDefinitions =>
  if (!Properties.isMac || !TestUtil.isCI)
    test(s"--sloth works correctly under --watch mode") {
      val expectedMessage1 = "Hello from lazy val"
      val expectedMessage2 = "Updated lazy val"
      val inputPath        = os.rel / "Main.scala"

      def code(msg: String) =
        s"""object Main {
           |  lazy val greeting: String = "$msg"
           |  def main(args: Array[String]): Unit = println(greeting)
           |}
           |""".stripMargin

      TestInputs(inputPath -> code(expectedMessage1)).fromRoot { root =>
        TestUtil.withProcessWatching(
          proc = os.proc(
            TestUtil.cli,
            "--power",
            "run",
            ".",
            "--sloth",
            "--jvm",
            latestJvmId,
            "--watch",
            extraOptions
          ).spawn(cwd = root, stderr = os.Pipe),
          timeout = 120.seconds
        ) { (proc, timeout, ec) =>
          val output1 = TestUtil.readLine(proc.stdout, ec, timeout)
          expect(output1 == expectedMessage1)
          proc.printStderrUntilRerun(timeout)(using ec)
          os.write.over(root / inputPath, code(expectedMessage2))
          val output2 = TestUtil.readLine(proc.stdout, ec, timeout)
          expect(output2 == expectedMessage2)
        }
      }
    }
}
