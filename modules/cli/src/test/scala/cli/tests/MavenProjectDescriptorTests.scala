package cli.tests

import com.eed3si9n.expecty.Expecty.expect

import scala.cli.exportCmd.{MavenLibraryDependency, MavenProjectDescriptor, MavenScopes}

class MavenProjectDescriptorTests extends TestUtil.ScalaCliSuite {
  private val scalaLibrary =
    MavenLibraryDependency("org.scala-lang", "scala3-library_3", "3.9.0", MavenScopes.Main)
  private val scalaCompiler =
    MavenLibraryDependency("org.scala-lang", "scala3-compiler_3", "3.9.0", MavenScopes.Main)
  private val implicitDeps = Seq(scalaLibrary, scalaCompiler)

  private def keys(deps: Seq[MavenLibraryDependency]) = deps.map(d => (d.groupId, d.artifactId))

  test("implicit Scala dependencies are added to unrelated user dependencies") {
    val osLib  = MavenLibraryDependency("com.lihaoyi", "os-lib_3", "0.11.10", MavenScopes.Main)
    val merged = MavenProjectDescriptor.withImplicitDependencies(Seq(osLib), implicitDeps)
    expect(merged == Seq(osLib, scalaLibrary, scalaCompiler))
  }

  test("a user dependency on the Scala compiler is not declared twice") {
    val userCompiler = scalaCompiler.copy(exclusions = Seq("org.example" -> "excluded"))
    val merged = MavenProjectDescriptor.withImplicitDependencies(Seq(userCompiler), implicitDeps)
    expect(keys(merged) == keys(merged).distinct)
    expect(merged.contains(userCompiler))
    expect(merged.contains(scalaLibrary))
  }

  test("the user's version of a Scala artifact wins") {
    val userLibrary = scalaLibrary.copy(version = "3.9.1")
    val merged = MavenProjectDescriptor.withImplicitDependencies(Seq(userLibrary), implicitDeps)
    expect(merged.filter(_.artifactId == "scala3-library_3").map(_.version) == Seq("3.9.1"))
  }

  test("a test-scoped user dependency on a Scala artifact is widened to the main scope") {
    val userCompiler = scalaCompiler.copy(scope = MavenScopes.Test)
    val merged = MavenProjectDescriptor.withImplicitDependencies(Seq(userCompiler), implicitDeps)
    expect(merged.filter(_.artifactId == "scala3-compiler_3").map(_.scope) == Seq(MavenScopes.Main))
  }
}
