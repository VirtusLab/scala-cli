package scala.build.tests

import com.eed3si9n.expecty.Expecty.expect
import coursier.cache.Cache.Fetch
import coursier.cache.{ArchiveCache, ArtifactError, Cache}
import coursier.util.{Artifact, EitherT, Task}
import dependency.*

import java.io.File
import java.nio.charset.StandardCharsets

import scala.build.Ops.*
import scala.build.errors.{
  Diagnostic,
  UnrecognizedJsEsVersionError,
  UsingDirectiveValueNumError,
  UsingDirectiveWrongValueTypeError
}
import scala.build.input.ScalaCliInvokeData
import scala.build.internal.ScalaJsLinkerConfig
import scala.build.options.{BuildOptions, Scope, SuppressWarningOptions}
import scala.build.preprocessing.Preprocessor
import scala.build.{CrossSources, Position, Sources}
import scala.concurrent.ExecutionContext

class SourcesTests extends TestUtil.ScalaCliBuildSuite {
  def scalaVersion: String         = "2.13.5"
  def scalaParams: ScalaParameters = ScalaParameters(scalaVersion)
  def scalaBinaryVersion: String   = scalaParams.scalaBinaryVersion

  given ScalaCliInvokeData = ScalaCliInvokeData.dummy

  val preprocessors: Seq[Preprocessor] = Sources.defaultPreprocessors(
    ArchiveCache().copy(cache =
      new Cache[Task] {
        def fetch: Fetch[Task] = _ => sys.error("shouldn't be used")
        def file(artifact: Artifact): EitherT[Task, ArtifactError, File] =
          sys.error("shouldn't be used")
        def ec: ExecutionContext = sys.error("shouldn't be used")
      }
    ),
    None,
    () => sys.error("shouldn't be used")
  )

  for (
    (singularAlias, pluralAlias) <-
      List(("lib", "libs"), ("dep", "deps"), ("dependency", "dependencies"))
  )
    test(s"dependencies in .scala - using aliases: $pluralAlias and $singularAlias") {
      val testInputs = TestInputs(
        os.rel / "something.scala" ->
          s"""//> using $pluralAlias org1:name1:1.1 org2::name2:2.2
             |//> using $singularAlias org3:::name3:3.3
             |import scala.collection.mutable
             |
             |object Something {
             |  def a = 1
             |}
             |""".stripMargin
      )
      val expectedDeps = Seq(
        dep"org1:name1:1.1",
        dep"org2::name2:2.2",
        dep"org3:::name3:3.3"
      )
      testInputs.withInputs { (root, inputs) =>
        val (crossSources, _) =
          CrossSources.forInputs(
            inputs,
            preprocessors,
            TestLogger(),
            SuppressWarningOptions()
          ).orThrow

        val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
        val sources       =
          scopedSources.sources(
            Scope.Main,
            crossSources.sharedOptions(BuildOptions()),
            root,
            TestLogger()
          )
            .orThrow

        val obtainedDeps = sources.buildOptions.classPathOptions.extraDependencies.toSeq.map(
          _.value
        )

        expect(obtainedDeps.sortBy(_.version) == expectedDeps.sortBy(_.version))
        expect(sources.paths.length == 1)
        val path = os.rel / "something.scala"
        expect(sources.paths.map(_._2) == Seq(path))
        expect(sources.inMemory.isEmpty)
      }
    }

  test("dependencies in .scala - using witin tests") {
    val testInputs = TestInputs(
      os.rel / "something.test.scala" ->
        """//> using deps org1:name1:1.1 org2::name2:2.2
          |//> using dep org3:::name3:3.3
          |import scala.collection.mutable
          |
          |object Something {
          |  def a = 1
          |}
          |""".stripMargin
    )
    val expectedDeps = Nil
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      expect(
        sources.buildOptions.classPathOptions.extraDependencies.toSeq.map(_.value) == expectedDeps
      )
      expect(sources.paths.isEmpty)
      expect(sources.inMemory.isEmpty)
    }
  }

  test("dependencies in .scala - using URL with query parameters") {
    val testInputs = TestInputs(
      os.rel / "something.scala" ->
        """| //> using file http://github.com/VirtusLab/scala-cli/blob/main/modules/core/src/main/scala/scala/build/internals/Name.scala?version=3
           |
           |object Main {
           |}
           |""".stripMargin
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions(),
          download = _ => Right(Array.empty[Byte])
        ).orThrow
      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        ).orThrow

      expect(sources.paths.length == 1)
      expect(sources.inMemory.length == 1)
      expect(sources.inMemory.head.generatedRelPath.last == "Name.scala")
    }
  }

  test("dependencies in .test.scala - using") {
    val testInputs = TestInputs(
      os.rel / "something.test.scala" ->
        """//> using deps org1:name1:1.1 org2::name2:2.2
          |//> using dep org3:::name3:3.3
          |import scala.collection.mutable
          |
          |object Something {
          |  def a = 1
          |}
          |""".stripMargin
    )
    val expectedDeps = Nil
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      expect(
        sources.buildOptions.classPathOptions.extraDependencies.toSeq.map(_.value) == expectedDeps
      )
      expect(sources.paths.isEmpty)
      expect(sources.inMemory.isEmpty)
    }
  }

  test("dependencies in test/name.scala") {
    val files = Seq(
      os.rel / "test" / "something.scala" ->
        """//> using deps org1:name1:1.1 org2::name2:2.2
          |//> using dep org3:::name3:3.3
          |import scala.collection.mutable
          |
          |object Something {
          |  def a = 1
          |}
          |""".stripMargin
    )
    val testInputs = TestInputs(files, Seq("."))
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      expect(sources.buildOptions.classPathOptions.extraDependencies.toSeq.map(_.value).isEmpty)
      expect(sources.paths.isEmpty)
      expect(sources.inMemory.isEmpty)
    }
  }

  test("dependencies in .scala - //> using") {
    val testInputs = TestInputs(
      os.rel / "something.scala" ->
        """//> using dep org1:name1:1.1
          |//> using dep org2::name2:2.2
          |//> using dep org3:::name3:3.3
          |import scala.collection.mutable
          |
          |object Something {
          |  def a = 1
          |}
          |""".stripMargin
    )
    val expectedDeps = Seq(
      dep"org1:name1:1.1",
      dep"org2::name2:2.2",
      dep"org3:::name3:3.3"
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      expect(
        sources.buildOptions.classPathOptions.extraDependencies.toSeq.map(_.value) == expectedDeps
      )
      expect(sources.paths.length == 1)
      val path = os.rel / "something.scala"
      expect(sources.paths.map(_._2) == Seq(path))
      expect(sources.inMemory.isEmpty)
    }
  }

  test("dependencies in .java - //> using") {
    val testInputs = TestInputs(
      os.rel / "Something.java" ->
        """//> using dep org1:name1:1.1
          |//> using dep org2::name2:2.2
          |//> using dep org3:::name3:3.3
          |
          |public class Something {
          |  public Int a = 1;
          |}
          |""".stripMargin
    )
    val expectedDeps = Seq(
      dep"org1:name1:1.1",
      dep"org2::name2:2.2",
      dep"org3:::name3:3.3"
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      expect(
        sources.buildOptions.classPathOptions.extraDependencies.toSeq.map(_.value) == expectedDeps
      )
      expect(sources.paths.length == 1)
      val path = os.rel / "Something.java"
      expect(sources.paths.map(_._2) == Seq(path))
      expect(sources.inMemory.isEmpty)
    }
  }

  /** Asserts that the only Java source produced by `testInputs` is routed to the test scope and is
    * reachable on disk at `expectedOnDiskPath`.
    */
  private def expectJavaFileRoutedToTestScope(
    testInputs: TestInputs,
    expectedOnDiskPath: os.RelPath
  ): Unit =
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val mainSources   =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        ).orThrow
      val testSources =
        scopedSources.sources(
          Scope.Test,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        ).orThrow

      expect(mainSources.paths.isEmpty)
      expect(mainSources.inMemory.isEmpty)
      val onDiskPaths           = testSources.paths.map(_._2)
      val inMemoryOriginalPaths =
        testSources.inMemory.flatMap(_.originalPath.toOption.map(_._1: os.SubPath))
      expect((onDiskPaths ++ inMemoryOriginalPaths.map(os.rel / _)) == Seq(expectedOnDiskPath))
    }

  private val javaTestPublicClassName: String = "Something"
  private val javaTestSourceContent: String   =
    s"""public class $javaTestPublicClassName {
       |  public int a = 1;
       |}
       |""".stripMargin

  test("a .test.java file should be routed to the test scope") {
    val onDiskPath = os.rel / s"$javaTestPublicClassName.test.java"
    val testInputs = TestInputs(onDiskPath -> javaTestSourceContent)
    expectJavaFileRoutedToTestScope(testInputs, onDiskPath)
  }

  test("a .test.java file's generated path strips the .test infix for javac") {
    val onDiskPath = os.rel / s"$javaTestPublicClassName.test.java"
    TestInputs(onDiskPath -> javaTestSourceContent).withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val testSources   =
        scopedSources.sources(
          Scope.Test,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        ).orThrow

      val expectedGeneratedRelPath = os.rel / s"$javaTestPublicClassName.java"
      expect(testSources.paths.isEmpty)
      expect(testSources.inMemory.length == 1)
      expect(testSources.inMemory.head.generatedRelPath == expectedGeneratedRelPath)
    }
  }

  test("a .java file under a test/ directory should be routed to the test scope") {
    val onDiskPath = os.rel / "test" / s"$javaTestPublicClassName.java"
    val testInputs = TestInputs(Seq(onDiskPath -> javaTestSourceContent), Seq("."))
    expectJavaFileRoutedToTestScope(testInputs, onDiskPath)
  }

  test("a .java file with //> using target.scope test should be routed to the test scope") {
    val onDiskPath = os.rel / s"$javaTestPublicClassName.java"
    val testInputs = TestInputs(
      onDiskPath ->
        s"""//> using target.scope test
           |
           |$javaTestSourceContent""".stripMargin
    )
    expectJavaFileRoutedToTestScope(testInputs, onDiskPath)
  }

  test("should skip SheBang in .sc and .scala") {
    val testInputs = TestInputs(
      os.rel / "something1.sc" ->
        """#!/usr/bin/env scala-cli
          |
          |println("Hello World")""".stripMargin,
      os.rel / "something2.sc" ->
        """#!/usr/bin/scala-cli
          |
          |println("Hello World")""".stripMargin,
      os.rel / "something3.sc" ->
        """#!/usr/bin/scala-cli
          |#! nix-shell -i scala-cli
          |
          |println("Hello World")""".stripMargin,
      os.rel / "something4.sc" ->
        """#!/usr/bin/scala-cli
          |#! nix-shell -i scala-cli
          |
          |!#
          |
          |println("Hello World")""".stripMargin,
      os.rel / "something5.sc" ->
        """#!/usr/bin/scala-cli
          |
          |println("Hello World #!")""".stripMargin,
      os.rel / "multiline.sc" ->
        """#!/usr/bin/scala-cli
          |# comment
          |VAL=1
          |!#
          |
          |println("Hello World #!")""".stripMargin,
      os.rel / "hasBangHashInComment.sc" ->
        """#!/usr/bin/scala-cli
          |
          |
          |
          |
          |println("Hello World !#")""".stripMargin
    )
    val expectedParsedCodes = Seq(
      """
        |println("Hello World")""".stripMargin,
      """
        |println("Hello World")""".stripMargin,
      """
        |
        |
        |println("Hello World")""".stripMargin,
      """
        |
        |
        |
        |println("Hello World")""".stripMargin,
      """
        |
        |println("Hello World #!")""".stripMargin,
      """
        |
        |
        |
        |
        |println("Hello World #!")""".stripMargin,
      """
        |
        |
        |
        |
        |println("Hello World !#")""".stripMargin
    )

    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      val parsedCodes: Seq[String] =
        sources.inMemory.map(_.content).map(s => new String(s, StandardCharsets.UTF_8))

      parsedCodes.zip(expectedParsedCodes).foreach { case (parsedCode, expectedCode) =>
        showDiff(parsedCode, expectedCode)
        expect(parsedCode.contains(expectedCode))
      }
    }
  }
  def showDiff(parsed: String, expected: String): Unit = {
    if (!parsed.contains(expected))
      for (((p, e), i) <- (parsed zip expected).zipWithIndex) {
        val ps = TestUtil.c2s(p)
        val es = TestUtil.c2s(e)
        if (ps != es)
          System.err.printf("%2d: [%s]!=[%s]\n", i, ps, es)
      }
  }

  test("dependencies in .sc - using") {
    val testInputs = TestInputs(
      os.rel / "something.sc" ->
        """//> using deps org1:name1:1.1 org2::name2:2.2 org3:::name3:3.3
          |import scala.collection.mutable
          |
          |def a = 1
          |""".stripMargin
    )
    val expectedDeps = Seq(
      dep"org1:name1:1.1",
      dep"org2::name2:2.2",
      dep"org3:::name3:3.3"
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      expect(
        sources.buildOptions.classPathOptions.extraDependencies.toSeq.map(_.value) == expectedDeps
      )
      expect(sources.paths.isEmpty)
      expect(sources.inMemory.length == 1)
      val path = os.rel / "something.scala"
      expect(sources.inMemory.map(_.generatedRelPath) == Seq(path))
    }
  }

  test("dependencies in .sc - //> using") {
    val testInputs = TestInputs(
      os.rel / "something.sc" ->
        """//> using dep org1:name1:1.1
          |//> using dep org2::name2:2.2
          |//> using dep org3:::name3:3.3
          |import scala.collection.mutable
          |
          |def a = 1
          |""".stripMargin
    )
    val expectedDeps = Seq(
      dep"org1:name1:1.1",
      dep"org2::name2:2.2",
      dep"org3:::name3:3.3"
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      expect(
        sources.buildOptions.classPathOptions.extraDependencies.toSeq.map(_.value) == expectedDeps
      )
      expect(sources.paths.isEmpty)
      expect(sources.inMemory.length == 1)
      val path = os.rel / "something.scala"
      expect(sources.inMemory.map(_.generatedRelPath) == Seq(path))
    }
  }

  test("java props in using directives") {
    val testInputs = TestInputs(
      os.rel / "something.sc" ->
        """//> using javaProp foo1
          |//> using javaProp foo2=bar2
          |""".stripMargin
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow
      val javaOpts = sources.buildOptions.javaOptions.javaOpts.toSeq.sortBy(_.toString)

      val path = root / "something.sc"
      expect(
        javaOpts.head.value.value == "-Dfoo1",
        javaOpts.head.positions == Seq(Position.File(Right(path), (0, 19), (0, 23))),
        javaOpts(1).value.value == "-Dfoo2=bar2",
        javaOpts(1).positions == Seq(Position.File(Right(path), (1, 19), (1, 28)))
      )
    }
  }

  test("java -XX:* options in using directives") {
    val (opt1, opt2, opt3) = (
      "-XX:+UnlockExperimentalVMOptions",
      "-XX:+AlwaysPreTouch",
      "-XX:+UseParallelGC"
    )
    val scriptPath = os.rel / "something.sc"
    val testInputs = TestInputs(
      scriptPath ->
        s"""//> using javaOpt $opt1 $opt2 $opt3
           |""".stripMargin
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow
      val javaOpts = sources.buildOptions.javaOptions.javaOpts.toSeq.sortBy(_.toString)

      val scriptAbsolutePath = root / scriptPath
      val startPosX          = 0
      val startPosY1         = 18
      expect(
        javaOpts.head.value.value == opt1,
        javaOpts.head.positions == Seq(Position.File(
          Right(scriptAbsolutePath),
          (startPosX, startPosY1),
          (startPosX, startPosY1 + opt1.length)
        ))
      )
      val startPosY2 = startPosY1 + opt1.length + 1
      expect(
        javaOpts.drop(1).head.value.value == opt2,
        javaOpts.drop(1).head.positions == Seq(Position.File(
          Right(scriptAbsolutePath),
          (startPosX, startPosY2),
          (startPosX, startPosY2 + opt2.length)
        ))
      )
      val startPosY3 = startPosY2 + opt2.length + 1
      expect(
        javaOpts.drop(2).head.value.value == opt3,
        javaOpts.drop(2).head.positions == Seq(Position.File(
          Right(scriptAbsolutePath),
          (startPosX, startPosY3),
          (startPosX, startPosY3 + opt3.length)
        ))
      )
    }
  }

  test("js options in using directives") {
    val testInputs = TestInputs(
      os.rel / "something.sc" ->
        """//> using jsVersion 1.8.0
          |//> using jsMode mode
          |//> using jsNoOpt
          |//> using jsModuleKind commonjs
          |//> using jsCheckIr true
          |//> using jsEmitSourceMaps true
          |//> using jsDom true
          |//> using jsHeader "#!/usr/bin/env node\n"
          |//> using jsAllowBigIntsForLongs true
          |//> using jsAvoidClasses false
          |//> using jsAvoidLetsAndConsts false
          |//> using jsModuleSplitStyleStr smallestmodules
          |//> using jsEsVersionStr es2022
          |""".stripMargin
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      val jsOptions = sources.buildOptions.scalaJsOptions
      val jsConfig  = jsOptions.linkerConfig(TestLogger()).orThrow
      expect(
        jsOptions.version.contains("1.8.0"),
        jsOptions.mode.nameOpt.contains("mode"),
        jsOptions.moduleKindStr.contains("commonjs"),
        jsOptions.checkIr.contains(true),
        jsOptions.emitSourceMaps,
        jsOptions.dom.contains(true),
        jsOptions.noOpt.contains(true)
      )
      expect(
        jsConfig.moduleKind == ScalaJsLinkerConfig.ModuleKind.CommonJSModule,
        jsConfig.checkIR,
        jsConfig.sourceMap,
        jsConfig.jsHeader.contains("#!/usr/bin/env node\n"),
        jsConfig.esFeatures.allowBigIntsForLongs,
        !jsConfig.esFeatures.avoidClasses,
        !jsConfig.esFeatures.avoidLetsAndConsts,
        jsConfig.esFeatures.esVersion == "ES2022",
        jsConfig.moduleSplitStyle == ScalaJsLinkerConfig.ModuleSplitStyle.SmallestModules
      )
    }
  }

  test("wasmJspi using directive enables JSPI for Wasm output") {
    val testInputs = TestInputs(
      os.rel / "something.sc" ->
        """//> using wasm
          |//> using wasmJspi
          |//> using jsModuleKind es
          |""".stripMargin
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow

      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        )
          .orThrow

      val jsOptions = sources.buildOptions.scalaJsOptions
      val jsConfig  = jsOptions.linkerConfig(TestLogger()).orThrow
      expect(jsOptions.jsEmitWasm, jsOptions.jsWasmJspi)
      expect(jsConfig.linkerCliArgs.contains("--useJSPI"))
    }
  }

  test("js options in using directives failure - multiple values") {
    val testInputs = TestInputs(
      os.rel / "something.sc" ->
        """//> using jsVersion 1.8.0 2.3.4
          |""".stripMargin
    )
    testInputs.withInputs { (_, inputs) =>
      val crossSources =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        )
      crossSources match {
        case Left(_: UsingDirectiveValueNumError) =>
        case o                                    => fail("Exception expected", clues(o))
      }
    }
  }

  test("js options in using directives failure - not a boolean") {
    val testInputs = TestInputs(
      os.rel / "something.sc" ->
        """//> using jsDom fasle
          |""".stripMargin
    )
    testInputs.withInputs { (_, inputs) =>
      val crossSources =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        )
      crossSources match {
        case Left(_: UsingDirectiveWrongValueTypeError) =>
        case o                                          => fail("Exception expected", clues(o))
      }
    }
  }

  test("js options in using directives failure - unrecognized es version") {
    val testInputs = TestInputs(
      os.rel / "something.sc" ->
        """//> using jsEsVersionStr esnext
          |""".stripMargin
    )
    testInputs.withInputs { (_, inputs) =>
      val crossSources =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        )
      crossSources match {
        case Left(e: UnrecognizedJsEsVersionError) =>
          expect(e.message.contains("esnext"))
          expect(e.positions.nonEmpty)
        case o => fail("Exception expected", clues(o))
      }
    }
  }

  test("CrossSources.forInputs respects the order of inputs passed") {
    val inputArgs @ Seq(project, main, abc, message) =
      Seq("project.scala", "Main.scala", "Abc.scala", "Message.scala")
    val testInputs = TestInputs(
      os.rel / project ->
        """//> using dep com.lihaoyi::os-lib::0.8.1
          |//> using file Message.scala
          |""".stripMargin,
      os.rel / main ->
        """object Main extends App {
          |  println(Message(Abc.hello))
          |}
          |""".stripMargin,
      os.rel / abc ->
        """object Abc {
          |  val hello = "Hello"
          |}
          |""".stripMargin,
      os.rel / message ->
        """case class Message(value: String)
          |""".stripMargin
    )
    testInputs.withInputs { (_, inputs) =>
      val crossSourcesResult =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        )
      assert(crossSourcesResult.isRight)
      val CrossSources(onDiskSources, _, _, _, _, _) =
        crossSourcesResult.map(_._1)
          .getOrElse(sys.error("should not happen"))
      val onDiskPaths = onDiskSources.map(_.value._1.last)
      expect(onDiskPaths == inputArgs)
    }
  }

  test("scalaOrganization directive is parsed into build options") {
    val testInputs = TestInputs(
      os.rel / "something.scala" ->
        """//> using scalaOrganization ch.epfl.lara
          |object Something
          |""".stripMargin
    )
    testInputs.withInputs { (root, inputs) =>
      val (crossSources, _) =
        CrossSources.forInputs(
          inputs,
          preprocessors,
          TestLogger(),
          SuppressWarningOptions()
        ).orThrow
      val scopedSources = crossSources.scopedSources(BuildOptions()).orThrow
      val sources       =
        scopedSources.sources(
          Scope.Main,
          crossSources.sharedOptions(BuildOptions()),
          root,
          TestLogger()
        ).orThrow
      expect(sources.buildOptions.scalaOptions.scalaOrganization.contains("ch.epfl.lara"))
    }
  }

  private val multipleFilesWarningPrefix = "Using directives detected in multiple files"

  /** The diagnostics starting with `prefix` logged while collecting the sources of `inputs` */
  private def warningsWithPrefix(
    prefix: String,
    testInputs: TestInputs,
    suppressWarningOptions: SuppressWarningOptions
  ): Seq[Diagnostic] =
    testInputs.withInputs { (_, inputs) =>
      val logger = RecordingLogger()
      CrossSources.forInputs(inputs, preprocessors, logger, suppressWarningOptions).orThrow
      logger.recordedDiagnostics.filter(_.message.startsWith(prefix))
    }

  private def multipleFilesWarnings(
    testInputs: TestInputs,
    suppressWarningOptions: SuppressWarningOptions = SuppressWarningOptions()
  ): Seq[Diagnostic] =
    warningsWithPrefix(multipleFilesWarningPrefix, testInputs, suppressWarningOptions)

  test("no warning about directives in multiple files with one file with directives per scope") {
    val testInputs = TestInputs(
      os.rel / "Bar.scala"      -> "//> using dep com.lihaoyi::os-lib:0.11.4\nobject Bar",
      os.rel / "Foo.scala"      -> "case class Foo(value: String)",
      os.rel / "Foo.test.scala" -> "//> using dep org.scalameta::munit:1.1.1\nclass FooTest"
    )
    expect(multipleFilesWarnings(testInputs).isEmpty)
  }

  test(
    "warning about directives in multiple files of the same scope lists all files with directives"
  ) {
    val barDirective = "//> using dep com.lihaoyi::os-lib:0.11.4"
    val fooDirective = "//> using dep com.lihaoyi::pprint:0.9.6"
    val testInputs   = TestInputs(
      os.rel / "Bar.scala"      -> s"$barDirective\nobject Bar",
      os.rel / "Foo.scala"      -> s"$fooDirective\ncase class Foo(value: String)",
      os.rel / "Foo.test.scala" -> "//> using dep org.scalameta::munit:1.1.1\nclass FooTest"
    )
    val warnings = multipleFilesWarnings(testInputs)
    expect(warnings.length == 1)
    val positions = warnings.head.positions.collect { case f: Position.File => f }
    // once any scope has more than one file with directives, files from all scopes are listed
    expect(
      positions.map(_.path.toOption.get.last).sorted ==
        Seq("Bar.scala", "Foo.scala", "Foo.test.scala")
    )
  }

  test("no warning about directives in multiple files for the project file") {
    val testInputs = TestInputs(
      os.rel / "project.scala" -> "//> using scala 3.3.0",
      os.rel / "Foo.scala"     -> "//> using dep com.lihaoyi::pprint:0.9.6\nobject Foo"
    )
    val warnings = multipleFilesWarnings(testInputs)
    expect(warnings.length == 1)
    val reported = warnings.head.positions.collect { case f: Position.File =>
      f.path.toOption.get.last
    }
    expect(reported == Seq("Foo.scala"))
  }

  test("target directives alone in each scope don't trigger the multiple files warning") {
    val testInputs = TestInputs(
      os.rel / "Bar.scala"      -> "//> using target.platform jvm\nobject Bar",
      os.rel / "Foo.test.scala" -> "//> using target.scala.>= 2.13\nclass Foo"
    )
    expect(multipleFilesWarnings(testInputs).isEmpty)
  }

  test("the warning about directives in multiple files can be suppressed") {
    val testInputs = TestInputs(
      os.rel / "Bar.scala" -> "//> using dep com.lihaoyi::os-lib:0.11.4\nobject Bar",
      os.rel / "Foo.scala" -> "//> using dep com.lihaoyi::pprint:0.9.6\nobject Foo"
    )
    expect(multipleFilesWarnings(testInputs).nonEmpty)
    expect(multipleFilesWarnings(
      testInputs,
      SuppressWarningOptions(suppressDirectivesInMultipleFilesWarning = Some(true))
    ).isEmpty)
  }

  private val toolkitLatestWarningPrefix = "Using 'latest' for toolkit is deprecated"

  for (
    (toolkitValue, expectedReplacement) <- Seq(
      "latest"               -> "toolkit default",
      "typelevel:latest"     -> "toolkit typelevel:default",
      "org.typelevel:latest" -> "toolkit typelevel:default"
    )
  )
    test(s"using toolkit $toolkitValue is reported as deprecated once, with a fix") {
      val testInputs = TestInputs(
        os.rel / "Main.scala" -> s"//> using toolkit $toolkitValue\nobject Main"
      )
      val warnings =
        warningsWithPrefix(toolkitLatestWarningPrefix, testInputs, SuppressWarningOptions())
      expect(warnings.length == 1)
      val textEdits = warnings.head.textEdit.toSeq
      expect(textEdits.map(_.newText) == Seq(expectedReplacement))
      expect(warnings.head.positions.collect { case f: Position.File =>
        f.path.toOption.get.last
      } == Seq("Main.scala"))
    }

  test("the deprecation warning about using toolkit latest can be suppressed") {
    val testInputs = TestInputs(os.rel / "Main.scala" -> "//> using toolkit latest\nobject Main")
    val warnings   = warningsWithPrefix(
      toolkitLatestWarningPrefix,
      testInputs,
      SuppressWarningOptions(suppressDeprecatedFeatureWarning = Some(true))
    )
    expect(warnings.isEmpty)
  }

  for (
    (directive, expectedMessage) <- Seq(
      "optionsdeprecation"                   -> "Unrecognized directive: optionsdeprecation",
      "unrecognised.directive value1 value2" ->
        "Unrecognized directive: unrecognised.directive with values: value1, value2"
    )
  )
    test(s"unrecognized directive error, with the position of its key: $directive") {
      val testInputs = TestInputs(os.rel / "Main.scala" -> s"//> using $directive\n")
      testInputs.withInputs { (_, inputs) =>
        val result =
          CrossSources.forInputs(inputs, preprocessors, TestLogger(), SuppressWarningOptions())
        result match
          case Left(error) =>
            expect(error.message == expectedMessage)
            val key       = directive.takeWhile(_ != ' ')
            val positions = error.positions.collect { case f: Position.File => f }
            expect(positions.map(_.path.toOption.get.last) == Seq("Main.scala"))
            expect(positions.map(_.startPos) == Seq((0, 10)))
            expect(positions.map(_.endPos) == Seq((0, 10 + key.length)))
          case Right(_) => fail("expected an unrecognized directive error")
      }
    }
}
