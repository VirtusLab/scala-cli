package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import java.io.File
import java.nio.file.Paths
import java.util.zip.ZipFile

import scala.cli.integration.TestUtil.stableStdoutOf
import scala.jdk.CollectionConverters.*
import scala.util.Properties

abstract class PublishTestDefinitions
    extends ScalaCliSuite with TestScalaVersionArgs with PublishSlothTestDefinitions {
  this: TestScalaVersion =>
  protected def extraOptions: Seq[String] = scalaVersionArgs ++ TestUtil.extraOptions

  protected object TestCase {
    val expectedMessage    = "Hello"
    val org                = "org.virtuslab.scalacli.test"
    val name               = "simple"
    val version            = "0.2.0-SNAPSHOT"
    val url                = "https://github.com/VirtusLab/scala-cli"
    val license            = "Apache 2.0:http://opensource.org/licenses/Apache-2.0"
    val developer          = "someone|Someone|https://github.com/someone|someone@example.com"
    val testScopeMainClass = "HelloFromTestScope"
    def testInputs(useTestScope: Boolean = false): TestInputs = {
      val inputs = TestInputs(
        os.rel / "project" / "foo" / "Hello.scala" ->
          s"""//> using publish.organization $org
             |//> using publish.name $name
             |//> using publish.version $version
             |//> using publish.url $url
             |//> using publish.license "$license"
             |//> using publish.developer $developer
             |
             |package foo
             |
             |object Hello {
             |  def main(args: Array[String]): Unit =
             |    println(Messages.hello)
             |}
             |""".stripMargin,
        os.rel / "project" / "foo" / "Messages.scala" ->
          s"""package foo
             |
             |object Messages {
             |  def hello = "$expectedMessage"
             |}
             |""".stripMargin
      )
      if (useTestScope)
        inputs.add(os.rel / "project" / "foo" / "test" / s"$testScopeMainClass.scala" ->
          s"""object $testScopeMainClass {
             |  def main(args: Array[String]): Unit =
             |    println(foo.Messages.hello)
             |}
             |""".stripMargin)
      else inputs
    }
    val scalaSuffix: String =
      if (actualScalaVersion.startsWith("3.")) "_3"
      else "_" + actualScalaVersion.split('.').take(2).mkString(".")
    val dependency                       = s"$org:$name$scalaSuffix:$version"
    val expectedArtifactsDir: os.RelPath =
      os.rel / "org" / "virtuslab" / "scalacli" / "test" / s"simple$scalaSuffix" / "0.2.0-SNAPSHOT"
    val expectedJsArtifactsDir: os.RelPath =
      os.rel / "org" / "virtuslab" / "scalacli" / "test" / s"simple_sjs1$scalaSuffix" /
        "0.2.0-SNAPSHOT"
  }

  val baseExpectedArtifacts: Set[String] = Set(
    s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.pom",
    s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.jar",
    s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT-javadoc.jar",
    s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT-sources.jar"
  )

  val expectedArtifacts: Set[os.RelPath] = baseExpectedArtifacts
    .flatMap(n => Seq("", ".md5", ".sha1").map(n + _) :+ (n + ".asc"))
    .map(os.rel / _)

  def expectedSourceEntries(withTestScope: Boolean = false): Set[String] = Set(
    "foo/Hello.scala",
    "foo/Messages.scala"
  ) ++ (if (withTestScope) Set("foo/test/HelloFromTestScope.scala") else Set.empty)

  for {
    useTestScope <- Seq(true, false)
    scopeOpts        = if (useTestScope) Seq("--test") else Nil
    scopeDescription = scopeOpts.headOption.getOrElse("main")
  }
    test(s"simple ($scopeDescription)") {
      val publicKey = {
        val uri = Thread.currentThread().getContextClassLoader
          .getResource("test-keys/key.asc")
          .toURI
        os.Path(Paths.get(uri))
      }
      val secretKey = {
        val uri = Thread.currentThread().getContextClassLoader
          .getResource("test-keys/key.skr")
          .toURI
        os.Path(Paths.get(uri))
      }

      val signingOptions = Seq(
        "--secret-key",
        s"file:$secretKey",
        "--secret-key-password",
        "value:1234",
        "--signer",
        "bc"
      )

      TestCase.testInputs(useTestScope).fromRoot { root =>
        os.proc(
          TestUtil.cli,
          "--power",
          "publish",
          extraOptions,
          signingOptions,
          "project",
          "-R",
          "test-repo",
          scopeOpts
        ).call(
          cwd = root,
          stdin = os.Inherit,
          stdout = os.Inherit
        )

        val files = os.walk(root / "test-repo")
          .filter(os.isFile(_))
          .map(_.relativeTo(root / "test-repo"))
        val notInDir = files.filter(!_.startsWith(TestCase.expectedArtifactsDir))
        expect(notInDir.isEmpty)

        val files0 = files.map(_.relativeTo(TestCase.expectedArtifactsDir)).toSet

        expect((files0 -- expectedArtifacts).isEmpty)
        expect((expectedArtifacts -- files0).isEmpty)
        expect(files0 == expectedArtifacts) // just in case…

        val pom = os.read(
          root / "test-repo" / TestCase.expectedArtifactsDir /
            s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.pom"
        ).replaceAll("\\s+", "")
        val expectedDeveloper =
          """<developer>
            |  <id>someone</id>
            |  <name>Someone</name>
            |  <email>someone@example.com</email>
            |  <url>https://github.com/someone</url>
            |</developer>""".stripMargin.replaceAll("\\s+", "")
        expect(pom.contains(expectedDeveloper))

        val repoArgs =
          Seq[os.Shellable]("-r", "!central", "-r", (root / "test-repo").toNIO.toUri.toASCIIString)
        val mainClassOptions =
          if (useTestScope) Seq("-M", TestCase.testScopeMainClass) else Nil
        val dep = s"org.virtuslab.scalacli.test:simple${TestCase.scalaSuffix}:0.2.0-SNAPSHOT"
        val res = stableStdoutOf(TestUtil.cs, "launch", repoArgs, dep, mainClassOptions)(cwd = root)
        val output = res
        expect(output == TestCase.expectedMessage)

        val sourceJarViaCsStr =
          stableStdoutOf(
            TestUtil.cs,
            "fetch",
            repoArgs,
            "--sources",
            "--intransitive",
            dep
          )(cwd = root)
        val sourceJarViaCs = os.Path(sourceJarViaCsStr, os.pwd)
        val zf             = new ZipFile(sourceJarViaCs.toIO)
        val entries        = zf.entries().asScala.toVector.map(_.getName).toSet
        expect(entries == expectedSourceEntries(useTestScope))

        val signatures = expectedArtifacts.filter(_.last.endsWith(".asc"))
        assert(signatures.nonEmpty)
        val verifyProc = os.proc(
          TestUtil.cli,
          "--power",
          "pgp",
          "verify",
          "--key",
          publicKey,
          signatures.map(os.rel / "test-repo" / TestCase.expectedArtifactsDir / _)
        )
          .call(cwd = root, mergeErrIntoOut = true)
        expect(!verifyProc.out.text().contains(s"invalid signature"))

        val r = stableStdoutOf(
          TestUtil.cli,
          "run",
          "--dep",
          TestCase.dependency,
          "-r",
          (root / "test-repo").toNIO.toUri.toASCIIString,
          mainClassOptions
        )(cwd = root)
        expect(r == TestCase.expectedMessage)
      }
    }

  if !isScala38OrNewer then {
    // I'm not sure this test is even relevant anymore, but in the current shape it won't pass for 3.8+
    // TODO potentially consider if we want to port this to 3.8
    test("simple sign with external JVM process, java version too low") {
      TestUtil.retryOnCi() {
        val publicKey = {
          val uri = Thread.currentThread().getContextClassLoader
            .getResource("test-keys/key.asc")
            .toURI
          os.Path(Paths.get(uri))
        }
        val secretKey = {
          val uri = Thread.currentThread().getContextClassLoader
            .getResource("test-keys/key.skr")
            .toURI
          os.Path(Paths.get(uri))
        }

        val signingOptions = Seq(
          "--secret-key",
          s"file:$secretKey",
          "--secret-key-password",
          "value:1234",
          "--signer",
          "bc",
          "--force-signing-externally",
          "--force-jvm-signing-cli"
        )

        val java8Home =
          os.Path(
            stableStdoutOf(TestUtil.cs, "java-home", "--jvm", "zulu:8")(),
            os.pwd
          )

        val extraEnv = Map(
          "JAVA_HOME" -> java8Home.toString,
          "PATH"      -> ((java8Home / "bin").toString + File.pathSeparator + System.getenv("PATH"))
        )

        TestCase.testInputs().fromRoot { root =>
          val publishRes = os.proc(
            TestUtil.cli,
            "--power",
            "publish",
            extraOptions,
            signingOptions,
            "project",
            "-R",
            "test-repo",
            "-v",
            "-v",
            "-v"
          ).call(
            cwd = root,
            mergeErrIntoOut = true,
            env = extraEnv
          )

          val javaCommandOpt = publishRes.out.text()
            .linesIterator
            .find(_.contains("Running command "))

          expect(javaCommandOpt.isDefined)
          expect(javaCommandOpt.get.contains(" -cp,"))
          expect(javaCommandOpt.get.split(" -cp,").headOption.exists(_.contains("17")))

          val files = os.walk(root / "test-repo")
            .filter(os.isFile(_))
            .map(_.relativeTo(root / "test-repo"))
          val notInDir = files.filter(!_.startsWith(TestCase.expectedArtifactsDir))
          expect(notInDir.isEmpty)

          val files0 = files.map(_.relativeTo(TestCase.expectedArtifactsDir)).toSet

          expect((files0 -- expectedArtifacts).isEmpty)
          expect((expectedArtifacts -- files0).isEmpty)
          expect(files0 == expectedArtifacts) // just in case…

          val repoArgs =
            Seq[os.Shellable](
              "-r",
              "!central",
              "-r",
              (root / "test-repo").toNIO.toUri.toASCIIString
            )
          val dep    = s"org.virtuslab.scalacli.test:simple${TestCase.scalaSuffix}:0.2.0-SNAPSHOT"
          val res    = stableStdoutOf(TestUtil.cs, "launch", repoArgs, dep)(cwd = root)
          val output = res
          expect(output == "Hello")

          val sourceJarViaCsStr =
            stableStdoutOf(
              TestUtil.cs,
              "fetch",
              repoArgs,
              "--sources",
              "--intransitive",
              dep
            )(cwd = root)
          val sourceJarViaCs = os.Path(sourceJarViaCsStr, os.pwd)
          val zf             = new ZipFile(sourceJarViaCs.toIO)
          val entries        = zf.entries().asScala.toVector.map(_.getName).toSet
          expect(entries == expectedSourceEntries())

          val signatures = expectedArtifacts.filter(_.last.endsWith(".asc"))
          assert(signatures.nonEmpty)
          val verifyProc = os.proc(
            TestUtil.cli,
            "--power",
            "pgp",
            "verify",
            "--key",
            publicKey,
            signatures.map(os.rel / "test-repo" / TestCase.expectedArtifactsDir / _)
          )
            .call(cwd = root, mergeErrIntoOut = true)

          expect(!verifyProc.out.text().contains(s"invalid signature"))
        }
      }
    }
  }

  test("artifacts name for scalajs") {
    val baseExpectedArtifacts = Seq(
      s"simple_sjs1${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.pom",
      s"simple_sjs1${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.jar",
      s"simple_sjs1${TestCase.scalaSuffix}-0.2.0-SNAPSHOT-javadoc.jar",
      s"simple_sjs1${TestCase.scalaSuffix}-0.2.0-SNAPSHOT-sources.jar"
    )
    val expectedArtifacts = baseExpectedArtifacts
      .flatMap { n =>
        Seq("", ".md5", ".sha1").map(n + _)
      }
      .map(os.rel / _)
      .toSet

    TestCase.testInputs().fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "publish",
        extraOptions,
        "project",
        "--js",
        "-R",
        "test-repo"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val files = os.walk(root / "test-repo")
        .filter(os.isFile(_))
        .map(_.relativeTo(root / "test-repo"))
      val notInDir = files.filter(!_.startsWith(TestCase.expectedJsArtifactsDir))
      expect(notInDir.isEmpty)

      val files0 = files.map(_.relativeTo(TestCase.expectedJsArtifactsDir)).toSet

      expect((files0 -- expectedArtifacts).isEmpty)
      expect((expectedArtifacts -- files0).isEmpty)
    }
  }

  defaultScalaVersionOnlyTest("custom checksums") {
    val baseExpectedArtifacts = Seq(
      s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.pom",
      s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.jar"
    )
    val expectedArtifacts = baseExpectedArtifacts
      .flatMap { n =>
        Seq("", ".sha1").map(n + _)
      }
      .map(os.rel / _)
      .toSet

    TestCase.testInputs().fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "publish",
        extraOptions,
        "--with-sources=false",
        "--doc=false",
        "--checksum",
        "sha-1",
        "project",
        "-R",
        "test-repo"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit
      )

      val files = os.walk(root / "test-repo")
        .filter(os.isFile(_))
        .map(_.relativeTo(root / "test-repo"))
      val notInDir = files.filter(!_.startsWith(TestCase.expectedArtifactsDir))
      expect(notInDir.isEmpty)

      val files0 = files.map(_.relativeTo(TestCase.expectedArtifactsDir)).toSet

      expect((files0 -- expectedArtifacts).isEmpty)
      expect((expectedArtifacts -- files0).isEmpty)
      expect(files0 == expectedArtifacts) // just in case…
    }
  }

  defaultScalaVersionOnlyTest("checksums passed by extension, including SHA-256 and SHA-512") {
    val expectedArtifacts = Seq(
      s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.pom",
      s"simple${TestCase.scalaSuffix}-0.2.0-SNAPSHOT.jar"
    )
      .flatMap(n => Seq("", ".sha1", ".md5", ".sha256", ".sha512").map(n + _))
      .map(os.rel / _)
      .toSet

    TestCase.testInputs().fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "publish",
        extraOptions,
        "--with-sources=false",
        "--doc=false",
        "--checksum",
        "sha1,md5",
        "--checksum",
        "sha256,SHA512",
        "project",
        "-R",
        "test-repo"
      ).call(cwd = root)

      val files = os.walk(root / "test-repo")
        .filter(os.isFile(_))
        .map(_.relativeTo(root / "test-repo" / TestCase.expectedArtifactsDir))
        .toSet
      expect(files == expectedArtifacts)
    }
  }

  test("correctly list main classes") {
    val (scalaFile1, scalaFile2, scriptName) = ("ScalaMainClass1", "ScalaMainClass2", "ScalaScript")
    val scriptsDir                           = "scripts"
    val inputs                               = TestInputs(
      os.rel / s"$scalaFile1.scala"           -> s"object $scalaFile1 extends App { println() }",
      os.rel / s"$scalaFile2.scala"           -> s"object $scalaFile2 extends App { println() }",
      os.rel / scriptsDir / s"$scriptName.sc" -> "println()"
    )
    inputs.fromRoot { root =>
      val res = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "publish",
        extraOptions,
        ".",
        "--list-main-classes"
      )(cwd = root)
      val output   = res
      val resLocal = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "publish",
        "local",
        extraOptions,
        ".",
        "--list-main-classes"
      )(cwd = root)
      val outputLocal = resLocal
      expect(output == outputLocal)
      val mainClasses = output.linesIterator.toSeq.last.split(" ").toSet

      val scriptMainClassName = if (actualScalaVersion.startsWith("3"))
        s"$scriptsDir.${scriptName}_sc"
      else
        s"$scriptsDir.$scriptName"

      expect(mainClasses == Set(scalaFile1, scalaFile2, scriptMainClassName))
    }
  }

  defaultScalaVersionOnlyTest("no secret key password") {
    val signingOptions = Seq(
      "--secret-key",
      s"file:key.skr",
      "--signer",
      "bc"
    )

    TestCase.testInputs().fromRoot { root =>
      val confDir  = root / "config"
      val confFile = confDir / "test-config.json"

      os.write(confFile, "{}", createFolders = true)

      if (!Properties.isWin)
        os.perms.set(confDir, "rwx------")

      val extraEnv = Map("SCALA_CLI_CONFIG" -> confFile.toString)

      os.proc(
        TestUtil.cli,
        "--power",
        "pgp",
        "create",
        "--email",
        "some_email"
      ).call(cwd = root, env = extraEnv)

      val publicKey = os.Path("key.pub", root)

      os.proc(
        TestUtil.cli,
        "--power",
        "publish",
        extraOptions,
        signingOptions,
        "project",
        "-R",
        "test-repo"
      ).call(cwd = root, env = extraEnv)

      val files = os.walk(root / "test-repo")
        .filter(os.isFile(_))
        .map(_.relativeTo(root / "test-repo"))
      val notInDir = files.filter(!_.startsWith(TestCase.expectedArtifactsDir))
      expect(notInDir.isEmpty)

      val files0 = files.map(_.relativeTo(TestCase.expectedArtifactsDir)).toSet

      expect((files0 -- expectedArtifacts).isEmpty)
      expect((expectedArtifacts -- files0).isEmpty)
      expect(files0 == expectedArtifacts) // just in case…

      val repoArgs =
        Seq[os.Shellable]("-r", "!central", "-r", (root / "test-repo").toNIO.toUri.toASCIIString)
      val dep    = s"org.virtuslab.scalacli.test:simple${TestCase.scalaSuffix}:0.2.0-SNAPSHOT"
      val res    = stableStdoutOf(TestUtil.cs, "launch", repoArgs, dep)(cwd = root)
      val output = res
      expect(output == "Hello")

      val sourceJarViaCsStr =
        stableStdoutOf(
          TestUtil.cs,
          "fetch",
          repoArgs,
          "--sources",
          "--intransitive",
          dep
        )(cwd = root)
      val sourceJarViaCs = os.Path(sourceJarViaCsStr, os.pwd)
      val zf             = new ZipFile(sourceJarViaCs.toIO)
      val entries        = zf.entries().asScala.toVector.map(_.getName).toSet
      expect(entries == expectedSourceEntries())

      val signatures = expectedArtifacts.filter(_.last.endsWith(".asc"))
      assert(signatures.nonEmpty)
      val verifyProc = os.proc(
        TestUtil.cli,
        "--power",
        "pgp",
        "verify",
        "--key",
        publicKey,
        signatures.map(os.rel / "test-repo" / TestCase.expectedArtifactsDir / _)
      ).call(cwd = root, env = extraEnv, mergeErrIntoOut = true)

      expect(!verifyProc.out.text().contains(s"invalid signature"))
    }
  }

  if (!Properties.isWin) // TODO: fix intermittent failures on Windows
    defaultScalaVersionOnlyTest("secret keys in config") {

      TestCase.testInputs().fromRoot { root =>
        val confDir  = root / "config"
        val confFile = confDir / "test-config.json"

        os.write(confFile, "{}", createFolders = true)

        if (!Properties.isWin)
          os.perms.set(confDir, "rwx------")

        val extraEnv = Map("SCALA_CLI_CONFIG" -> confFile.toString)

        os.proc(
          TestUtil.cli,
          "--power",
          "config",
          "--create-pgp-key",
          "--email",
          "some_email",
          "--pgp-password",
          "none"
        ).call(cwd = root, env = extraEnv)

        val secretKeyConfig = os.proc(
          TestUtil.cli,
          "--power",
          "config",
          "pgp.secret-key"
        ).call(cwd = root, env = extraEnv)
          .out.text()

        expect(secretKeyConfig.contains("value:-----BEGIN PGP PRIVATE KEY BLOCK-----"))
        expect(secretKeyConfig.contains("-----END PGP PRIVATE KEY BLOCK-----"))

        os.proc(
          TestUtil.cli,
          "--power",
          "publish",
          extraOptions,
          "--signer",
          "bc",
          "project",
          "-R",
          "test-repo"
        ).call(
          cwd = root,
          stdin = os.Inherit,
          stdout = os.Inherit,
          env = extraEnv
        )

        val files = os.walk(root / "test-repo")
          .filter(os.isFile(_))
          .map(_.relativeTo(root / "test-repo"))
        val notInDir = files.filter(!_.startsWith(TestCase.expectedArtifactsDir))
        expect(notInDir.isEmpty)

        val files0 = files.map(_.relativeTo(TestCase.expectedArtifactsDir)).toSet

        expect((files0 -- expectedArtifacts).isEmpty)
        expect((expectedArtifacts -- files0).isEmpty)
        expect(files0 == expectedArtifacts) // just in case…

        val repoArgs =
          Seq[os.Shellable](
            "-r",
            "!central",
            "-r",
            (root / "test-repo").toNIO.toUri.toASCIIString
          )
        val dep    = s"org.virtuslab.scalacli.test:simple${TestCase.scalaSuffix}:0.2.0-SNAPSHOT"
        val res    = stableStdoutOf(TestUtil.cs, "launch", repoArgs, dep)(cwd = root)
        val output = res
        expect(output == "Hello")

        val sourceJarViaCsStr =
          stableStdoutOf(
            TestUtil.cs,
            "fetch",
            repoArgs,
            "--sources",
            "--intransitive",
            dep
          )(cwd = root)
        val sourceJarViaCs = os.Path(sourceJarViaCsStr, os.pwd)
        val zf             = new ZipFile(sourceJarViaCs.toIO)
        val entries        = zf.entries().asScala.toVector.map(_.getName).toSet
        expect(entries == expectedSourceEntries())

        val publicKey = stableStdoutOf(
          TestUtil.cli,
          "--power",
          "config",
          "pgp.public-key"
        )(cwd = root, env = extraEnv)
          .stripPrefix("value:")

        os.write(os.Path("key.pub", root), publicKey)

        val signatures = expectedArtifacts.filter(_.last.endsWith(".asc"))
        assert(signatures.nonEmpty)
        val verifyProc = os.proc(
          TestUtil.cli,
          "--power",
          "pgp",
          "verify",
          "--key",
          s"key.pub",
          signatures.map(os.rel / "test-repo" / TestCase.expectedArtifactsDir / _)
        )
          .call(cwd = root, env = extraEnv, mergeErrIntoOut = true)

        expect(!verifyProc.out.text().contains(s"invalid signature"))
      }
    }

  defaultScalaVersionOnlyTest("signer=none overrides other options") {

    TestCase.testInputs().fromRoot { root =>
      val confDir  = root / "config"
      val confFile = confDir / "test-config.json"

      os.write(confFile, "{}", createFolders = true)

      if (!Properties.isWin)
        os.perms.set(confDir, "rwx------")

      val extraEnv = Map("SCALA_CLI_CONFIG" -> confFile.toString)

      os.proc(
        TestUtil.cli,
        "--power",
        "config",
        "--create-pgp-key",
        "--email",
        "some_email",
        "--pgp-password",
        "random"
      ).call(cwd = root, env = extraEnv)

      os.proc(
        TestUtil.cli,
        "--power",
        "publish",
        extraOptions,
        "--secret-key",
        "value:INCORRECT_KEY",
        "--signer",
        "none",
        "project",
        "-R",
        "test-repo"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit,
        env = extraEnv
      )

      val files = os.walk(root / "test-repo")
        .filter(os.isFile(_))
        .map(_.relativeTo(root / "test-repo"))
      val notInDir = files.filter(!_.startsWith(TestCase.expectedArtifactsDir))
      expect(notInDir.isEmpty)

      val files0 = files.map(_.relativeTo(TestCase.expectedArtifactsDir)).toSet

      val expectedArtifactsNotSigned = expectedArtifacts.filterNot(_.last.contains(".asc"))

      expect((files0 -- expectedArtifactsNotSigned).isEmpty)
      expect((expectedArtifactsNotSigned -- files0).isEmpty)
      expect(files0 == expectedArtifactsNotSigned) // just in case…
    }
  }

  defaultScalaVersionOnlyTest("incorrect or missing secret key password") {

    TestCase.testInputs().fromRoot { root =>
      val confDir  = root / "config"
      val confFile = confDir / "test-config.json"

      os.write(confFile, "{}", createFolders = true)

      if (!Properties.isWin)
        os.perms.set(confDir, "rwx------")

      val extraEnv = Map("SCALA_CLI_CONFIG" -> confFile.toString)

      os.proc(
        TestUtil.cli,
        "--power",
        "pgp",
        "create",
        "--email",
        "test@test.com",
        "--password",
        "value:1234",
        "--dest",
        "new_key"
      ).call(
        cwd = root,
        stdin = os.Inherit,
        stdout = os.Inherit,
        env = extraEnv
      )

      val wrongPasswordProc = os.proc(
        TestUtil.cli,
        "--power",
        "publish",
        extraOptions,
        "--secret-key",
        "file:new_key.skr",
        "--secret-key-password",
        "value:WRONG_PASSWORD",
        "project",
        "-R",
        "test-repo"
      ).call(
        cwd = root,
        check = false,
        env = extraEnv,
        mergeErrIntoOut = true
      )

      expect(wrongPasswordProc.exitCode != 0)
      expect(wrongPasswordProc.out.text().contains(
        "Failed to decrypt the PGP secret key, make sure the provided password is correct!"
      ))

      val noPasswordProc = os.proc(
        TestUtil.cli,
        "--power",
        "publish",
        extraOptions,
        "--secret-key",
        "file:new_key.skr",
        "project",
        "-R",
        "test-repo"
      ).call(
        cwd = root,
        check = false,
        env = extraEnv,
        mergeErrIntoOut = true
      )

      expect(noPasswordProc.exitCode != 0)
      expect(noPasswordProc.out.text().contains(
        "Failed to decrypt the PGP secret key, provide a password!"
      ))

    }
  }
}
