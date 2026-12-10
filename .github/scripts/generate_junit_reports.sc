#!/usr/bin/env -S scala-cli shebang
//> using scala 3
//> using toolkit default
//> using dep org.scala-lang.modules::scala-xml:2.4.0
//> using options -Werror -Wunused:all
// adapted from https://github.com/vic/mill-test-junit-report
import java.io.File
import scala.collection.mutable.ArrayBuffer
import java.nio.file.Paths
import scala.util.Try

case class Trace(declaringClass: String, methodName: String, fileName: String, lineNumber: Int) {
  override def toString: String = s"$declaringClass.$methodName($fileName:$lineNumber)"
}

case class Failure(name: String, message: String, trace: Seq[Trace])

case class Test(
  fullyQualifiedName: String,
  selector: String,
  duration: Double,
  failure: Option[Failure]
)

// Mill writes the results of a test run to an out.json file somewhere under the task's .dest
// directory: directly in it, or deeper when tests are forked per class or worker
// (e.g. out/integration/test/jvm.dest/<test class>/worker-0/out.json)
def findFiles(root: os.Path): Seq[os.Path] =
  os.walk(root)
    .filter(f => f.last == "out.json" && os.isFile(f))
    .filter { f =>
      val dirs = f.relativeTo(root).segments.dropRight(1)
      // `integration.test`, or the `integration.shard[<n>]` modules splitting it
      (dirs.contains("test") || dirs.contains("shard")) && dirs.exists(_.endsWith(".dest"))
    }

extension (s: String)
  def toNormalisedPath: os.Path = if Paths.get(s).isAbsolute then os.Path(s) else os.Path(s, os.pwd)

def printUsageMessage(): Unit = println("Usage: generate_junit_reports <id> <name> <into> <path>")
if args.length != 4 then {
  println(s"Error: provided too few arguments: ${args.length}")
  printUsageMessage()
  System.exit(1)
}

val id: String   = args(0)
val name: String = args(1)

if new File(args(2)).exists() then {
  println(s"Error: specified output path already exists: ${args(2)}")
  System.exit(1)
}
val into = args(2).toNormalisedPath

val pathArg           = args(3)
val rootPath: os.Path =
  if Paths.get(pathArg).isAbsolute then os.Path(pathArg) else os.Path(pathArg, os.pwd)
if !os.isDir(rootPath) then {
  println(s"The path provided is not a directory: $pathArg")
  System.exit(1)
}
val reports: Seq[os.Path] = findFiles(rootPath)
println(s"Found ${reports.length} mill json reports:")
println(reports.mkString("\n"))
if reports.isEmpty then println("Warn: no reports found!")
println("Reading reports...")
val tests: Seq[Test] = reports.map(x => ujson.read(x.toNIO)).flatMap { json =>
  json(1).value.asInstanceOf[ArrayBuffer[ujson.Obj]].map { test =>
    Test(
      fullyQualifiedName = test("fullyQualifiedName").str,
      selector = test("selector").str,
      duration = test("duration").num / 1000.0,
      failure = test("status").str match {
        case "Failure" => Some(Failure(
            name = test("exceptionName")(0).str,
            message = test("exceptionMsg")(0).str,
            trace = test("exceptionTrace")(0).arr.map { st =>
              val declaringClass = st("declaringClass").str
              val methodName     = st("methodName").str
              val fileName       = st("fileName")(0).str
              val lineNumber     = st("lineNumber").num.toInt
              Trace(declaringClass, methodName, fileName, lineNumber)
            }.toList
          ))
        case _ => None
      }
    )
  }
}
println(s"Found ${tests.length} tests.")
if tests.isEmpty then println("Warn: no tests found!")
println("Generating JUnit XML report...")
val suites = tests.groupBy(_.fullyQualifiedName).map { case (suit, tests) =>
  val testcases = tests.map { test =>
    <testcase id={test.selector} classname={test.fullyQualifiedName} name={
      test.selector.substring(test.fullyQualifiedName.length)
    } time={test.duration.toString}>
        {
      test.failure.map { failure =>
        val maybeTrace = Try(failure.trace(1)).toOption
        val fileName   = maybeTrace.map(_.fileName).getOrElse("unknown")
        val lineNumber = maybeTrace.map(_.lineNumber).getOrElse(-1)
        <failure message={failure.message} type="ERROR">
            ERROR: {failure.message}
            Category: {failure.name}
            File: {fileName}
            Line: {lineNumber}
          </failure>
      }.orNull
    }
        {
      test.failure.map { failure =>
        <system-err>{
          failure.trace.mkString(s"${failure.name}: ${failure.message}", "\n    at ", "")
        }</system-err>
      }.orNull
    }
      </testcase>
  }

  <testsuite id={suit} name={suit} tests={tests.length.toString} failures={
    tests.count(_.failure.isDefined).toString
  } time={tests.map(_.duration).sum.toString}>
      {testcases}
    </testsuite>
}

val n = <testsuites id={id} name={name} tests={tests.length.toString} failures={
  tests.count(_.failure.isDefined).toString
} time={tests.map(_.duration).sum.toString}>
  {suites}
</testsuites>
val prettyXmlPrinter = new scala.xml.PrettyPrinter(80, 2)
val xmlToSave        = scala.xml.XML.loadString(prettyXmlPrinter.format(n))
scala.xml.XML.save(filename = into.toString(), node = xmlToSave, xmlDecl = true)
println(s"Generated report at: $into")

// timings on the job page, so slow tests and suites are visible without digging through logs
sys.env.get("GITHUB_STEP_SUMMARY").filter(_.nonEmpty).foreach { summaryFile =>
  def fmt(seconds: Double): String = f"$seconds%.1f"
  // munit test names follow their suite's fully qualified class name, which may be included in
  // fullyQualifiedName: keep the segments up to the class one (the first upper-case one)
  def suiteOf(test: Test): String = {
    val segments = test.fullyQualifiedName.split('.').toSeq
    val classIdx = segments.indexWhere(_.headOption.exists(_.isUpper))
    if classIdx < 0 then test.fullyQualifiedName else segments.take(classIdx + 1).mkString(".")
  }
  val slowestTests = tests.sortBy(-_.duration).take(25)
  val suiteTimes   = tests
    .groupBy(suiteOf)
    .toSeq
    .map((suite, suiteTests) => (suite, suiteTests.length, suiteTests.map(_.duration).sum))
    .sortBy(-_._3)
  val summary =
    (Seq(
      s"## $name: test timings",
      "",
      s"${tests.length} tests, ${fmt(tests.map(_.duration).sum)} s in total.",
      "",
      "### Slowest tests",
      "",
      "| Test | Seconds |",
      "|---|--:|"
    ) ++ slowestTests.map(t => s"| `${t.selector}` | ${fmt(t.duration)} |") ++ Seq(
      "",
      "### Suites",
      "",
      "| Suite | Tests | Seconds |",
      "|---|--:|--:|"
    ) ++ suiteTimes.map((suite, count, total) => s"| `$suite` | $count | ${fmt(total)} |"))
      .mkString("", "\n", "\n\n")
  os.write.append(summaryFile.toNormalisedPath, summary)
}
