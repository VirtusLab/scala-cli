package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect
import coursier.paths.CoursierPaths

import java.io.File
import java.net.ServerSocket
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{ExecutorService, Executors, ScheduledExecutorService, ThreadFactory}
import java.util.{Locale, UUID}

import scala.Console.*
import scala.annotation.tailrec
import scala.concurrent.duration.{Duration, DurationInt, FiniteDuration}
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.jdk.CollectionConverters.*
import scala.util.{Properties, Try}

object TestUtil {
  private val timestampFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

  /** Current local time, used to prefix test start/end logs. */
  def timestamp: String = LocalDateTime.now().format(timestampFormatter)

  val cliKind: String               = sys.props("test.scala-cli.kind")
  val isNativeCli: Boolean          = cliKind.startsWith("native")
  val isNativeStaticCli: Boolean    = cliKind.startsWith("native-static")
  val isJvmCli: Boolean             = cliKind.startsWith("jvm")
  val isJvmBootstrappedCli: Boolean = cliKind.startsWith("jvmBootstrapped")
  val isCI: Boolean                 = System.getenv("CI") != null
  // set on the one CI job which runs the export tests (they are always enabled on macOS)
  val exportTestsEnabled: Boolean =
    Option(System.getenv("SCALA_CLI_IT_EXPORT_TESTS")).exists(_.equalsIgnoreCase("true"))
  val isAarch64: Boolean           = sys.props.get("os.arch").contains("aarch64")
  val cliPath: String              = sys.props("test.scala-cli.path")
  val debugPortOpt: Option[String] = sys.props.get("test.scala-cli.debug.port")
  val detectCliPath: String        = if (TestUtil.isNativeCli) TestUtil.cliPath else "scala-cli"
  val cli: Seq[String]             = cliCommand(cliPath)
  val ltsEqualsNext: Boolean       = Constants.scala3LegacyLts `equals` Constants.scala3Next

  /** JDK versions for which coursier's default JVM provider (Temurin on most platforms) has no
    * usable release, mapped to a provider which does have one.
    *
    * Coursier resolves a bare version such as `27` through its default provider, so tests asking
    * for such a version have to pin an explicit one instead. Entries can be dropped once the
    * default provider catches up.
    *
    *   - 27: no Temurin release yet
    *   - 8 (Windows only): GitHub serves a broken archive for the latest Temurin 8 Windows x64 JDK
    *     (jdk8u512-b09), which fails coursier's checksum validation
    */
  private val pinnedJvmProviders: Map[Int, String] =
    Map(27 -> "zulu") ++ (if Properties.isWin then Map(8 -> "zulu") else Map.empty)

  /** JVM id to pass to `--jvm`, `//> using jvm` or `cs java-home --jvm` for `javaVersion`.
    *
    * @see
    *   [[pinnedJvmProviders]]
    */
  def jvmId(javaVersion: Int): String =
    pinnedJvmProviders.get(javaVersion).fold(javaVersion.toString)(p => s"$p:$javaVersion")

  /** Options needed to link with Scala Native 0.4.x on Windows since Visual Studio 18 (MSVC 14.52).
    *
    * Its static C++ runtime (`libcpmt.lib`) defines `_Sinh` and `_FSinh`, like the static UCRT of
    * the Windows SDK (`libucrt.lib`) does, so linking fails with duplicate symbols. Scala Native
    * already ignores these with `/force:multiple`, but only when LTO is enabled, see
    * https://github.com/scala-native/scala-native/issues/2372. Scala Native 0.5.x isn't affected.
    */
  def scalaNative04LinkingOptions: Seq[String] =
    if Properties.isWin then Seq("--native-linking", "-Wl,/force:multiple") else Nil

  lazy val legacyScalaVersionsOnePerMinor: Seq[String] =
    Constants.legacyScala3Versions.sorted.reverse.distinctBy(_.split('.').take(2).mkString("."))

  def cliCommand(cliPath: String): Seq[String] =
    if (isNativeCli)
      Seq(cliPath)
    else
      debugPortOpt match {
        case Some(port) => Seq(
            "java",
            "-Xmx512m",
            "-Xms128m",
            s"-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=$port,quiet=y",
            "-jar",
            cliPath
          )
        case _ => Seq("java", "-Xmx512m", "-Xms128m", "-jar", cliPath)
      }

  val extraOptions: List[String] = List(
    "--bloop-startup-timeout",
    "2min",
    "--bloop-bsp-timeout",
    "1min"
  )

  /** Env making Scala CLI ignore the integration tests' config (`scalaCliConfig` in `build.mill`),
    * and with it, Google's Maven Central mirror, which it puts ahead of Central on the CI.
    *
    * For tests checking what a latest-version tag (`rc`, `lts.rc`, …) resolves to: Google's mirror
    * lags Central by hours to days, so its listings could quietly yield an older version when
    * Central's are not available, where such a test should rather fail.
    */
  def envWithoutMavenCentralFallback(root: os.Path): Map[String, String] =
    Map("SCALA_CLI_CONFIG" -> (root / "no-maven-central-fallback" / "config.json").toString)

  def fromPath(app: String): Option[String] = {

    val pathExt =
      if (Properties.isWin)
        Option(System.getenv("PATHEXT"))
          .toSeq
          .flatMap(_.split(File.pathSeparator).toSeq)
      else
        Seq("")
    val path = Seq(new File("").getAbsoluteFile) ++
      Option(System.getenv("PATH"))
        .toSeq
        .flatMap(_.split(File.pathSeparator))
        .map(new File(_))

    def candidates =
      for {
        dir <- path.iterator
        ext <- pathExt.iterator
      } yield new File(dir, app + ext)

    candidates
      .filter(_.canExecute)
      .take(1)
      .toList
      .headOption
      .map(_.getAbsolutePath)
  }

  /** Path of the coursier CLI launcher. Prefer [[cs]] to run it. */
  def csPath: String = Constants.cs

  private def majorMinor(version: String): Option[String] =
    version.split("[.-]", 3).toSeq match
      case Seq(major, minor, _*)
          if major.nonEmpty && minor.nonEmpty && (major + minor).forall(_.isDigit) =>
        Some(s"$major.$minor")
      case _ => None

  private def userAgentProduct(name: String, version: String): String =
    majorMinor(version).fold(name)(v => s"$name/$v")

  /** The Scala CLI part of the `User-Agent`s sent by the tools the tests run, like
    * `Scala-CLI/1.20 (+https://github.com/VirtusLab/scala-cli; ci; cs)`: the same as Scala CLI's
    * own one (see `scala.build.internal.CoursierUserAgent`), with `extraComments` as additional
    * comment tokens, so that repositories like Maven Central can tell this traffic apart
    */
  private def scalaCliUserAgentProduct(isCi: Boolean, extraComments: String*): String =
    val comments =
      Seq(s"+https://github.com/${Constants.ghOrg}/${Constants.ghName}") ++
        (if isCi then Seq("ci") else Nil) ++
        extraComments
    s"${userAgentProduct("Scala-CLI", Constants.cliVersion)} (${comments.mkString("; ")})"

  /** `User-Agent` of the coursier CLI when run by the tests: Scala CLI's own one, with a `cs`
    * comment token, so that repositories like Maven Central can tell this traffic apart from
    * generic coursier one
    */
  lazy val csUserAgent: String =
    s"${scalaCliUserAgentProduct(isCI, "cs")} ${userAgentProduct("Coursier", Constants.csVersion)}"

  /** `User-Agent` of sbt (`sbtVersion`) when run by the tests: sbt's own one, followed by Scala
    * CLI's, with an `integration-tests` comment token, like
    * {{{
    * sbt/2.1 (+https://www.scala-sbt.org/) Scala-CLI/1.20 (+https://github.com/VirtusLab/scala-cli; ci; integration-tests)
    * }}}
    * sbt (since 1.13.2 and 2.1.3) and its launcher send it in place of their own default one when
    * passed via the `sbt.http.agent` Java property, which overrides their `User-Agent`s as a whole.
    */
  def sbtUserAgent(sbtVersion: String, isCi: Boolean = isCI): String =
    s"${userAgentProduct("sbt", sbtVersion)} (+https://www.scala-sbt.org/) " +
      scalaCliUserAgentProduct(isCi, "integration-tests")

  /** Argument making the coursier CLI send [[csUserAgent]] (the coursier CLI native launchers
    * handle `-J-D…` arguments themselves, wherever they are on the command line)
    */
  def csUserAgentArg: String = s"-J-Dcoursier.http.agent=$csUserAgent"

  /** Command running the coursier CLI, sending [[csUserAgent]] */
  def cs: Seq[String] = Seq(csPath, csUserAgentArg)

  def threadPool(prefix: String, size: Int): ExecutorService =
    Executors.newFixedThreadPool(size, daemonThreadFactory(prefix))
  def withThreadPool[T](prefix: String, size: Int)(f: ExecutorService => T): T = {
    var pool: ExecutorService = null
    try {
      pool = threadPool(prefix, size)
      f(pool)
    }
    finally
      if (pool != null)
        pool.shutdown()
  }

  def scheduler(prefix: String): ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor(daemonThreadFactory(prefix))

  private def daemonThreadFactory(prefix: String): ThreadFactory =
    new ThreadFactory {
      val counter                        = new AtomicInteger
      def threadNumber(): Int            = counter.incrementAndGet()
      def newThread(r: Runnable): Thread =
        new Thread(r, s"$prefix-thread-${threadNumber()}") {
          setDaemon(true)
          setPriority(Thread.NORM_PRIORITY)
        }
    }

  def normalizeUri(uri: String): String =
    if (uri.startsWith("file:///")) "file:/" + uri.stripPrefix("file:///")
    else uri

  def removeAnsiColors(str: String): String = str.replaceAll("\\e\\[[0-9]+m", "")

  private val backgroundThreadExceptionRegex = """^Exception in thread "(?!main")[^"]*".*""".r

  private def isStackTraceContinuation(line: String): Boolean = {
    val trimmed = line.stripLeading()
    line.isBlank || trimmed.startsWith("at ") || trimmed.startsWith("... ") ||
    trimmed.startsWith("Caused by: ") || trimmed.startsWith("Suppressed: ")
  }

  /** Drops stack traces printed by the JVM's default handler for exceptions thrown in background
    * threads (i.e. anything but `main`), e.g. best-effort cleanup shutdown hooks. Such output
    * depends on races and on the OS, so keeping it would make output assertions flaky.
    */
  def dropBackgroundThreadStackTraces(lines: Seq[String]): Seq[String] =
    lines.foldLeft(Vector.empty[String] -> false) { case ((acc, dropping), line) =>
      if backgroundThreadExceptionRegex.matches(line) then acc -> true
      else if dropping && isStackTraceContinuation(line) then acc -> true
      else (acc :+ line)                                          -> false
    }._1

  private val jvmUnifiedLogLineRegex =
    """^\[[^\]\s]+\]\[\s*(?:error|warning|info|debug|trace)\s*\]\[[^\]]+\].*""".r

  /** Drops lines printed by the JVM's unified logging (e.g. `[9.163s][warning][os,thread] Failed to
    * start thread "Unknown thread" - pthread_create failed (EAGAIN)`). The JVM prints those to
    * stdout by default, and they depend on the resources available on the machine at the time, so
    * keeping them would make output assertions flaky.
    */
  def dropJvmLogLines(lines: Seq[String]): Seq[String] =
    lines.filterNot(jvmUnifiedLogLineRegex.matches)

  /** Trimmed stdout of the process, without lines printed by the JVM's unified logging. */
  def stableStdout(result: os.CommandResult): String = stableStdout(result.out.text())

  /** Trimmed output, without lines printed by the JVM's unified logging. Line separators of the
    * remaining lines are kept as-is.
    */
  def stableStdout(output: String): String =
    output.linesWithSeparators
      .filterNot(line => jvmUnifiedLogLineRegex.matches(line.stripLineEnd))
      .mkString
      .trim()

  private val coursierLogLineRegex = """^(?:Checking|Checked|Downloading|Downloaded) \S+$""".r

  /** Drops the lines coursier logs when checking or downloading files (`Checking https://…`,
    * `Downloaded https://…`, …). Whether, and in which order, they're printed depends on the cache
    * state, and on how the queries to the various repositories (Maven Central, its fallback on the
    * CI, …) interleave, so comparing outputs including them would be flaky.
    */
  def dropCoursierLogLines(output: String): String =
    output.linesIterator
      .filterNot(line => coursierLogLineRegex.matches(line.trim))
      .mkString(System.lineSeparator())
      .trim()

  /** Calls the command and returns its [[stableStdout]]. The second parameter list mirrors
    * `os.proc.call`, minus `stdout`, which is always captured.
    */
  def stableStdoutOf(command: os.Shellable*)(
    cwd: os.Path = null,
    env: Map[String, String] = null,
    stdin: os.ProcessInput = os.Pipe,
    stderr: os.ProcessOutput = os.Inherit,
    mergeErrIntoOut: Boolean = false,
    timeout: Long = -1,
    check: Boolean = true,
    propagateEnv: Boolean = true,
    shutdownGracePeriod: Long = 100,
    destroyOnExit: Boolean = true
  ): String =
    stableStdout(
      os.proc(command*).call(
        cwd = cwd,
        env = env,
        stdin = stdin,
        stderr = stderr,
        mergeErrIntoOut = mergeErrIntoOut,
        timeout = timeout,
        check = check,
        propagateEnv = propagateEnv,
        shutdownGracePeriod = shutdownGracePeriod,
        destroyOnExit = destroyOnExit
      )
    )

  def fullStableOutput(result: os.CommandResult): String = {
    val stableLines = removeAnsiColors(result.toString).trim().linesIterator.filterNot { str =>
      // these lines are not stable and can easily change
      val shouldNotContain =
        Set(
          "Starting compilation server",
          "hint",
          "Download",
          "Result of",
          "Checking",
          "Checked",
          "Failed to download"
        )
      shouldNotContain.exists(str.contains)
    }.toVector
    dropBackgroundThreadStackTraces(dropJvmLogLines(stableLines)).mkString(System.lineSeparator())
  }

  def fullStableOutputLines(result: os.CommandResult): Vector[String] =
    fullStableOutput(result).lines().toList.asScala.toVector

  def retry[T](
    maxAttempts: Int = 3,
    waitDuration: FiniteDuration = 5.seconds
  )(
    run: => T
  ): T = {
    @tailrec
    def helper(count: Int): T =
      try run
      catch {
        case t: Throwable =>
          // a timed out test has already been reported as failed, retrying it would only leak work
          if (ScalaCliSuite.currentTestTimedOut) throw t
          else if (count >= maxAttempts) {
            System.err.println(s"$maxAttempts attempts failed, caught $t. Giving up.")
            throw new Exception(t)
          }
          else {
            val remainingAttempts = maxAttempts - count
            System.err.println(
              s"Caught $t, $remainingAttempts attempts remaining, trying again in $waitDuration…"
            )
            Thread.sleep(waitDuration.toMillis)
            System.err.println(s"Trying attempt $count out of $maxAttempts...")
            helper(count + 1)
          }
      }
    helper(1)
  }

  def retryOnCi[T](maxAttempts: Int = 3, waitDuration: FiniteDuration = 5.seconds)(
    run: => T
  ): T = retry(if (isCI) maxAttempts else 1, waitDuration)(run)

  // Same as os.RelPath.toString, but for the use of File.separator instead of "/"
  def relPathStr(relPath: os.RelPath): String =
    (Seq.fill(relPath.ups)("..") ++ relPath.segments).mkString(File.separator)

  def kill(pid: Int): os.CommandResult =
    if (Properties.isWin)
      os.proc("taskkill", "/F", "/PID", pid).call()
    else
      os.proc("kill", pid).call()

  def pwd: os.Path =
    if (Properties.isWin)
      os.Path(os.pwd.toIO.getCanonicalFile)
    else
      os.pwd

  /** @return
    *   2 quotation marks (") when run for Windows, or a single one otherwise. This is necessary to
    *   escape the quotation marks passed in args for the Windows command line.
    */
  def argQuotationMark: String = if (Properties.isWin) "\"\"" else "\""

  def serveFilesInHttpServer[T](
    path: os.Path,
    user: String,
    password: String,
    realm: String
  )(f: (String, Int) => T)(using suite: ScalaCliSuite): T = {
    val host = "127.0.0.1"
    val port = {
      val s = new ServerSocket(0)
      try s.getLocalPort()
      finally s.close()
    }
    val proc = suite.trackSubprocess(
      os.proc(
        cs,
        "launch",
        "io.get-coursier:http-server_2.12:1.0.1",
        "--",
        "--user",
        user,
        "--password",
        password,
        "--realm",
        realm,
        "--directory",
        ".",
        "--host",
        host,
        "--port",
        port,
        "-v"
      )
        .spawn(cwd = path, mergeErrIntoOut = true)
    )
    try {

      // a timeout around this would be great…
      System.err.println(s"Waiting for local HTTP server to get started on $host:$port…")
      var lineOpt = Option.empty[String]
      while (
        proc.isAlive() && {
          lineOpt = Some(proc.stdout.readLine())
          !lineOpt.exists(_.startsWith("Listening on "))
        }
      )
        for (l <- lineOpt)
          System.err.println(l)

      // Seems required, especially when using native launchers
      val waitFor = Duration(2L, "s")
      System.err.println(s"Waiting $waitFor")
      Thread.sleep(waitFor.toMillis)

      val t = suite.trackThread(
        new Thread("test-http-server-output") {
          setDaemon(true)
          override def run(): Unit = {
            var line = ""
            while (
              proc.isAlive() && {
                line = proc.stdout.readLine()
                line != null
              }
            )
              System.err.println(line)
          }
        }
      )
      t.start()
      f(host, port)
    }
    finally {
      proc.destroy()
      Thread.sleep(100L)
      if (proc.isAlive()) {
        Thread.sleep(1000L)
        proc.destroy(shutdownGracePeriod = 0)
      }
    }
  }

  def putCsInPathViaEnv(binDir: os.Path): Map[String, String] = {

    val (pathVarName, currentPath) = sys.env
      .find(_._1.toLowerCase(Locale.ROOT) == "path")
      .getOrElse(("PATH", ""))
    if (Properties.isWin) {
      val dest = binDir / "cs.bat"
      if (!os.exists(dest)) {
        val script =
          s"""@echo off
             |"${TestUtil.csPath}" "${TestUtil.csUserAgentArg}" %*
             |""".stripMargin
        os.write(dest, script, createFolders = true)
      }
    }
    else {
      val dest = binDir / "cs"
      if (!os.exists(dest)) {
        val script =
          s"""#!/usr/bin/env bash
             |exec "${TestUtil.csPath}" "${TestUtil.csUserAgentArg}" "$$@"
             |""".stripMargin
        os.write(dest, script, "rwxr-xr-x", createFolders = true)
      }
    }
    Map(pathVarName -> s"$binDir${File.pathSeparator}$currentPath")
  }

  // Copied from https://github.com/scalacenter/bloop/blob/a249e0a710ce169ca05d0606778f96f44a398680/shared/src/main/scala/bloop/io/Environment.scala
  private lazy val shebangCapableShells = Seq(
    "/bin/sh",
    "/bin/ash",
    "/bin/bash",
    "/bin/dash",
    "/bin/mksh",
    "/bin/pdksh",
    "/bin/posh",
    "/bin/tcsh",
    "/bin/zsh",
    "/bin/fish"
  )

  def isShebangCapableShell = Option(System.getenv("SHELL")) match {
    case Some(currentShell) if shebangCapableShells.exists(sh => currentShell.contains(sh)) => true
    case _                                                                                  => false
  }

  def readLine(
    stream: os.SubProcess.OutputStream,
    ec: ExecutionContext,
    timeout: Duration
  ): String = {
    implicit val ec0 = ec
    val readLineF    = Future {
      stream.readLine()
    }
    Await.result(readLineF, timeout)
  }

  def normalizeConsoleOutput(text: String) = {
    val allColors =
      Set(BOLD, BLACK, RED, GREEN, YELLOW, BLUE, MAGENTA, CYAN, WHITE, /* GREY */ "\u001b[90m")
    allColors.+(Console.RESET).fold(text) { (textAcc, colorStr) =>
      textAcc.replace(colorStr, "")
    }
  }

  def initializeGit(
    cwd: os.Path,
    tag: String = "test-inputs",
    gitUserName: String = "testUser",
    gitUserEmail: String = "testUser@scala-cli-tests.com"
  ): Unit = {
    println(s"Initializing git in $cwd...")
    os.proc("git", "init").call(cwd = cwd)
    println(s"Setting git user.name to $gitUserName")
    os.proc("git", "config", "--local", "user.name", gitUserName).call(cwd = cwd)
    println(s"Setting git user.email to $gitUserEmail")
    os.proc("git", "config", "--local", "user.email", gitUserEmail).call(cwd = cwd)
    println(s"Adding $cwd to git...")
    os.proc("git", "add", ".").call(cwd = cwd)
    println(s"Doing an initial commit...")
    os.proc("git", "commit", "-m", "git init test inputs").call(cwd = cwd)
    println(s"Tagging as $tag...")
    os.proc("git", "tag", tag).call(cwd = cwd)
    println(s"Git initialized at $cwd")
  }

  def maybeUseBash(cmd: os.Shellable*)(cwd: os.Path = null): os.CommandResult = {
    val res = os.proc(cmd*).call(cwd = cwd, check = false)
    if (Properties.isLinux && res.exitCode == 127)
      // /bin/sh seems to have issues with '%' signs in PATH, that coursier can leave
      // in the JVM path entry (https://unix.stackexchange.com/questions/126955/percent-in-path-environment-variable)
      os.proc((("/bin/bash": os.Shellable) +: cmd)*).call(cwd = cwd)
    else {
      expect(res.exitCode == 0)
      res
    }
  }

  def withProcessWatching(
    proc: os.SubProcess,
    threadName: String = UUID.randomUUID().toString,
    poolSize: Int = 2,
    timeout: Duration = 90.seconds
  )(f: (os.SubProcess, Duration, ExecutionContext) => Unit)(using suite: ScalaCliSuite): Unit =
    suite.trackSubprocess(proc)
    try withThreadPool(threadName, poolSize) { pool =>
        f(proc, timeout, ExecutionContext.fromExecutorService(pool))
      }
    finally if (proc.isAlive()) {
        proc.destroy()
        Thread.sleep(200L)
        if (proc.isAlive()) proc.destroy(shutdownGracePeriod = 0)
      }

  implicit class StringOps(a: String) {
    def countOccurrences(b: String): Int =
      if (b.isEmpty) 0 // Avoid infinite splitting
      else a.sliding(b.length).count(_ == b)
  }

  def printStderrUntilCondition(
    proc: os.SubProcess,
    timeout: Duration = 90.seconds
  )(condition: String => Boolean)(
    f: String => Unit = _ => ()
  )(implicit ec: ExecutionContext): Unit = {
    def revertTriggered(): Boolean = {
      val stderrOutput = TestUtil.readLine(proc.stderr, ec, timeout)
      println(stderrOutput)
      f(stderrOutput)
      condition(stderrOutput)
    }

    while (!revertTriggered()) Thread.sleep(100L)
  }

  def readLinesUntil(
    stream: os.SubProcess.OutputStream,
    ec: ExecutionContext,
    timeout: Duration
  )(condition: String => Boolean): Seq[String] = {
    val lines = scala.collection.mutable.ListBuffer.empty[String]
    var done  = false
    while (!done) {
      val line = TestUtil.readLine(stream, ec, timeout)
      if (line == null) done = true
      else {
        lines += line
        done = condition(line)
      }
    }
    lines.toSeq
  }

  private val watchingSourcesCondition: String => Boolean = _.contains("Watching sources")

  implicit class ProcOps(proc: os.SubProcess) {
    def printStderrUntilJlineRevertsToDumbTerminal(proc: os.SubProcess)(
      f: String => Unit
    )(implicit ec: ExecutionContext): Unit =
      TestUtil.printStderrUntilCondition(proc) { line =>
        line.contains("creating a dumb terminal") ||
        line.contains("Unable to create a system terminal")
      }(f)

    def printStderrUntilRerun(timeout: Duration)(implicit ec: ExecutionContext): Unit =
      TestUtil.printStderrUntilCondition(proc, timeout)(_.contains("re-run"))()

    def readStderrUntilWatchingMessage(timeout: Duration)(implicit
      ec: ExecutionContext
    ): Seq[String] =
      TestUtil.readLinesUntil(proc.stderr, ec, timeout)(watchingSourcesCondition)

    def readOutputUntilWatchingMessage(timeout: Duration)(implicit
      ec: ExecutionContext
    ): Seq[String] =
      TestUtil.readLinesUntil(proc.stdout, ec, timeout)(watchingSourcesCondition)
  }

  // based on the implementation from bloop-rifle:
  // https://github.com/scalacenter/bloop/blob/65b0b290fddd6d4256665014a7d16531e29ded4f/bloop-rifle/src/main/scala/bloop/rifle/VersionUtil.scala#L13-L30
  def parseJavaVersion(input: String): Option[Int] = {
    val jvmReleaseRegex                             = "(1[.])?(\\d+)"
    def jvmRelease(jvmVersion: String): Option[Int] = for {
      regexMatch    <- jvmReleaseRegex.r.findFirstMatchIn(jvmVersion)
      versionString <- Option(regexMatch.group(2))
      versionInt    <- Try(versionString.toInt).toOption
    } yield versionInt
    for {
      firstMatch         <- s""".*version .($jvmReleaseRegex).*""".r.findFirstMatchIn(input)
      versionNumberGroup <- Option(firstMatch.group(1))
      versionInt         <- jvmRelease(versionNumberGroup)
    } yield versionInt
  }

  extension [T](f: scala.concurrent.Future[T]) {
    def await: T                         = Await.result(f, Duration.Inf)
    def awaitWithTimeout(d: Duration): T = Await.result(f, d)
  }

  extension (args: Seq[String]) {
    def normalizeArgsForWindows: Seq[String] =
      if Properties.isWin then
        args.map(a => if a.contains(" ") then "\"" + a.replace("\"", "\\\"") + "\"" else a)
      else args
  }

  def cleanCoursierCache(pathToCleanContainsAnyKeyword: Seq[String] = Seq.empty): Unit = {
    val csCache = os.Path(CoursierPaths.cacheDirectoryPath())
    if pathToCleanContainsAnyKeyword.isEmpty && os.exists(csCache) && os.isDir(csCache) then
      System.err.println(s"Cleaning Coursier cache at $csCache")
      os.remove.all(csCache)
    else if pathToCleanContainsAnyKeyword.nonEmpty then
      os.walk(csCache)
        .filter(d => !os.isDir(d)) // skip containing dirs
        .filter(p => pathToCleanContainsAnyKeyword.exists(p.toString.contains))
        .foreach { p =>
          System.err.println(s"Cleaning from Coursier cache: $p")
          os.remove(p)
        }
    else System.err.println("Nothing to clean")
  }

  /** Frees disk space on Linux CI runners, which used to run out of it (#3995).
    *
    * Deletes the downloaded JDK archives from the coursier cache (`v1`); the extracted JDKs (in
    * `arc`) are kept, so this doesn't force re-downloads. The `graalvm` keyword also matches the
    * `org.graalvm` Maven artifacts (native-image, sdk, truffle, …), which are deleted on purpose
    * too: they're big, and re-fetched if needed.
    */
  def cleanCachedJdks(): Unit = {
    System.err.println("Cleaning cached JDKs in Coursier cache…")
    val jdkVendors = Seq("zulu", "temurin", "adoptium", "corretto", "liberica")
    val graalVm    = Seq("graalvm") // GraalVM JDK archives and the org.graalvm Maven artifacts
    cleanCoursierCache(jdkVendors ++ graalVm)
  }

  def substedDrives: Set[Char] =
    if Properties.isWin then
      os.proc("cmd", "/c", "subst").call().out.text()
        .linesIterator
        .flatMap { line =>
          // lines look like: "I:\: => C:\path"
          if (line.length >= 2 && line(1) == ':') Some(line(0))
          else None
        }
        .toSet
    else Set.empty[Char]

  def availableDriveLetter(): Char = {
    import scala.annotation.tailrec
    @tailrec
    def helper(from: Char): Char =
      if (from > 'Z') sys.error("Cannot find free drive letter")
      // neither physical drives nor SUBSTed drives are free
      else if (mountedDrives.contains(from) || substedDrives.contains(from))
        helper((from + 1).toChar)
      else
        from

    helper('D')
  }

  lazy val mountedDrives: String = {
    val str         = "HKEY_LOCAL_MACHINE/SYSTEM/MountedDevices".replace('/', '\\')
    val queryDrives = s"reg query $str"
    val lines       = os.proc("cmd", "/c", queryDrives).call().out.lines()
    val dosDevices  = lines.filter { s =>
      s.contains("DosDevices")
    }.map { s =>
      s.replaceAll(".DosDevices.", "").replaceAll(":.*", "")
    }
    dosDevices.mkString
  }

  def aliasDriveLetter(driveLetter: Char, from: String): Unit = {
    val setupCommand = s"""subst $driveLetter: "$from""""
    os.proc("cmd", "/c", setupCommand).call(stdin = os.Inherit, stdout = os.Inherit)
  }

  def unaliasDriveLetter(driveLetter: Char): Int = {
    val (exit, _) = execWindowsCmd("cmd.exe", "/c", s"subst $driveLetter: /d")
    exit
  }

  def setCodePage(cp: String): Int =
    val (exit, _) = execWindowsCmd("cmd", "/c", s"chcp $cp")
    exit

  def getCodePage: String = {
    val (_, output) = execWindowsCmd("cmd", "/c", "chcp")
    output
  }

  private def execWindowsCmd(cmd: String*): (Int, String) =
    val pb = new ProcessBuilder(cmd*)
    pb.redirectInput(ProcessBuilder.Redirect.INHERIT)
    pb.redirectError(ProcessBuilder.Redirect.INHERIT)
    pb.redirectOutput(ProcessBuilder.Redirect.PIPE)
    val p = pb.start()
    // read stdout fully
    val output   = scala.io.Source.fromInputStream(p.getInputStream, "UTF-8").mkString
    val exitCode = p.waitFor()
    (exitCode, output)
}
