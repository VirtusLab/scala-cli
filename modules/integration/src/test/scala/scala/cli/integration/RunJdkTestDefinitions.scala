package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.TestUtil.{ProcOps, stableStdoutOf}
import scala.util.Properties

trait RunJdkTestDefinitions { this: RunTestDefinitions =>
  def canUseScalaInstallationWrapper: Boolean =
    actualScalaVersion.startsWith("3") && actualScalaVersion.split('.').drop(1).head.toInt >= 5

  for {
    javaVersion <- loopJavaVersions(isScala38OrNewer -> TestUtil.isJvmCli match {
      case (false, true) =>
        Constants.allJavaVersions.filter(_ >= Constants.minimumLauncherJavaVersion)
      case (true, _) => Constants.allJavaVersions.filter(_ >= Constants.defaultJvmVersion)
      case _         => Constants.allJavaVersions
    })
    jvmId = TestUtil.jvmId(javaVersion)
    useScalaInstallationWrapper <-
      if (canUseScalaInstallationWrapper) Seq(false, true) else Seq(false)
    launcherString = if (useScalaInstallationWrapper) "coursier scala installation" else "Scala CLI"
    scalaRunnerWrapperVersion = actualScalaVersion match {
      case v if v == Constants.scala3NextRc => Constants.scala3NextRcAnnounced
      case v if v == Constants.scala3Next   => Constants.scala3NextAnnounced
      case v                                => v
    }
    withLauncher = (root: os.Path) =>
      (f: Seq[os.Shellable] => Unit) =>
        if (useScalaInstallationWrapper)
          withScalaRunnerWrapper(
            root = root,
            localBin = root / "local-bin",
            scalaVersion = scalaRunnerWrapperVersion,
            shouldCleanUp = false
          )(launcher => f(Seq(launcher)))
        else
          f(Seq(TestUtil.cli))
  } {
    test(s"correct JVM is picked up by $launcherString when JAVA_HOME set to $javaVersion") {
      TestUtil.retryOnCi() {
        TestInputs(
          os.rel / "check_java_home.sc" ->
            s"""assert(
               |  System.getProperty("java.version").startsWith("$javaVersion") ||
               |  System.getProperty("java.version").startsWith("1.$javaVersion")
               |)
               |println(System.getProperty("java.home"))""".stripMargin
        ).fromRoot { root =>
          val javaHome =
            os.Path(
              stableStdoutOf(TestUtil.cs, "java-home", "--jvm", jvmId)(),
              os.pwd
            )
          withLauncher(root) { launcher =>
            val res = os.proc(launcher, "run", ".", extraOptions)
              .call(cwd = root, env = Map("JAVA_HOME" -> javaHome.toString))
            expect(res.out.trim().contains(javaHome.toNIO.toString))
          }
        }
      }
    }

    test {
      val name = s"hello world with $launcherString and --jvm $javaVersion"
      if useScalaInstallationWrapper && javaVersion == Constants.defaultJvmVersion then
        name.windowsSanity
      else munit.TestOptions(name)
    } {
      TestUtil.retryOnCi() {
        val expectedMessage = "Hello, world!"
        TestInputs(
          os.rel / "hello_world.sc" -> s"println(\"$expectedMessage\")"
        ).fromRoot { root =>
          withLauncher(root) { launcher =>
            val res = stableStdoutOf(launcher, "run", ".", extraOptions, "--jvm", jvmId)(cwd = root)
            expect(res == expectedMessage)
          }
        }
      }
    }

    if (!Properties.isWin || !useScalaInstallationWrapper) // TODO make this pass on Windows
      test(
        s"correct JVM is picked up by $launcherString when Java $javaVersion is passed with --java-home"
      ) {
        TestUtil.retryOnCi() {
          TestInputs(
            os.rel / "check_java_home.sc" ->
              s"""assert(
                 |  System.getProperty("java.version").startsWith("$javaVersion") ||
                 |  System.getProperty("java.version").startsWith("1.$javaVersion")
                 |)
                 |println(System.getProperty("java.home"))""".stripMargin
          ).fromRoot { root =>
            val javaHome =
              os.Path(
                stableStdoutOf(TestUtil.cs, "java-home", "--jvm", jvmId)(),
                os.pwd
              )
            withLauncher(root) { launcher =>
              val res =
                os.proc(launcher, "run", ".", extraOptions, "--java-home", javaHome.toString)
                  .call(cwd = root)
              expect(res.out.trim().contains(javaHome.toNIO.toString))
            }
          }
        }
      }

    if (javaVersion >= Constants.bloopMinimumJvmVersion)
      test(s"Bloop runs correctly with $launcherString on JVM $javaVersion") {
        TestUtil.retryOnCi() {
          val expectedMessage = "Hello, world!"
          TestInputs(os.rel / "check_java_home.sc" -> s"""println("$expectedMessage")""")
            .fromRoot { root =>
              os.proc(TestUtil.cli, "bloop", "exit", "--power").call(cwd = root)
              withLauncher(root) { launcher =>
                val res = os.proc(
                  launcher,
                  "run",
                  ".",
                  extraOptions,
                  "--bloop-jvm",
                  jvmId,
                  "--jvm",
                  jvmId
                )
                  .call(cwd = root, stderr = os.Pipe)
                expect(res.err.trim().contains(javaVersion.toString))
                expect(TestUtil.stableStdout(res) == expectedMessage)
              }
            }
        }
      }

    // the warnings were introduced in JDK 24, so we only test this for JDKs >= 24
    // the issue never affected Scala 2.12, so we skip it for that version
    if (
      !actualScalaVersion.startsWith("2.12") &&
      !useScalaInstallationWrapper &&
      javaVersion >= 24
    )
      // TODO: test with Scala installation wrapper when the fix gets propagated there
      test(s"REPL does not warn about restricted java.lang.System API called on JDK $javaVersion") {
        TestInputs.empty.fromRoot { root =>
          if isScala39OrNewer then
            val res = os.proc(
              TestUtil.cli,
              "repl",
              extraOptions,
              "--jvm",
              jvmId,
              "--repl-quit-after-init",
              "--repl-init-script",
              "()"
            ).call(cwd = root, stderr = os.Pipe, check = false)
            expect(
              !res.err.trim().contains("A restricted method in java.lang.System has been called")
            )
          else
            TestUtil.withProcessWatching(
              proc = os.proc(TestUtil.cli, "repl", extraOptions, "--jvm", jvmId)
                .spawn(cwd = root, stderr = os.Pipe)
            ) { (proc, _, ec) =>
              proc.printStderrUntilJlineRevertsToDumbTerminal(proc) { s =>
                expect(!s.contains("A restricted method in java.lang.System has been called"))
              }(using ec)
            }
        }
      }
  }
}
