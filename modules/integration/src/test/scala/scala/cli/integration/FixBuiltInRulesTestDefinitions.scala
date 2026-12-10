package scala.cli.integration

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.integration.TestUtil.stableStdoutOf

trait FixBuiltInRulesTestDefinitions { this: FixTestDefinitions =>
  defaultScalaVersionOnlyTest("built-in rules with --check") {
    val mainFileName    = "Main.scala"
    val mainFileContent =
      s"""//> using objectWrapper
         |//> using dep com.lihaoyi::os-lib:0.9.1
         |
         |object Main extends App {
         |  println(os.pwd)
         |}
         |""".stripMargin
    val inputs = TestInputs(
      os.rel / mainFileName    -> mainFileContent,
      os.rel / projectFileName ->
        s"""//> using deps com.lihaoyi::pprint:0.6.6
           |""".stripMargin
    )

    inputs.fromRoot { root =>
      def fix(check: Boolean) = os.proc(
        TestUtil.cli,
        "--power",
        "fix",
        ".",
        extraOptions,
        enableRulesOptions(enableScalafix = false),
        if check then Seq("--check") else Nil
      ).call(cwd = root, mergeErrIntoOut = true, check = false)

      val checkOutput = fix(check = true)
      expect(checkOutput.exitCode != 0)
      assertNoDiff(
        filterDebugOutputs(TestUtil.stableStdout(checkOutput)),
        s"""Running built-in rules...
           |Unifying `deps`, `dep` into `dep`
           |--- $projectFileName
           |+++ <expected fix>
           |@@ -1,1 +1,3 @@
           |-//> using deps com.lihaoyi::pprint:0.6.6
           |+// Main
           |+//> using objectWrapper
           |+//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6
           |--- $mainFileName
           |+++ <expected fix>
           |@@ -1,6 +1,3 @@
           |-//> using objectWrapper
           |-//> using dep com.lihaoyi::os-lib:0.9.1
           |-
           | object Main extends App {
           |   println(os.pwd)
           | }
           |built-in rules failed.""".stripMargin
      )

      assertNoDiff(os.read(root / mainFileName), mainFileContent)

      expect(fix(check = false).exitCode == 0)

      val checkAfterFixOutput = fix(check = true)
      expect(checkAfterFixOutput.exitCode == 0)
      assertNoDiff(
        filterDebugOutputs(TestUtil.stableStdout(checkAfterFixOutput)),
        """Running built-in rules...
          |Built-in rules completed.""".stripMargin
      )
    }
  }

  defaultScalaVersionOnlyTest("built-in rules remove comma separators from directives") {
    val mainFileName = "Main.scala"
    val inputs       = TestInputs(
      os.rel / mainFileName ->
        s"""//> using dep com.lihaoyi::os-lib:0.9.1, com.lihaoyi::pprint:0.6.6
           |//> using options -Werror, -Wunused:imports,privates
           |
           |object Main extends App {
           |  println(os.pwd)
           |}
           |""".stripMargin
    )

    inputs.fromRoot { root =>
      def fix(check: Boolean) = os.proc(
        TestUtil.cli,
        "--power",
        "fix",
        ".",
        extraOptions,
        enableRulesOptions(enableScalafix = false),
        if check then Seq("--check") else Nil
      ).call(cwd = root, mergeErrIntoOut = true, check = false)

      expect(fix(check = true).exitCode != 0)
      expect(fix(check = false).exitCode == 0)
      assertNoDiff(
        os.read(root / mainFileName),
        s"""//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6
           |//> using options -Werror -Wunused:imports,privates
           |
           |object Main extends App {
           |  println(os.pwd)
           |}
           |""".stripMargin
      )
      expect(fix(check = true).exitCode == 0)
    }
  }

  defaultScalaVersionOnlyTest("built-in rules can be disabled separately") {
    val mainFileContent =
      """//> using dep com.lihaoyi::os-lib:0.9.1, com.lihaoyi::pprint:0.6.6
        |
        |object Main extends App
        |""".stripMargin
    val otherFileContent =
      """//> using options -Werror, -deprecation
        |
        |object Other
        |""".stripMargin
    val inputs = TestInputs(
      os.rel / "Main.scala"  -> mainFileContent,
      os.rel / "Other.scala" -> otherFileContent
    )

    inputs.fromRoot { root =>
      def fix(ruleOptions: String*) = os.proc(
        TestUtil.cli,
        "--power",
        "fix",
        ".",
        extraOptions,
        enableRulesOptions(enableScalafix = false),
        ruleOptions
      ).call(cwd = root, mergeErrIntoOut = true)

      val allDisabledOutput = fix("--remove-commas=false", "--migrate-directives=false")
      expect(allDisabledOutput.out.text().contains("No rules were enabled"))
      assertNoDiff(os.read(root / "Main.scala"), mainFileContent)
      assertNoDiff(os.read(root / "Other.scala"), otherFileContent)

      fix("--migrate-directives=false")
      expect(!os.exists(root / projectFileName))
      assertNoDiff(
        os.read(root / "Main.scala"),
        """//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6
          |
          |object Main extends App
          |""".stripMargin
      )
      assertNoDiff(
        os.read(root / "Other.scala"),
        """//> using options -Werror -deprecation
          |
          |object Other
          |""".stripMargin
      )
    }
  }

  defaultScalaVersionOnlyTest("comma separators are not removed from excluded sources") {
    val excludedFileContent =
      """//> using options -Werror, -deprecation
        |
        |object Generated
        |""".stripMargin
    val inputs = TestInputs(
      os.rel / projectFileName -> "//> using exclude generated",
      os.rel / "Main.scala"    ->
        """//> using options -Werror, -deprecation
          |
          |object Main extends App
          |""".stripMargin,
      os.rel / "generated" / "Generated.scala" -> excludedFileContent
    )

    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "fix",
        ".",
        extraOptions,
        enableRulesOptions(enableScalafix = false),
        "--migrate-directives=false"
      ).call(cwd = root, mergeErrIntoOut = true)

      assertNoDiff(os.read(root / "generated" / "Generated.scala"), excludedFileContent)
      assertNoDiff(
        os.read(root / "Main.scala"),
        """//> using options -Werror -deprecation
          |
          |object Main extends App
          |""".stripMargin
      )
    }
  }

  defaultScalaVersionOnlyTest("comma separators are removed from sources for inactive targets") {
    val inputs = TestInputs(
      os.rel / "Main.scala" -> "object Main extends App",
      os.rel / "Js.scala"   ->
        """//> using target.platform js
          |//> using options -Werror, -deprecation
          |
          |object Js
          |""".stripMargin
    )

    inputs.fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "fix",
        ".",
        extraOptions,
        enableRulesOptions(enableScalafix = false),
        "--migrate-directives=false"
      ).call(cwd = root, mergeErrIntoOut = true)

      assertNoDiff(
        os.read(root / "Js.scala"),
        """//> using target.platform js
          |//> using options -Werror -deprecation
          |
          |object Js
          |""".stripMargin
      )
    }
  }

  test("basic built-in rules") {
    val mainFileName = "Main.scala"
    val inputs       = TestInputs(
      os.rel / mainFileName ->
        s"""//> using objectWrapper
           |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::upickle:3.1.2
           |
           |package com.foo.main
           |
           |object Main extends App {
           |  println(os.pwd)
           |}
           |""".stripMargin,
      os.rel / projectFileName ->
        s"""//> using deps com.lihaoyi::pprint:0.6.6
           |""".stripMargin
    )

    inputs.fromRoot { root =>

      val fixOutput = stableStdoutOf(
        TestUtil.cli,
        "--power",
        "fix",
        ".",
        "-v",
        "-v",
        extraOptions,
        enableRulesOptions(enableScalafix = false)
      )(cwd = root, mergeErrIntoOut = true)

      assertNoDiff(
        filterDebugOutputs(fixOutput),
        """Running built-in rules...
          |Extracting directives from Main.scala
          |Extracting directives from project.scala
          |Unifying `deps`, `dep` into `dep`
          |Writing project.scala
          |Removing directives from Main.scala
          |Built-in rules completed.""".stripMargin
      )

      val projectFileContents = os.read(root / projectFileName)
      val mainFileContents    = os.read(root / mainFileName)

      assertNoDiff(
        projectFileContents,
        """// Main
          |//> using objectWrapper
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6 com.lihaoyi::upickle:3.1.2
          |""".stripMargin
      )

      assertNoDiff(
        mainFileContents,
        """package com.foo.main
          |
          |object Main extends App {
          |  println(os.pwd)
          |}
          |""".stripMargin
      )

      val runProc = os.proc(TestUtil.cli, "--power", "compile", ".", extraOptions)
        .call(cwd = root, stderr = os.Pipe)

      expect(!runProc.err.trim().contains("Using directives detected in multiple files"))
    }
  }

  test("built-in rules for script with shebang") {
    val mainFileName = "main.sc"
    val inputs       = TestInputs(
      os.rel / mainFileName ->
        s"""#!/usr/bin/env -S scala-cli shebang
           |
           |//> using objectWrapper
           |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::upickle:3.1.2
           |
           |println(os.pwd)
           |""".stripMargin,
      os.rel / projectFileName ->
        s"""//> using deps com.lihaoyi::pprint:0.6.6
           |""".stripMargin
    )

    inputs.fromRoot { root =>

      val fixOutput =
        stableStdoutOf(
          TestUtil.cli,
          "--power",
          "fix",
          ".",
          "-v",
          "-v",
          extraOptions,
          enableRulesOptions(enableScalafix = false)
        )(cwd = root, mergeErrIntoOut = true)

      assertNoDiff(
        filterDebugOutputs(fixOutput),
        """Running built-in rules...
          |Extracting directives from project.scala
          |Extracting directives from main.sc
          |Unifying `deps`, `dep` into `dep`
          |Writing project.scala
          |Removing directives from main.sc
          |Built-in rules completed.""".stripMargin
      )

      val projectFileContents = os.read(root / projectFileName)
      val mainFileContents    = os.read(root / mainFileName)

      assertNoDiff(
        projectFileContents,
        """// Main
          |//> using objectWrapper
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6 com.lihaoyi::upickle:3.1.2
          |""".stripMargin
      )

      assertNoDiff(
        mainFileContents,
        """#!/usr/bin/env -S scala-cli shebang
          |
          |println(os.pwd)
          |""".stripMargin
      )

      val runProc = os.proc(TestUtil.cli, "--power", "compile", ".", extraOptions)
        .call(cwd = root, stderr = os.Pipe)

      expect(!runProc.err.trim().contains("Using directives detected in multiple files"))
    }
  }

  test("built-in rules with test scope") {
    val mainSubPath = os.rel / "src" / "Main.scala"
    val testSubPath = os.rel / "test" / "MyTests.scala"
    val inputs      = TestInputs(
      mainSubPath ->
        s"""//> using objectWrapper
           |//> using dep com.lihaoyi::os-lib:0.9.1
           |
           |//> using test.dep org.typelevel::cats-core:2.9.0
           |
           |package com.foo.main
           |
           |object Main extends App {
           |  println(os.pwd)
           |}
           |""".stripMargin,
      testSubPath ->
        s"""//> using options -Xasync -Xfatal-warnings
           |//> using dep org.scalameta::munit::0.7.29
           |
           |package com.foo.test.bar
           |
           |class MyTests extends munit.FunSuite {
           |  test("bar") {
           |    assert(2 + 2 == 4)
           |    println("Hello from " + "tests")
           |  }
           |}
           |""".stripMargin,
      os.rel / projectFileName ->
        s"""//> using deps com.lihaoyi::pprint:0.6.6
           |""".stripMargin
    )

    inputs.fromRoot { root =>

      val fixOutput =
        stableStdoutOf(
          TestUtil.cli,
          "--power",
          "fix",
          ".",
          "-v",
          "-v",
          extraOptions,
          enableRulesOptions(enableScalafix = false)
        )(cwd = root, mergeErrIntoOut = true)

      assertNoDiff(
        filterDebugOutputs(fixOutput),
        """Running built-in rules...
          |Extracting directives from project.scala
          |Extracting directives from src/Main.scala
          |Extracting directives from test/MyTests.scala
          |Unifying `deps`, `dep` into `dep`
          |Writing project.scala
          |Removing directives from src/Main.scala
          |Removing directives from test/MyTests.scala
          |Built-in rules completed.""".stripMargin
      )

      val projectFileContents = os.read(root / projectFileName)
      val mainFileContents    = os.read(root / mainSubPath)
      val testFileContents    = os.read(root / testSubPath)

      assertNoDiff(
        projectFileContents,
        """// Main
          |//> using objectWrapper
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6
          |
          |// Test
          |//> using test.options -Xasync -Xfatal-warnings
          |//> using test.dep org.scalameta::munit::0.7.29 org.typelevel::cats-core:2.9.0
          |""".stripMargin
      )

      assertNoDiff(
        mainFileContents,
        """package com.foo.main
          |
          |object Main extends App {
          |  println(os.pwd)
          |}
          |""".stripMargin
      )

      assertNoDiff(
        testFileContents,
        """package com.foo.test.bar
          |
          |class MyTests extends munit.FunSuite {
          |  test("bar") {
          |    assert(2 + 2 == 4)
          |    println("Hello from " + "tests")
          |  }
          |}
          |""".stripMargin
      )

      val runProc = os.proc(TestUtil.cli, "--power", "compile", ".", extraOptions)
        .call(cwd = root, stderr = os.Pipe)

      expect(!runProc.err.trim().contains("Using directives detected in multiple files"))
    }
  }

  defaultScalaVersionOnlyTest("built-in rules with complex inputs") {
    val mainSubPath = os.rel / "src" / "Main.scala"
    val testSubPath = os.rel / "test" / "MyTests.scala"

    val withUsedTargetSubPath  = os.rel / "src" / "UsedTarget.scala"
    val withUsedTargetContents =
      s"""//> using target.scala 3.3.0
         |//> using dep com.lihaoyi::upickle:3.1.2
         |case class UsedTarget(x: Int)
         |""".stripMargin
    val withUnusedTargetSubPath  = os.rel / "src" / "UnusedTarget.scala"
    val withUnusedTargetContents =
      s"""//> using target.scala 2.13
         |//> using dep com.lihaoyi::upickle:3.1.2
         |case class UnusedTarget(x: Int)
         |""".stripMargin

    val includedInputs = TestInputs(
      os.rel / "Included.scala" ->
        """//> using options -Werror
          |
          |case class Included(x: Int)
          |""".stripMargin
    )

    includedInputs.fromRoot { includeRoot =>
      val includePath = (includeRoot / "Included.scala").toString.replace("\\", "\\\\")

      val inputs = TestInputs(
        mainSubPath ->
          s"""//> using platforms jvm
             |//> using scala 3.3.0
             |//> using jvm 17
             |//> using objectWrapper
             |//> using dep com.lihaoyi::os-lib:0.9.1
             |//> using file $includePath
             |
             |//> using test.dep org.typelevel::cats-core:2.9.0
             |
             |package com.foo.main
             |
             |object Main extends App {
             |  println(os.pwd)
             |}
             |""".stripMargin,
        withUsedTargetSubPath   -> withUsedTargetContents,
        withUnusedTargetSubPath -> withUnusedTargetContents,
        testSubPath             ->
          s"""//> using options -Xasync -Xfatal-warnings
             |//> using dep org.scalameta::munit::0.7.29
             |//> using scala 3.2.2
             |
             |package com.foo.test.bar
             |
             |class MyTests extends munit.FunSuite {
             |  test("bar") {
             |    assert(2 + 2 == 4)
             |    println("Hello from " + "tests")
             |  }
             |}
             |""".stripMargin,
        os.rel / projectFileName ->
          s"""//> using deps com.lihaoyi::pprint:0.6.6
             |
             |//> using publish.ci.password env:PUBLISH_PASSWORD
             |//> using publish.ci.secretKey env:PUBLISH_SECRET_KEY
             |//> using publish.ci.secretKeyPassword env:PUBLISH_SECRET_KEY_PASSWORD
             |//> using publish.ci.user env:PUBLISH_USER
             |""".stripMargin
      )

      inputs.fromRoot { root =>
        val res = os.proc(
          TestUtil.cli,
          "--power",
          "fix",
          ".",
          "--script-snippet",
          "//> using toolkit default",
          "-v",
          "-v",
          extraOptions,
          enableRulesOptions(enableScalafix = false)
        ).call(cwd = root, stderr = os.Pipe)

        assertNoDiff(
          filterDebugOutputs(res.err.trim()),
          s"""Running built-in rules...
             |Extracting directives from project.scala
             |Extracting directives from src/Main.scala
             |Extracting directives from src/UsedTarget.scala
             |Extracting directives from ${includeRoot / "Included.scala"}
             |Extracting directives from snippet
             |Extracting directives from test/MyTests.scala
             |Unifying `deps`, `dep` into `dep`
             |Writing project.scala
             |Removing directives from src/Main.scala
             |Removing directives from test/MyTests.scala
             |  Keeping:
             |    //> using scala 3.2.2
             |Built-in rules completed.""".stripMargin
        )

        val projectFileContents          = os.read(root / projectFileName)
        val mainFileContents             = os.read(root / mainSubPath)
        val testFileContents             = os.read(root / testSubPath)
        val withUsedTargetContentsRead   = os.read(root / withUsedTargetSubPath)
        val withUnusedTargetContentsRead = os.read(root / withUnusedTargetSubPath)

        assertNoDiff(
          projectFileContents,
          s"""// Main
             |//> using scala 3.3.0
             |//> using platforms jvm
             |//> using jvm 17
             |//> using options -Werror
             |//> using file $includePath
             |//> using objectWrapper
             |//> using toolkit default
             |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6
             |
             |//> using publish.ci.password env:PUBLISH_PASSWORD
             |//> using publish.ci.secretKey env:PUBLISH_SECRET_KEY
             |//> using publish.ci.secretKeyPassword env:PUBLISH_SECRET_KEY_PASSWORD
             |//> using publish.ci.user env:PUBLISH_USER
             |
             |// Test
             |//> using test.options -Xasync -Xfatal-warnings
             |//> using test.dep org.scalameta::munit::0.7.29 org.typelevel::cats-core:2.9.0
             |""".stripMargin
        )

        assertNoDiff(
          mainFileContents,
          """package com.foo.main
            |
            |object Main extends App {
            |  println(os.pwd)
            |}
            |""".stripMargin
        )

        // Directives with no 'test.' equivalent are retained
        assertNoDiff(
          testFileContents,
          """//> using scala 3.2.2
            |
            |package com.foo.test.bar
            |
            |class MyTests extends munit.FunSuite {
            |  test("bar") {
            |    assert(2 + 2 == 4)
            |    println("Hello from " + "tests")
            |  }
            |}
            |""".stripMargin
        )

        assertNoDiff(withUsedTargetContents, withUsedTargetContentsRead)
        assertNoDiff(withUnusedTargetContents, withUnusedTargetContentsRead)
      }

      assertNoDiff(
        os.read(includeRoot / "Included.scala"),
        """//> using options -Werror
          |
          |case class Included(x: Int)
          |""".stripMargin
      )
    }
  }

  test("using directives with boolean values are handled correctly") {
    val expectedMessage    = "Hello, world!"
    def maybeScalapyPrefix =
      if (actualScalaVersion.startsWith("2.13.")) ""
      else "import me.shadaj.scalapy.py" + System.lineSeparator()
    TestInputs(
      os.rel / "Messages.scala" ->
        s"""object Messages {
           |  def hello: String = "$expectedMessage"
           |}
           |""".stripMargin,
      os.rel / "Main.scala" ->
        s"""//> using python true
           |$maybeScalapyPrefix
           |object Main extends App {
           |  py.Dynamic.global.print(Messages.hello, flush = true)
           |}
           |""".stripMargin
    ).fromRoot { root =>
      os.proc(TestUtil.cli, "--power", "fix", ".", "--enable-scalafix=false", extraOptions)
        .call(cwd = root, stderr = os.Pipe)
      val r = stableStdoutOf(TestUtil.cli, "--power", "run", ".", extraOptions)(
        cwd = root,
        stderr = os.Pipe
      )
      expect(r == expectedMessage)
    }
  }

  {
    val directive = "//> using dep com.lihaoyi::os-lib:0.11.3"
    for {
      (inputFileName, code) <- Seq(
        "raw.scala" -> s"""$directive
                          |object Main extends App {
                          |  println(os.pwd)
                          |}
                          |""".stripMargin,
        "script.sc" -> s"""$directive
                          |println(os.pwd)
                          |""".stripMargin
      )
      testInputs = TestInputs(os.rel / inputFileName -> code)
    }
      test(
        s"dont extract directives into project.scala for a single-file project: $inputFileName"
      ) {
        testInputs.fromRoot { root =>
          val fixResult =
            os.proc(TestUtil.cli, "--power", "fix", ".", "--enable-scalafix=false", extraOptions)
              .call(cwd = root, stderr = os.Pipe)
          expect(fixResult.err.trim().contains(
            "No need to migrate directives for a single source file project"
          ))
          expect(!os.exists(root / projectFileName))
          expect(os.read(root / inputFileName) == code)
          val runResult = stableStdoutOf(TestUtil.cli, "run", ".", extraOptions)(
            cwd = root,
            stderr = os.Pipe
          )
          expect(os.Path(runResult) == root)
        }
      }
  }

  test("all test directives get extracted into project.scala") {
    val osLibDep               = "com.lihaoyi::os-lib:0.11.5"
    val munitDep               = "org.scalameta::munit:1.1.1"
    val pprintDep              = "com.lihaoyi::pprint:0.9.3"
    val osLibDepDirective      = s"//> using dependency $osLibDep"
    val osLibTestDepDirective  = s"//> using test.dependency $osLibDep"
    val munitTestDepDirective  = s"//> using test.dependency $munitDep"
    val pprintTestDepDirective = s"//> using test.dependency $pprintDep"
    val mainFilePath           = os.rel / "Main.scala"
    val testFilePath           = os.rel / "MyTests.test.scala"
    TestInputs(
      mainFilePath -> s"""$munitTestDepDirective
                         |object Main extends App {
                         |  def hello: String = "Hello, world!"
                         |  println(hello)
                         |}
                         |""".stripMargin,
      testFilePath -> s"""$osLibDepDirective
                         |$pprintTestDepDirective
                         |import munit.FunSuite
                         |
                         |class MyTests extends FunSuite {
                         |  test("hello") {
                         |    pprint.pprintln(os.pwd)
                         |    assert(Main.hello == "Hello, world!")
                         |  }
                         |}
                         |""".stripMargin
    ).fromRoot { root =>
      os.proc(
        TestUtil.cli,
        "--power",
        "fix",
        ".",
        "--enable-scalafix=false",
        extraOptions
      ).call(cwd = root)
      val expectedProjectFileContents =
        s"""// Test
           |$osLibTestDepDirective
           |$pprintTestDepDirective
           |$munitTestDepDirective""".stripMargin
      val projectFileContents = os.read(root / projectFileName)
      assertNoDiff(projectFileContents, expectedProjectFileContents)
      val mainFileContents = os.read(root / mainFilePath)
      expect(!mainFileContents.contains("//> using"))
      val testFileContents = os.read(root / testFilePath)
      expect(!testFileContents.contains("//> using"))
      os.proc(TestUtil.cli, "test", ".", extraOptions).call(cwd = root)
    }
  }
}
