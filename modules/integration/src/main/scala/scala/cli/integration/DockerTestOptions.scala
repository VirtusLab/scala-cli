package scala.cli.integration

/** Options of `docker run`, for the containers running Scala CLI in the integration tests */
object DockerTestOptions:

  /** Passes the CI context on to the container: `CI` itself, so that Scala CLI behaves there as on
    * the CI (coursier waits out the rate limits of Maven Central, its User-Agent is marked "ci",
    * …), and, on the CI, the coursier settings downloading from Google's mirror of Maven Central
    * (from the env file `SCALA_CLI_IT_DOCKER_ENV_FILE` points to, see build.mill), which the Scala
    * CLI config of the tests doesn't reach in there.
    */
  lazy val ci: Seq[String] =
    Option(System.getenv("CI")).toSeq.flatMap(v => Seq("-e", s"CI=$v")) ++
      Option(System.getenv("SCALA_CLI_IT_DOCKER_ENV_FILE")).toSeq.flatMap(f =>
        Seq("--env-file", f)
      )
