//> using scala 3
//> using file ../../mill-build/mill-build/src/DependencyLockFile.scala
//> using test.dep org.scalameta::munit::1.3.6

// Tests of the logic of the dependency lock of the build, run with
// `scala-cli test .github/scripts/dependency-lock.test.scala` from the root directory.

import com.sun.net.httpserver.HttpServer
import millbuild.dependencylock.DependencyLockFile
import millbuild.dependencylock.DependencyLockFile.{Hashes, Problem}

import java.net.InetSocketAddress
import java.nio.file.{Files, Path}
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

import scala.jdk.CollectionConverters.*

class DependencyLockFileTests extends munit.FunSuite:

  val central = "https://repo1.maven.org/maven2"
  val mirror  = "https://maven-central.storage-download.googleapis.com/maven2"

  val a         = "org/a/a/1.0/a-1.0.jar"
  val b         = "org/b/b/2.0/b-2.0.jar"
  val snapshot  = "https://example.org/snapshots/org/c/c/3.0-SNAPSHOT/c-3.0-SNAPSHOT.jar"
  val artifacts = Map(a -> Hashes("a1", "a256"), b -> Hashes("b1", "b256"))

  val abcHashes = Hashes(
    "a9993e364706816aba3e25717850c26c9cd0d89d",
    "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
  )

  test("hashes of some bytes"):
    assertEquals(DependencyLockFile.hashes("abc".getBytes("UTF-8")), abcHashes)

  test("hashes of a file"):
    val file = Files.createTempFile("dependency-lock", ".jar")
    try
      Files.write(file, "abc".getBytes("UTF-8"))
      assertEquals(DependencyLockFile.hashes(file), abcHashes)
    finally Files.delete(file)

  test("the lock file lists the artifacts in order, after its header"):
    assertEquals(
      DependencyLockFile.format(artifacts.toSeq.reverse.toMap),
      DependencyLockFile.header + s"$a sha1:a1 sha256:a256\n$b sha1:b1 sha256:b256\n"
    )

  test("a lock file is parsed back to its artifacts"):
    assertEquals(DependencyLockFile.parse(DependencyLockFile.format(artifacts)), Right(artifacts))
    assertEquals(
      DependencyLockFile.parse(DependencyLockFile.format(Map.empty)),
      Right(Map.empty[String, Hashes])
    )

  test("a malformed line of a lock file is an error"):
    for line <- Seq(
        s"$a sha1:a1",
        s"$a a1 a256",
        s"$a sha256:a256 sha1:a1",
        s"$a sha1:a1 sha256:a256 more"
      )
    do
      assertEquals(
        DependencyLockFile.parse(s"$b sha1:b1 sha256:b256\n$line\n"),
        Left(s"Malformed line: $line")
      )

  val cache: Path = Path.of("/home/user/.cache/coursier/v1")

  def artifactId(file: Path): Option[String] =
    DependencyLockFile.artifactId(cache, Seq(central, mirror), file)

  test(
    "the id of an artifact is the same whether it was downloaded from Maven Central or a mirror"
  ):
    assertEquals(artifactId(cache.resolve(s"https/repo1.maven.org/maven2/$a")), Some(a))
    assertEquals(
      artifactId(cache.resolve(s"https/maven-central.storage-download.googleapis.com/maven2/$a")),
      Some(a)
    )

  test("the id of an artifact of another repository is its URL"):
    val file = cache.resolve("https/example.org/snapshots/org/c/c/3.0-SNAPSHOT/c-3.0-SNAPSHOT.jar")
    assertEquals(artifactId(file), Some(snapshot))
    // not Maven Central, even though it starts like it
    assertEquals(
      artifactId(cache.resolve(s"https/repo1.maven.org/maven2.example/$a")),
      Some(s"https://repo1.maven.org/maven2.example/$a")
    )

  test("a file which is not in the cache of coursier has no id"):
    assertEquals(artifactId(Path.of(s"/home/user/.ivy2/local/$a")), None)
    assertEquals(artifactId(Path.of("/home/user/.cache/coursier/v1.other/https/a.jar")), None)
    assertEquals(artifactId(cache), None)

  test("only the artifacts identified by a path are the ones of Maven Central"):
    assert(DependencyLockFile.isInMavenCentral(a))
    assert(!DependencyLockFile.isInMavenCentral(snapshot))

  test("the resolved artifacts of the lock file pass the check"):
    assertEquals(DependencyLockFile.check(artifacts, artifacts), Nil)

  test("a resolved artifact missing from the lock file fails the check"):
    val Seq(Problem(description, ids)) =
      DependencyLockFile.check(artifacts - b, artifacts): @unchecked
    assert(description.contains("missing from the lock file"), description)
    assertEquals(ids, Seq(b))

  test("an artifact of the lock file which is not resolved fails the check"):
    val Seq(Problem(description, ids)) =
      DependencyLockFile.check(artifacts, artifacts - a): @unchecked
    assert(description.contains("no longer depend on"), description)
    assertEquals(ids, Seq(a))

  test("a resolved artifact with another hash than in the lock file fails the check"):
    for hashes <- Seq(Hashes("a1", "other"), Hashes("other", "a256")) do
      val Seq(Problem(description, ids)) =
        DependencyLockFile.check(artifacts, artifacts + (a -> hashes)): @unchecked
      assert(description.contains("not the ones of the lock file"), description)
      assertEquals(ids, Seq(a))

  test("all that differs from the lock file is reported"):
    val c        = "org/c/c/3.0/c-3.0.jar"
    val resolved = Map(a -> Hashes("other", "a256"), c -> Hashes("c1", "c256"))
    assertEquals(
      DependencyLockFile.check(artifacts, resolved).map(_.artifacts),
      Seq(Seq(c), Seq(b), Seq(a))
    )

  test("the resolved artifacts with other hashes than in the lock file are mismatches"):
    assertEquals(DependencyLockFile.mismatches(artifacts, artifacts), Nil)
    assertEquals(
      DependencyLockFile.mismatches(artifacts, artifacts + (a -> Hashes("a1", "other"))),
      Seq(a)
    )
    assertEquals(
      DependencyLockFile.mismatches(artifacts, artifacts + (b -> Hashes("other", "b256"))),
      Seq(b)
    )

  test("a resolved artifact which is not in the lock file is not a mismatch, but is not pinned"):
    assertEquals(DependencyLockFile.mismatches(artifacts - a, artifacts), Nil)
    assertEquals(DependencyLockFile.notPinned(artifacts - a, Seq(b, a, a)), Seq(a))
    assertEquals(DependencyLockFile.notPinned(artifacts, artifacts.keys), Nil)

  test("a lock file with the published SHA-1 checksums is verified"):
    assertEquals(DependencyLockFile.verify(artifacts, Map(a -> "a1", b -> "b1")), Nil)

  test("a lock file with another SHA-1 than the published one is not verified"):
    val Seq(Problem(_, mismatches)) =
      DependencyLockFile.verify(artifacts, Map(a -> "a1", b -> "other")): @unchecked
    assertEquals(mismatches.length, 1)
    assert(mismatches.head.startsWith(b), mismatches.head)

  test("the artifacts which are not from Maven Central are not verified against it"):
    val locked = artifacts + (snapshot -> Hashes("c1", "c256"))
    assertEquals(DependencyLockFile.verify(locked, Map(a -> "a1", b -> "b1")), Nil)

  test("the checksum of a checksum file"):
    val sha1 = abcHashes.sha1
    for content <- Seq(sha1, s"$sha1\n", s"$sha1  a-1.0.jar\n", sha1.toUpperCase) do
      assertEquals(DependencyLockFile.parseChecksum(content), sha1)

  /** Runs `body` with the URL of a repository answering requests with the `responses` (status and
    * body), one after the other, and with the paths and user agents of the requests it got so far.
    */
  def withRepository[T](responses: (Int, String)*)(
    body: (String, () => Seq[(String, String)]) => T
  ): T =
    val requests = ConcurrentLinkedQueue[(String, String)]()
    val count    = AtomicInteger()
    val server   = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext(
      "/",
      exchange =>
        requests.add(
          exchange.getRequestURI.getPath -> exchange.getRequestHeaders.getFirst("User-Agent")
        )
        val (status, content) = responses(count.getAndIncrement() min (responses.length - 1))
        val bytes             = content.getBytes("UTF-8")
        exchange.sendResponseHeaders(status, if bytes.isEmpty then -1 else bytes.length)
        if bytes.nonEmpty then exchange.getResponseBody.write(bytes)
        exchange.close()
    )
    server.start()
    try body(s"http://127.0.0.1:${server.getAddress.getPort}/maven2", () => requests.asScala.toSeq)
    finally server.stop(0)

  def publishedSha1(repository: String, retries: Int = 2, onRetry: String => Unit = _ => ()) =
    DependencyLockFile.publishedSha1(
      repository,
      Some("test-agent"),
      retries,
      retryDelayMillis = 1,
      onRetry
    )(a)

  test("the published SHA-1 is the one of the checksum file of the artifact"):
    withRepository(200 -> "a1  a-1.0.jar\n"): (repository, requests) =>
      assertEquals(publishedSha1(repository), "a1")
      assertEquals(requests(), Seq(s"/maven2/$a.sha1" -> "test-agent"))

  test("the published SHA-1 is asked for again when the repository rate-limits us or fails"):
    withRepository(429 -> "", 503 -> "", 200 -> "a1"): (repository, requests) =>
      var retries = 0
      assertEquals(publishedSha1(repository, onRetry = _ => retries += 1), "a1")
      assertEquals(retries, 2)
      assertEquals(requests().length, 3)

  test("a repository which keeps rate-limiting us is an error"):
    withRepository(429 -> ""): (repository, requests) =>
      val error = intercept[java.io.IOException](publishedSha1(repository))
      assert(error.getMessage.contains("HTTP 429"), error.getMessage)
      assertEquals(requests().length, 3)

  test("an artifact the repository doesn't have is an error, without asking again"):
    withRepository(404 -> ""): (repository, requests) =>
      val error = intercept[java.io.IOException](publishedSha1(repository))
      assert(error.getMessage.contains("HTTP 404"), error.getMessage)
      assertEquals(requests().length, 1)

  test("the lock file of the build is well-formed"):
    val lockFile = Path.of("project/dependencies.lock")
    assume(Files.exists(lockFile), "not run from the root directory")
    val content = String(Files.readAllBytes(lockFile), "UTF-8")
    val parsed  = DependencyLockFile.parse(content)
    assert(parsed.isRight, parsed)
    assertEquals(DependencyLockFile.format(parsed.toOption.get), content)
