package scala.cli.integration

import java.util.concurrent.{TimeUnit, TimeoutException}

import scala.concurrent.duration.{Duration, FiniteDuration}
import scala.concurrent.{Future, Promise}
import scala.util.Properties

abstract class ScalaCliSuite extends munit.FunSuite {
  given scalaCliSuite: ScalaCliSuite = this

  private val resourceTracker = new ResourceTracker

  private[integration] def trackSubprocess[P <: os.SubProcess](proc: P): P =
    resourceTracker.trackSubprocess(proc)

  private[integration] def trackThread[T <: Thread](thread: T): T =
    resourceTracker.trackThread(thread)

  private[integration] def trackFuture[F <: Future[?]](future: F): F =
    resourceTracker.trackFuture(future)

  implicit class BeforeEachOpts(munitContext: BeforeEach) {
    def locationAbsolutePath: os.Path = os.Path(munitContext.test.location.path)
  }

  implicit class AfterEachOpts(munitContext: AfterEach) {
    def locationAbsolutePath: os.Path = os.Path(munitContext.test.location.path)
  }
  val testStartEndLogger: Fixture[Unit] = new Fixture[Unit]("files") {
    def apply(): Unit = ()

    override def beforeEach(context: BeforeEach): Unit = {
      resourceTracker.clear()
      val fileName = context.locationAbsolutePath.baseName
      System.err.println(
        s">==== ${TestUtil.timestamp} ${Console.CYAN}Running '${context.test.name}' from $fileName${Console.RESET}"
      )
    }

    override def afterEach(context: AfterEach): Unit = {
      resourceTracker.drain()
      System.out.flush()
      System.err.flush()
      val fileName = context.locationAbsolutePath.baseName
      System.err.println(
        s"X==== ${TestUtil.timestamp} ${Console.CYAN}Finishing '${context.test.name}' from $fileName${Console.RESET}"
      )
    }

    override def afterAll(): Unit = {
      super.afterAll()
      // Clean up cached JDKs after all tests have run on Linux native CI runners
      if isCI && Properties.isLinux then TestUtil.cleanCachedJdks()
      else System.err.println("Skipping cached JDKs cleanup")
    }
  }

  override def munitTimeout: Duration = new FiniteDuration(300, TimeUnit.SECONDS)

  // munit runs synchronous test bodies on the runner thread, so `munitTimeout` only gets reported
  // once the body returns: a hung body blocks the whole suite until the CI job is cancelled.
  // Running the body on its own thread lets us fail the test (and interrupt the body) on time.
  override def munitTestTransforms: List[TestTransform] =
    bodyTimeoutTransform :: super.munitTestTransforms

  private def bodyTimeoutTransform: TestTransform = new TestTransform(
    "bodyTimeout",
    test =>
      test.withBody { () =>
        munitTimeout match
          case timeout: FiniteDuration => runBodyWithTimeout(test, timeout)
          case _                       => test.body()
      }
  )

  private def runBodyWithTimeout(test: Test, timeout: FiniteDuration): Future[Any] =
    val result     = Promise[Any]()
    val bodyThread = new ScalaCliSuite.TestBodyThread(
      s"test-body: ${test.name}",
      () =>
        result.completeWith(
          try test.body()
          catch case t: Throwable => Future.failed(t)
        )
    )
    bodyThread.start()
    bodyThread.join(timeout.toMillis)
    if bodyThread.isAlive then
      bodyThread.timedOut = true
      bodyThread.interrupt()
      Future.failed(new TimeoutException(s"test timed out after $timeout, interrupted it"))
    else result.future

  override def munitFixtures: List[Fixture[Unit]] = List(testStartEndLogger)
  def group: ScalaCliSuite.TestGroup              = ScalaCliSuite.TestGroup.First

  override def munitIgnore: Boolean =
    Option(System.getenv("SCALA_CLI_IT_GROUP"))
      .flatMap(_.toIntOption)
      .exists(_ != group.idx)

  private def sanityOnly: Boolean =
    Option(System.getenv("SCALA_CLI_IT_SANITY")).exists(_.equalsIgnoreCase("true"))

  /** Tags selecting the tests of this suite which are run in the sanity batch. */
  def sanityTags: Set[munit.Tag] =
    Set(ScalaCliSuite.sanity) ++
      (if Properties.isWin then Set(ScalaCliSuite.windowsSanity) else Set.empty)

  private[integration] def selectSanityTests(tests: Seq[Test]): Seq[Test] =
    tests.filter(_.tags.exists(sanityTags.contains))

  override def munitTests(): Seq[Test] =
    val all = super.munitTests()
    if sanityOnly then selectSanityTests(all) else all

  override def munitFlakyOK: Boolean = TestUtil.isCI

  // Mirrors munit's `.flaky`: `test("foo".sanity)` marks a test to be run in the sanity batch.
  // `.scala2Sanity`, `.scala212Sanity` and `.scala213Sanity` mark tests to be run in the sanity
  // batch of suites testing Scala 2 (any), 2.12 and 2.13, respectively.
  // `.ltsSanity` marks tests to be run in the sanity batch of suites testing a Scala 3 LTS.
  // `.windowsSanity` marks tests to be run in any sanity batch on Windows.
  // Both overloads are needed, as Scala won't chain the `String => TestOptions` conversion
  // with an extension method.
  extension (options: munit.TestOptions)
    def sanity: munit.TestOptions         = options.tag(ScalaCliSuite.sanity)
    def scala2Sanity: munit.TestOptions   = options.tag(ScalaCliSuite.scala2Sanity)
    def scala212Sanity: munit.TestOptions = options.tag(ScalaCliSuite.scala212Sanity)
    def scala213Sanity: munit.TestOptions = options.tag(ScalaCliSuite.scala213Sanity)
    def ltsSanity: munit.TestOptions      = options.tag(ScalaCliSuite.ltsSanity)
    def windowsSanity: munit.TestOptions  = options.tag(ScalaCliSuite.windowsSanity)
  extension (name: String)(using munit.Location)
    def sanity: munit.TestOptions         = munit.TestOptions(name).sanity
    def scala2Sanity: munit.TestOptions   = munit.TestOptions(name).scala2Sanity
    def scala212Sanity: munit.TestOptions = munit.TestOptions(name).scala212Sanity
    def scala213Sanity: munit.TestOptions = munit.TestOptions(name).scala213Sanity
    def ltsSanity: munit.TestOptions      = munit.TestOptions(name).ltsSanity
    def windowsSanity: munit.TestOptions  = munit.TestOptions(name).windowsSanity

  def exitBloop: os.CommandResult = os.proc(TestUtil.cli, "--power", "bloop", "exit").call()

  val cleanBloopFixture =
    FunFixture[os.CommandResult](setup = _ => exitBloop, teardown = _ => exitBloop)
}

object ScalaCliSuite {
  val sanity: munit.Tag         = new munit.Tag("sanity")
  val scala2Sanity: munit.Tag   = new munit.Tag("scala2Sanity")
  val scala212Sanity: munit.Tag = new munit.Tag("scala212Sanity")
  val scala213Sanity: munit.Tag = new munit.Tag("scala213Sanity")
  val ltsSanity: munit.Tag      = new munit.Tag("ltsSanity")
  val windowsSanity: munit.Tag  = new munit.Tag("windowsSanity")

  private final class TestBodyThread(name: String, body: () => Unit) extends Thread(name) {
    setDaemon(true)
    @volatile var timedOut: Boolean = false
    override def run(): Unit        = body()
  }

  /** Whether the current thread runs the body of a test which has already timed out. */
  def currentTestTimedOut: Boolean =
    Thread.currentThread() match
      case t: TestBodyThread => t.timedOut
      case _                 => false

  sealed abstract class TestGroup(val idx: Int) extends Product with Serializable
  object TestGroup {
    case object First   extends TestGroup(1) // Scala 3 Next / default
    case object Second  extends TestGroup(2) // Scala 2.13
    case object Third   extends TestGroup(3) // Scala 2.12
    case object Fourth  extends TestGroup(4) // Scala 3.9 LTS (current)
    case object Fifth   extends TestGroup(5) // Scala 3 Next RC
    case object Sixth   extends TestGroup(6) // Scala 3.3 LTS (legacy)
    case object Seventh extends TestGroup(7) // Scala 3.3 LTS (legacy) RC
    case object Eighth  extends TestGroup(8) // Scala 3.9 LTS (current) RC
  }
}
