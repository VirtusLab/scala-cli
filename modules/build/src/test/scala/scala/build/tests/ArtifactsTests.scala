package scala.build.tests

import com.eed3si9n.expecty.Expecty.expect
import coursier.cache.FileCache
import coursier.core.{Module, ModuleName, Organization}
import coursier.version.VersionConstraint
import dependency.*

import scala.build.Artifacts.ScalaToolchain
import scala.build.Ops.*
import scala.build.internal.CoursierUserAgent
import scala.build.options.ScalaOptions
import scala.build.{Artifacts, Positioned, RepositoryUtils}

class ArtifactsTests extends TestUtil.ScalaCliBuildSuite {

  private val fork = "ch.epfl.lara"

  private val forkVersion = VersionConstraint("3.10.1")

  private def forkProviding(modules: String*) =
    ScalaToolchain(fork, modules.map(_ -> forkVersion).toMap)

  private def dependency(organization: String, name: String, version: String = "1.0.0") =
    coursier.Dependency(
      Module(Organization(organization), ModuleName(name), Map.empty),
      VersionConstraint(version)
    )

  private def rewriting(toolchain: ScalaToolchain) =
    Artifacts.toolchainRewrite(toolchain)
      .getOrElse(sys.error(s"expected a rewrite for $toolchain"))

  private def organizationAfter(toolchain: ScalaToolchain)(moduleName: String) =
    rewriting(toolchain)(dependency("org.scala-lang", moduleName)).module.organization.value

  test("a module the organization provides is redirected to it") {
    val swapped = organizationAfter(forkProviding("scala3-library_3", "scala3-compiler_3"))
    expect(swapped("scala3-library_3") == fork)
    expect(swapped("scala3-compiler_3") == fork)
  }

  test("a module the organization does not provide is left alone") {
    val swapped = organizationAfter(forkProviding("scala3-library_3", "scala3-compiler_3"))
    expect(swapped("scala3-tasty-inspector_3") == "org.scala-lang")
  }

  test("the standard library follows whether the organization republishes it") {
    expect(organizationAfter(forkProviding("scala3-library_3", "scala-library"))(
      "scala-library"
    ) == fork)
    expect(organizationAfter(forkProviding("scala3-library_3"))("scala-library") ==
      "org.scala-lang")
  }

  test("the platform cross-publications of the standard library follow the JVM one") {
    val swapped = organizationAfter(forkProviding("scala3-library_3"))
    expect(swapped("scala3-library_sjs1_3") == fork)
    expect(swapped("scala3-library_native0.5_3") == fork)
  }

  test("a redirected module is aligned to the toolchain version") {
    val swapped = rewriting(forkProviding("scala3-library_3"))(
      dependency("org.scala-lang", "scala3-library_3", "3.3.5")
    )
    expect(swapped.versionConstraint == VersionConstraint("3.10.1"))
  }

  test("a redirected module keeps the version the organization publishes it at") {
    val toolchain = ScalaToolchain(
      fork,
      Map(
        "scala3-library_3" -> VersionConstraint("3.10.1"),
        "scala-library"    -> VersionConstraint("2.13.16")
      )
    )
    val swapped = rewriting(toolchain)(dependency("org.scala-lang", "scala-library", "2.13.10"))
    expect(swapped.module.organization.value == fork)
    expect(swapped.versionConstraint == VersionConstraint("2.13.16"))
  }

  test("the default organization needs no rewriting") {
    expect(Artifacts.toolchainRewrite(
      ScalaToolchain(ScalaOptions.defaultOrganization, Map("scala3-library_3" -> forkVersion))
    ).isEmpty)
  }

  test("an organization with nothing discovered needs no rewriting") {
    expect(Artifacts.toolchainRewrite(ScalaToolchain(fork)).isEmpty)
  }

  test("dependency metadata rewrites the toolchain and excludes the official one elsewhere") {
    val toolchain               = forkProviding("scala3-library_3", "scala-library")
    val osLib                   = dependency("com.lihaoyi", "os-lib_3", "0.11.5")
    val upstreamLibrary         = dependency("org.scala-lang", "scala-library", "2.13.16")
    val Seq(aligned, rewritten) = Artifacts.excludeUpstreamToolchain(
      toolchain,
      toolchain.providedModules.keySet
    )(Artifacts.rewriteRootDeps(toolchain)(Seq(osLib, upstreamLibrary)))
    expect(rewritten.module.organization.value == fork)
    expect(aligned.minimizedExclusions.toSet().contains(
      Organization("org.scala-lang") -> ModuleName("scala3-library_3")
    ))
  }

  test("the exclusions cover the platform modules that were redirected") {
    val toolchain  = forkProviding("scala3-library_3")
    val Seq(munit) = Artifacts.excludeUpstreamToolchain(
      toolchain,
      toolchain.providedModules.keySet + "scala3-library_sjs1_3"
    )(Seq(dependency("org.scalameta", "munit_sjs1_3", "1.0.0")))
    expect(munit.minimizedExclusions.toSet().contains(
      Organization("org.scala-lang") -> ModuleName("scala3-library_sjs1_3")
    ))
  }

  test("the organization's own dependencies carry no exclusions") {
    val toolchain        = forkProviding("scala3-library_3")
    val Seq(forkLibrary) =
      Artifacts.excludeUpstreamToolchain(toolchain, toolchain.providedModules.keySet)(
        Seq(dependency(fork, "scala3-library_3", "3.10.1"))
      )
    expect(forkLibrary.minimizedExclusions.toSet().isEmpty)
  }

  private def module(organization: String, name: String) =
    Module(Organization(organization), ModuleName(name), Map.empty)

  test("a module provided by both the fork and the official organization is reported") {
    val duplicated = Artifacts.duplicatedScalaToolchainModules(
      fork,
      Seq(
        module(fork, "scala3-library_3"),
        module("org.scala-lang", "scala3-library_3"),
        module("com.lihaoyi", "os-lib_3")
      )
    )
    expect(duplicated == Seq("scala3-library_3"))
  }

  test("a module only the official organization provides is not reported") {
    val duplicated = Artifacts.duplicatedScalaToolchainModules(
      fork,
      Seq(module(fork, "scala3-library_3"), module("org.scala-lang", "scala3-tasty-inspector_3"))
    )
    expect(duplicated.isEmpty)
  }

  test("nothing is reported for the default organization") {
    val duplicated = Artifacts.duplicatedScalaToolchainModules(
      ScalaOptions.defaultOrganization,
      Seq(module("org.scala-lang", "scala3-library_3"))
    )
    expect(duplicated.isEmpty)
  }

  private def crossScalaNativeLibraries(scalaVersion: String, platform: Option[String]) =
    Artifacts.crossScalaNativeStandardLibraries(
      ScalaParameters(scalaVersion, ScalaVersion.binary(scalaVersion), platform)
    ).toSet

  private val nativeStandardLibraries =
    Set("nativelib", "clib", "posixlib", "windowslib", "javalib", "auxlib")

  private def scalaNativeModules(names: Set[String], suffix: String) =
    names.map(name => Organization("org.scala-native") -> ModuleName(s"$name$suffix"))

  test("Scala 3 Native builds exclude the Scala 2.13 Native standard libraries") {
    expect(crossScalaNativeLibraries("3.3.7", Some("native0.5")) ==
      scalaNativeModules(nativeStandardLibraries, "_native0.5_2.13"))
  }

  test("Scala 3.8+ Native builds also exclude the Scala 2.13 Native scalalib") {
    expect(crossScalaNativeLibraries("3.10.1", Some("native0.5")) ==
      scalaNativeModules(nativeStandardLibraries + "scalalib", "_native0.5_2.13"))
  }

  test("Scala 2.13 Native builds exclude the Scala 3 Native standard libraries") {
    expect(crossScalaNativeLibraries("2.13.18", Some("native0.4")) ==
      scalaNativeModules(nativeStandardLibraries, "_native0.4_3"))
  }

  for
    (scalaVersion, platform) <- Seq(
      "3.10.1"  -> None,
      "3.10.1"  -> Some("sjs1"),
      "2.13.18" -> None,
      "2.12.21" -> Some("native0.5")
    )
  do
    test(s"no Native standard libraries are excluded for Scala $scalaVersion on $platform") {
      expect(crossScalaNativeLibraries(scalaVersion, platform).isEmpty)
    }

  test("the cross Scala Native standard libraries are excluded from dependencies") {
    val excluded = Artifacts.crossScalaNativeStandardLibraries(
      ScalaParameters("3.10.1", "3", Some("native0.5"))
    )
    val munit = Artifacts.excludeCrossScalaNativeStandardLibraries(excluded)(
      dependency("org.scalameta", "munit_native0.5_3")
    )
    expect(excluded.forall(munit.minimizedExclusions.toSet().contains))
  }

  test("Scala 3 Native resolution leaves out the Scala 2.13 Native standard libraries") {
    // a Scala 2.13 library, which pulls the Scala 2.13 Native standard libraries in
    val portableScalaReflect = dep"org.portable-scala:portable-scala-reflect_native0.5_2.13:1.1.3"
    val resolution           = Artifacts.fetchAnyDependencies(
      Seq(Positioned.none(portableScalaReflect)),
      Nil,
      Some(ScalaParameters("3.10.1", "3", Some("native0.5"))),
      TestLogger(),
      FileCache().withUserAgent(CoursierUserAgent.value),
      classifiersOpt = None
    ).orThrow.resolution
    val resolvedScala213NativeModules = resolution.minDependencies
      .map(_.module.name.value)
      .filter(_.endsWith("_native0.5_2.13"))
    expect(resolvedScala213NativeModules == Set("portable-scala-reflect_native0.5_2.13"))
  }

  private val nightlyRepository = RepositoryUtils.scala3NightlyRepository
  private val userRepository    = coursier.MavenRepository("https://example.com/maven")

  for scalaVersion <- Seq("3.10.1", "3.10.2-RC2", "3.3.7") do
    test(s"the Scala $scalaVersion bridge isn't fetched from the nightly repository") {
      val repositories = Artifacts.bridgeRepositories(scalaVersion, Seq(userRepository))
      expect(repositories == Seq(userRepository))
    }

  for scalaVersion <- Seq("3.8.0-RC1-bin-20250825-ee2f641-NIGHTLY", "3.nightly") do
    test(s"the Scala $scalaVersion bridge is fetched from the nightly repository") {
      val repositories = Artifacts.bridgeRepositories(scalaVersion, Seq(userRepository))
      expect(repositories == Seq(userRepository, nightlyRepository))
    }

  test("the nightly repository isn't added twice for the bridge") {
    val repositories = Artifacts.bridgeRepositories(
      "3.8.0-RC1-bin-20250825-ee2f641-NIGHTLY",
      Seq(nightlyRepository, userRepository)
    )
    expect(repositories == Seq(nightlyRepository, userRepository))
  }
}
