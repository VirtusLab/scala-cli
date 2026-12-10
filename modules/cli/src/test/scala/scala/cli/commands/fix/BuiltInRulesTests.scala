package scala.cli.commands.fix

import scala.build.Logger
import scala.build.input.ScalaCliInvokeData
import scala.build.options.BuildOptions
import scala.build.tests.{RecordingLogger, TestInputs, TestLogger}

class BuiltInRulesTests extends munit.FunSuite {

  private def fix(inputs: TestInputs, logger: Logger = TestLogger())(
    f: (os.Path, Boolean => Boolean) => Unit
  ): Unit =
    inputs.withCustomInputs(viaDirectory = true, forcedWorkspaceOpt = None) { (root, in) =>
      def runRules(check: Boolean): Boolean =
        BuiltInRules.runRules(
          inputs = in,
          buildOptions = BuildOptions(),
          check = check,
          removeCommas = false,
          migrateDirectives = true,
          logger = logger
        )(using ScalaCliInvokeData.dummy)

      runRules(check = false)
      f(root, runRules)
    }

  test("directive key aliases are retained") {
    val inputs = TestInputs(
      os.rel / "Main.scala" ->
        """//> using dep com.lihaoyi::os-lib:0.9.1
          |
          |object Main extends App { println(os.pwd) }
          |""".stripMargin,
      os.rel / "Other.scala" ->
        """//> using dep com.lihaoyi::pprint:0.6.6
          |
          |object Other
          |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        """// Main
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6
          |""".stripMargin
      )
    }
  }

  test("aliases of test directives are retained") {
    val inputs = TestInputs(
      os.rel / "Main.scala" ->
        """//> using deps com.lihaoyi::os-lib:0.9.1
          |
          |object Main extends App { println(os.pwd) }
          |""".stripMargin,
      os.rel / "Tests.test.scala" ->
        """//> using test.deps org.scalameta::munit:0.7.29
          |
          |class Tests extends munit.FunSuite
          |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        """// Main
          |//> using deps com.lihaoyi::os-lib:0.9.1
          |
          |// Test
          |//> using test.deps org.scalameta::munit:0.7.29
          |""".stripMargin
      )
    }
  }

  test("mixed aliases of a key are unified to the preferred spelling") {
    val inputs = TestInputs(
      os.rel / "Main.scala" ->
        """//> using dependency com.lihaoyi::os-lib:0.9.1
          |
          |object Main extends App { println(os.pwd) }
          |""".stripMargin,
      os.rel / "Other.scala" ->
        """//> using deps com.lihaoyi::pprint:0.6.6
          |
          |object Other
          |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        """// Main
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6
          |""".stripMargin
      )
    }
  }

  test("test scoped aliases carrying no 'test.' prefix are normalized") {
    val inputs = TestInputs(
      os.rel / "Main.scala" ->
        """//> using testDependency com.lihaoyi::os-lib:0.9.1
          |
          |object Main extends App { println(os.pwd) }
          |""".stripMargin,
      os.rel / "Tests.test.scala" ->
        """//> using testDependency org.scalameta::munit:0.7.29
          |
          |class Tests extends munit.FunSuite
          |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        """// Test
          |//> using test.dep com.lihaoyi::os-lib:0.9.1 org.scalameta::munit:0.7.29
          |""".stripMargin
      )
      assertNoDiff(os.read(root / "Tests.test.scala"), "class Tests extends munit.FunSuite\n")
    }
  }

  test("legacy aliases with no 'test.' counterpart fall back to the preferred spelling") {
    val inputs = TestInputs(
      os.rel / "Main.scala" ->
        """//> using lib com.lihaoyi::pprint:0.6.6
          |
          |object Main extends App { println(os.pwd) }
          |""".stripMargin,
      os.rel / "Tests.test.scala" ->
        """//> using lib com.lihaoyi::os-lib:0.9.1
          |
          |class Tests extends munit.FunSuite
          |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        """// Main
          |//> using dep com.lihaoyi::pprint:0.6.6
          |
          |// Test
          |//> using test.dep com.lihaoyi::os-lib:0.9.1
          |""".stripMargin
      )
      assertNoDiff(os.read(root / "Tests.test.scala"), "class Tests extends munit.FunSuite\n")
    }
  }

  test("sources that are only read don't sway the pick, so that fix stays idempotent") {
    val externalSource = os.temp.dir(prefix = "scala-cli-tests-external-") / "External.scala"
    os.write(
      externalSource,
      """//> using dependency a:b:1
        |//> using dependency c:d:1
        |//> using option -Werror
        |
        |object External
        |""".stripMargin
    )
    val inputs = TestInputs(
      os.rel / "Main.scala" ->
        s"""//> using dep e:f:1
           |//> using file $externalSource
           |
           |object Main
           |""".stripMargin,
      os.rel / "Other.scala" ->
        """//> using dep g:h:1
          |
          |object Other
          |""".stripMargin
    )
    fix(inputs) { (root, runRules) =>
      val expectedContents =
        s"""// Main
           |//> using options -Werror
           |//> using file $externalSource
           |//> using dep a:b:1 c:d:1 e:f:1 g:h:1
           |""".stripMargin
      assertNoDiff(os.read(root / "project.scala"), expectedContents)

      assert(!runRules(true), "a second run would still change something")
      runRules(false)
      assertNoDiff(os.read(root / "project.scala"), expectedContents)
    }
  }

  test("directives are moved into project.scala, keeping the package clause and the code") {
    val inputs = TestInputs(
      os.rel / "Main.scala" ->
        """//> using objectWrapper
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::upickle:3.1.2
          |
          |package com.foo.main
          |
          |object Main extends App {
          |  println(os.pwd)
          |}
          |""".stripMargin,
      os.rel / "project.scala" ->
        """//> using deps com.lihaoyi::pprint:0.6.6
          |""".stripMargin
    )
    val logger = RecordingLogger()
    fix(inputs, logger) { (root, runRules) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        """// Main
          |//> using objectWrapper
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6 com.lihaoyi::upickle:3.1.2
          |""".stripMargin
      )
      assertNoDiff(
        os.read(root / "Main.scala"),
        """package com.foo.main
          |
          |object Main extends App {
          |  println(os.pwd)
          |}
          |""".stripMargin
      )
      assert(logger.messages.contains("Unifying `deps`, `dep` into `dep`"))
      assert(!runRules(true), "a second run should have nothing left to fix")
    }
  }

  test("directives are moved out of a script, keeping its shebang") {
    val inputs = TestInputs(
      os.rel / "main.sc" ->
        """#!/usr/bin/env -S scala-cli shebang
          |
          |//> using objectWrapper
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::upickle:3.1.2
          |
          |println(os.pwd)
          |""".stripMargin,
      os.rel / "project.scala" ->
        """//> using deps com.lihaoyi::pprint:0.6.6
          |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        """// Main
          |//> using objectWrapper
          |//> using dep com.lihaoyi::os-lib:0.9.1 com.lihaoyi::pprint:0.6.6 com.lihaoyi::upickle:3.1.2
          |""".stripMargin
      )
      assertNoDiff(
        os.read(root / "main.sc"),
        """#!/usr/bin/env -S scala-cli shebang
          |
          |println(os.pwd)
          |""".stripMargin
      )
    }
  }

  test("directives of files in the test directory are moved under their test. keys") {
    val mainPath = os.rel / "src" / "Main.scala"
    val testPath = os.rel / "test" / "MyTests.scala"
    val inputs   = TestInputs(
      mainPath ->
        """//> using objectWrapper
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
      testPath ->
        """//> using options -Xasync -Xfatal-warnings
          |//> using dep org.scalameta::munit::0.7.29
          |
          |package com.foo.test.bar
          |
          |class MyTests extends munit.FunSuite
          |""".stripMargin,
      os.rel / "project.scala" ->
        """//> using deps com.lihaoyi::pprint:0.6.6
          |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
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
        os.read(root / mainPath),
        """package com.foo.main
          |
          |object Main extends App {
          |  println(os.pwd)
          |}
          |""".stripMargin
      )
      assertNoDiff(
        os.read(root / testPath),
        """package com.foo.test.bar
          |
          |class MyTests extends munit.FunSuite
          |""".stripMargin
      )
    }
  }

  test("test directives from main scope files and directives from test files all go under Test") {
    val osLibDep  = "com.lihaoyi::os-lib:0.11.5"
    val munitDep  = "org.scalameta::munit:1.1.1"
    val pprintDep = "com.lihaoyi::pprint:0.9.3"
    val inputs    = TestInputs(
      os.rel / "Main.scala" ->
        s"""//> using test.dependency $munitDep
           |object Main
           |""".stripMargin,
      os.rel / "MyTests.test.scala" ->
        s"""//> using dependency $osLibDep
           |//> using test.dependency $pprintDep
           |class MyTests
           |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        s"""// Test
           |//> using test.dependency $osLibDep
           |//> using test.dependency $pprintDep
           |//> using test.dependency $munitDep""".stripMargin
      )
      assert(!os.read(root / "Main.scala").contains("//> using"))
      assert(!os.read(root / "MyTests.test.scala").contains("//> using"))
    }
  }

  for (
    (fileName, code) <- Seq(
      "raw.scala" -> "//> using dep com.lihaoyi::os-lib:0.11.3\nobject Main\n",
      "script.sc" -> "//> using dep com.lihaoyi::os-lib:0.11.3\nprintln(os.pwd)\n"
    )
  )
    test(s"directives aren't extracted for a single-file project: $fileName") {
      val logger = RecordingLogger()
      fix(TestInputs(os.rel / fileName -> code), logger) { (root, _) =>
        assert(logger.messages.contains(
          "No need to migrate directives for a single source file project."
        ))
        assert(!os.exists(root / "project.scala"))
        assertNoDiff(os.read(root / fileName), code)
      }
    }

  test("boolean directives are moved into project.scala") {
    val inputs = TestInputs(
      os.rel / "Messages.scala" -> "object Messages\n",
      os.rel / "Main.scala"     ->
        """//> using python true
          |object Main
          |""".stripMargin
    )
    fix(inputs) { (root, _) =>
      assertNoDiff(
        os.read(root / "project.scala"),
        """// Main
          |//> using python true
          |""".stripMargin
      )
      assertNoDiff(os.read(root / "Main.scala"), "object Main\n")
    }
  }
}
