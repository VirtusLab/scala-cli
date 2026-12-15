package scala.cli.integration

class FixTests33LtsRc extends FixTestDefinitions with Test33LtsRc {
  override val scalafixUnusedRuleOption: String = "-Wunused:all"
}
