package scala.cli.integration

class FixTests39LtsRc extends FixTestDefinitions with Test39LtsRc {
  override val scalafixUnusedRuleOption: String = "-Wunused:all"
}
