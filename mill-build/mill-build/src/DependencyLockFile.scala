package millbuild.dependencylock

import java.io.IOException
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.security.MessageDigest

import scala.annotation.tailrec
import scala.util.Using

/** The logic of the dependency lock (see `DependencyLock`): the format of the lock file, and what
  * is checked against it.
  *
  * It does not depend on Mill, so that it can be tested on its own (see
  * `.github/scripts/dependency-lock.test.scala`).
  */
object DependencyLockFile {

  /** The hashes of an artifact, as hexadecimal strings */
  final case class Hashes(sha1: String, sha256: String)

  /** Artifacts, by their id: their path in Maven Central for the ones which come from it (or from a
    * mirror of it), their URL for the ones of any other repository
    */
  type Artifacts = Map[String, Hashes]

  /** What is wrong with some artifacts, by their id */
  final case class Problem(description: String, artifacts: Seq[String])

  val mavenCentral = "https://repo1.maven.org/maven2"

  /** The command which writes the lock file */
  val writeCommand = "DEPENDENCY_LOCK_WRITE=true ./mill -i dependencyLock.write"

  val header: String =
    s"""# The artifacts the build and its Mill plugins depend on, with their hashes. See `DependencyLock`.
       |# Do not edit: generate it with `$writeCommand`,
       |# then run `./mill -i dependencyLock.verify`.
       |""".stripMargin

  private def hex(bytes: Array[Byte]): String = bytes.map("%02x".format(_)).mkString

  def hashes(bytes: Array[Byte]): Hashes = {
    def hash(algorithm: String) = hex(MessageDigest.getInstance(algorithm).digest(bytes))
    Hashes(hash("SHA-1"), hash("SHA-256"))
  }

  def hashes(file: Path): Hashes = {
    val sha1   = MessageDigest.getInstance("SHA-1")
    val sha256 = MessageDigest.getInstance("SHA-256")
    Using.resource(Files.newInputStream(file)) { input =>
      val buffer = new Array[Byte](1 << 16)
      Iterator.continually(input.read(buffer)).takeWhile(_ >= 0).foreach { read =>
        sha1.update(buffer, 0, read)
        sha256.update(buffer, 0, read)
      }
    }
    Hashes(hex(sha1.digest()), hex(sha256.digest()))
  }

  /** The content of the lock file of `artifacts` */
  def format(artifacts: Artifacts): String = {
    val lines = artifacts.toSeq.sortBy(_._1).map { case (id, Hashes(sha1, sha256)) =>
      s"$id sha1:$sha1 sha256:$sha256"
    }
    header + lines.map(_ + "\n").mkString
  }

  /** The artifacts of a lock file, or its first malformed line */
  def parse(content: String): Either[String, Artifacts] = {
    val entries =
      content.linesIterator.filterNot(line => line.isEmpty || line.startsWith("#")).toSeq.map {
        line =>
          line.split(' ') match {
            case Array(id, sha1, sha256)
                if sha1.startsWith("sha1:") && sha256.startsWith("sha256:") =>
              Right(id -> Hashes(sha1.stripPrefix("sha1:"), sha256.stripPrefix("sha256:")))
            case _ => Left(s"Malformed line: $line")
          }
      }
    entries.collectFirst { case Left(error) => error }
      .toLeft(entries.collect { case Right(entry) => entry }.toMap)
  }

  /** The id of the artifact coursier downloaded to `file`, if it is in its cache: the artifacts
    * which are not (local ones, like the ones of `~/.ivy2/local`) can't be pinned.
    *
    * The path of a file in the cache of coursier is the URL it was downloaded from, so an artifact
    * has the same id whether it comes from Maven Central or from one of the `centralMirrors`.
    *
    * @param cache
    *   the directory of the cache of coursier
    * @param centralMirrors
    *   the repositories which are (meant to be) copies of Maven Central, itself included
    */
  def artifactId(cache: Path, centralMirrors: Seq[String], file: Path): Option[String] =
    Option.when(file.startsWith(cache) && file != cache) {
      val relative = cache.relativize(file)
      val protocol = relative.getName(0).toString
      val rest     = (1 until relative.getNameCount).map(relative.getName(_).toString).mkString("/")
      val url      = s"$protocol://$rest"
      centralMirrors
        .collectFirst {
          case repository if url.startsWith(s"$repository/") => url.stripPrefix(s"$repository/")
        }
        .getOrElse(url)
    }

  /** Whether the artifact of this id is one of Maven Central, rather than of another repository */
  def isInMavenCentral(id: String): Boolean = !id.contains("://")

  /** The `resolved` artifacts which don't have the hashes of the lock file: they are not the pinned
    * ones
    */
  def mismatches(locked: Artifacts, resolved: Artifacts): Seq[String] =
    resolved.collect { case (id, hashes) if locked.get(id).exists(_ != hashes) => id }.toSeq.sorted

  /** The `resolved` artifacts which are not in the lock file */
  def notPinned(locked: Artifacts, resolved: Iterable[String]): Seq[String] =
    resolved.filterNot(locked.contains).toSeq.distinct.sorted

  val mismatchDescription = "Artifacts whose hashes are not the ones of the lock file"

  val notPinnedDescription =
    s"Artifacts whose hashes are not pinned, pin them with `$writeCommand`"

  val allowedNotPinnedDescription =
    "Artifacts of dependencies added with `--import`, whose hashes are not pinned"

  /** What differs between the `resolved` artifacts and the `locked` ones, if anything */
  def check(locked: Artifacts, resolved: Artifacts): Seq[Problem] = {
    def problem(description: String, artifacts: Seq[String]) =
      Option.when(artifacts.nonEmpty)(Problem(description, artifacts))
    Seq(
      problem(
        s"Artifacts missing from the lock file, update it with `$writeCommand`",
        notPinned(locked, resolved.keys)
      ),
      problem(
        s"Artifacts of the lock file we no longer depend on, update it with `$writeCommand`",
        (locked.keySet -- resolved.keySet).toSeq.sorted
      ),
      problem(mismatchDescription, mismatches(locked, resolved))
    ).flatten
  }

  /** The `locked` artifacts of Maven Central whose SHA-1 is not the `published` one, if any */
  def verify(locked: Artifacts, published: String => String): Seq[Problem] = {
    val mismatches = locked.toSeq.sortBy(_._1).collect {
      case (id, Hashes(sha1, _)) if isInMavenCentral(id) && published(id) != sha1 =>
        s"$id (sha1:$sha1 in the lock file, sha1:${published(id)} in the repository)"
    }
    if (mismatches.isEmpty) Nil
    else Seq(Problem("Artifacts whose SHA-1 is not the published one", mismatches))
  }

  /** The checksum of a checksum file, which can hold more than it (e.g. the name of the file) */
  def parseChecksum(content: String): String = content.trim.split("\\s+").head.toLowerCase

  /** The SHA-1 checksum `repository` publishes for the artifact at `path`.
    *
    * It is asked for again, after `retryDelayMillis`, when the repository rate-limits us or fails,
    * up to `retries` times.
    */
  def publishedSha1(
    repository: String,
    userAgent: Option[String],
    retries: Int,
    retryDelayMillis: Long,
    onRetry: String => Unit
  )(path: String): String = {
    val builder = HttpRequest.newBuilder(URI.create(s"$repository/$path.sha1"))
    userAgent.foreach(builder.header("User-Agent", _))
    val request = builder.build()
    val client  = HttpClient.newHttpClient()
    @tailrec
    def attempt(retries: Int): String = {
      val response = client.send(request, HttpResponse.BodyHandlers.ofString())
      response.statusCode match {
        case 200 => parseChecksum(response.body)
        case status if retries > 0 && (status == 429 || status >= 500) =>
          onRetry(s"HTTP $status for ${request.uri}, retrying")
          Thread.sleep(retryDelayMillis)
          attempt(retries - 1)
        case status => throw new IOException(s"HTTP $status for ${request.uri}")
      }
    }
    attempt(retries)
  }
}
