package scala.cli.integration

import scala.util.Properties

trait MillTestHelper {

  protected def millLauncher: os.RelPath =
    if (Properties.isWin) os.rel / "mill.bat"
    else os.rel / "mill"

  protected val millJvmOptsFileName: String = ".mill-jvm-opts"
  protected val millJvmOptsContent: String  = """-Xmx512m
                                                |-Xms128m
                                                |""".stripMargin

  protected val millDefaultProjectName = "project"

  protected val millOutputDir: os.RelPath = os.rel / "output-project"

  /** Writes the Mill JVM options file into an exported Mill project directory. Mill only reads
    * `.mill-jvm-opts` from its workspace root (the directory containing `build.mill`), so it has to
    * be written there rather than next to the exported sources.
    */
  protected def writeMillJvmOpts(millProjectDir: os.Path): Unit =
    os.write.over(millProjectDir / millJvmOptsFileName, millJvmOptsContent)

  /** Runs Mill in an exported project. Caps the Mill daemon's heap first, so that it doesn't
    * compete for memory with the processes Mill forks itself (i.e. `run` and test runners), which
    * on the CI have been observed to be killed under memory pressure.
    */
  protected def millCommand(root: os.Path, args: String*): os.proc = {
    val millProjectDir = root / millOutputDir
    if os.isDir(millProjectDir) then writeMillJvmOpts(millProjectDir)
    val launcher = millProjectDir / millLauncher
    os.proc(if Properties.isWin then windowsMillLauncher(launcher) else launcher, args)
  }

  // The Windows CI jobs set COURSIER_JNI=force for the tests (via SCALA_CLI_IT_COURSIER_JNI), which
  // breaks Mill: it loads coursier from several class loaders, and the second load of the JNI DLL
  // fails with "already loaded in another classloader", rather than falling back as it does when
  // JNI isn't forced. COURSIER_JNI takes precedence over the coursier.jni Java property, so it has
  // to be unset in the environment of Mill.
  private def windowsMillLauncher(launcher: os.Path): os.Path =
    os.temp(
      s"""@echo off
         |set COURSIER_JNI=
         |call "$launcher" %*
         |exit /b %ERRORLEVEL%
         |""".stripMargin,
      prefix = "mill-",
      suffix = ".bat"
    )
}
