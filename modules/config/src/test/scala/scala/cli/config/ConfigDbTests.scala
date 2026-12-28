package scala.cli.config

import java.nio.charset.StandardCharsets
import java.nio.file.Files

// These sources are cross-compiled with Scala 2.12, 2.13 and 3, so stick to a common syntax.
class ConfigDbTests extends munit.FunSuite {

  private def roundTrip(db: ConfigDb): ConfigDb =
    ConfigDb(db.dump).fold(e => throw new Exception(e), identity)

  test("boolean values") {
    val key = Keys.power
    assertEquals(key.fromString(Seq("true")), Right(true))
    assertEquals(key.fromString(Seq("FALSE")), Right(false))
    assert(key.fromString(Seq("yes")).isLeft)
    assert(key.fromString(Seq("true", "false")).isLeft)
  }

  test("password values") {
    val values = Seq("value:foo", "env:FOO", "command:[\"echo\",\"foo bar\"]")
    for (value <- values) {
      val parsed = PasswordOption.parse(value)
      assertEquals(parsed.map(_.asString.value), Right(value))
    }
    assertEquals(
      PasswordOption.parse("command:echo foo"),
      Right(PasswordOption.Command(Seq("echo", "foo")))
    )
    assert(PasswordOption.parse("foo").isLeft)
  }

  test("dump and read back entries") {
    val db = ConfigDb.empty
      .set(Keys.userName, "Alex")
      .set(Keys.userEmail, "alex@example.com")
      .set(Keys.power, true)
      .set(Keys.ghToken, PasswordOption.Value(Secret("1234")))
      .set(Keys.defaultRepositories, List("central", "ivy2Local"))

    val expectedDump =
      """{
        |  "github": {
        |    "token": "value:1234"
        |  },
        |  "power": true,
        |  "publish": {
        |    "user": {
        |      "email": "alex@example.com",
        |      "name": "Alex"
        |    }
        |  },
        |  "repositories": {
        |    "default": ["central","ivy2Local"]
        |  }
        |}
        |""".stripMargin
    assertEquals(new String(db.dump, StandardCharsets.UTF_8), expectedDump)

    val readDb = roundTrip(db)
    assertEquals(readDb.get(Keys.userName).toOption.flatten, Some("Alex"))
    assertEquals(readDb.get(Keys.userEmail).toOption.flatten, Some("alex@example.com"))
    assertEquals(readDb.get(Keys.power).toOption.flatten, Some(true))
    assertEquals(
      readDb.get(Keys.ghToken).toOption.flatten,
      Some(PasswordOption.Value(Secret("1234")))
    )
    assertEquals(
      readDb.get(Keys.defaultRepositories).toOption.flatten,
      Some(List("central", "ivy2Local"))
    )
    assertEquals(readDb.get(Keys.userUrl).toOption.flatten, None)
  }

  test("set from string and remove") {
    val db = ConfigDb.empty
    assert(db.setFromString(Keys.power, Seq("true")).isRight)
    assertEquals(db.getAsString(Keys.power).toOption.flatten, Some(Seq("true")))
    assert(db.setFromString(Keys.power, Seq("nope")).isLeft)
    db.remove(Keys.power)
    assertEquals(roundTrip(db).get(Keys.power).toOption.flatten, None)
  }

  test("save and open") {
    val dir  = Files.createTempDirectory("scala-cli-config-tests")
    val path = dir.resolve("config").resolve("config.json")
    try {
      assertEquals(ConfigDb.open(path).map(_.get(Keys.power)), Right(Right(None)))
      val db = ConfigDb.empty.set(Keys.power, true)
      assertEquals(db.save(path), Right(()))
      val readDb = ConfigDb.open(path).fold(e => throw e, identity)
      assertEquals(readDb.get(Keys.power).toOption.flatten, Some(true))
    }
    finally {
      Files.deleteIfExists(path)
      Files.deleteIfExists(path.getParent)
      Files.deleteIfExists(dir)
    }
  }

  test("malformed DB") {
    assert(ConfigDb("{".getBytes(StandardCharsets.UTF_8)).isLeft)
  }
}
