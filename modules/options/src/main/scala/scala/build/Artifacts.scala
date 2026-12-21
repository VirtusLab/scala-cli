package scala.build

import coursier.cache.FileCache
import coursier.core.{Classifier, Module, ModuleName, Organization, Repository}
import coursier.error.ResolutionError
import coursier.util.Task
import coursier.version.{Version, VersionConstraint}
import coursier.{
  Dependency as CsDependency,
  Fetch,
  Resolution,
  core as csCore,
  util as csUtil
}
import dependency.*

import java.net.URL

import scala.build.CoursierUtils.*
import scala.build.EitherCps.{either, value}
import scala.build.Ops.*
import scala.build.errors.{
  BuildException,
  CompositeBuildException,
  CoursierDependencyError,
  FetchingDependenciesError,
  NoScalaVersionProvidedError,
  ToolkitVersionError
}
import scala.build.internal.Constants
import scala.build.internal.Constants.*
import scala.build.internal.CsLoggerUtil.*
import scala.build.internal.Util.{PositionedScalaDependencyOps, safeFullDetailedArtifacts}
import scala.build.internals.ConsoleUtils.ScalaCliConsole.warnPrefix
import scala.build.options.{ScalaOptions, ScalaVersionUtil}
import scala.collection.mutable
import scala.concurrent.duration.DurationInt

final case class Artifacts(
  javacPluginDependencies: Seq[(AnyDependency, String, os.Path)],
  extraJavacPlugins: Seq[os.Path],
  defaultDependencies: Seq[AnyDependency],
  extraDependencies: Seq[AnyDependency],
  userCompileOnlyDependencies: Seq[AnyDependency],
  internalDependencies: Seq[AnyDependency],
  detailedArtifacts: Seq[(CsDependency, csCore.Publication, csUtil.Artifact, os.Path)],
  detailedRuntimeArtifacts: Seq[(CsDependency, csCore.Publication, csUtil.Artifact, os.Path)],
  extraClassPath: Seq[os.Path],
  extraCompileOnlyJars: Seq[os.Path],
  extraRuntimeClassPath: Seq[os.Path],
  extraSourceJars: Seq[os.Path],
  scalaOpt: Option[ScalaArtifacts],
  hasJvmRunner: Boolean,
  hasJavaTestRunner: Boolean,
  resolution: Option[Resolution]
) {

  def userDependencies                    = defaultDependencies ++ extraDependencies
  def toolchain: Artifacts.ScalaToolchain =
    scalaOpt.map(_.toolchain).getOrElse(Artifacts.ScalaToolchain())
  lazy val jarsForUserExtraDependencies = {
    val extraDependenciesMap =
      extraDependencies.map(dep => dep.module.name -> dep.version).toMap
    detailedArtifacts
      .iterator
      .collect {
        case (dep, pub, _, path)
            if pub.classifier != Classifier.sources &&
            extraDependenciesMap.get(dep.module.name.value).contains(
              dep.versionConstraint.asString
            ) => path
      }
      .toVector
      .distinct
  }

  lazy val artifacts: Seq[(String, os.Path)] =
    detailedArtifacts
      .iterator
      .collect {
        case (_, pub, a, f) if pub.classifier != Classifier.sources =>
          (a.url, f)
      }
      .toVector
      .distinct
  lazy val runtimeArtifacts: Seq[(String, os.Path)] =
    detailedRuntimeArtifacts
      .iterator
      .collect {
        case (_, pub, a, f) if pub.classifier != Classifier.sources =>
          (a.url, f)
      }
      .toVector
      .distinct
  lazy val sourceArtifacts: Seq[(String, os.Path)] =
    detailedArtifacts
      .iterator
      .collect {
        case (_, pub, a, f) if pub.classifier == Classifier.sources =>
          (a.url, f)
      }
      .toVector
      .distinct
  lazy val classPath: Seq[os.Path] =
    runtimeArtifacts.map(_._2) ++ extraClassPath ++ extraRuntimeClassPath
  lazy val compileClassPath: Seq[os.Path] =
    artifacts.map(_._2) ++ extraClassPath ++ extraCompileOnlyJars
  lazy val sourcePath: Seq[os.Path] =
    sourceArtifacts.map(_._2) ++ extraSourceJars
}

object Artifacts {

  final case class ScalaToolchain(
    organization: String = ScalaOptions.defaultOrganization,
    providedModules: Map[String, VersionConstraint] = Map.empty
  )

  final case class ScalaArtifactsParams(
    params: ScalaParameters,
    organization: String,
    compilerPlugins: Seq[Positioned[AnyDependency]],
    addJsTestBridge: Option[String],
    addNativeTestInterface: Option[String],
    scalaJsVersion: Option[String],
    scalaJsCliVersion: Option[String],
    scalaNativeCliVersion: Option[String],
    addScalapy: Option[String]
  )

  /** A legacy version of the `runner` / `test-runner` module, to be used when the current one
    * supports neither the Scala version nor the JVM at hand.
    *
    * @param version
    *   the legacy version to fall back to
    * @param warnings
    *   the messages to be reported to the user, explaining the fallback
    */
  private[build] final case class LegacyRunnerModule(version: String, warnings: Seq[String])

  /** The legacy version of the `runner` / `test-runner` module to use, if the current one cannot be
    * used with the passed Scala version or JVM.
    *
    * @param moduleName
    *   `runner` or `test-runner`
    */
  private[build] def legacyRunnerModule(
    moduleName: String,
    scalaVersion: String,
    jvmVersion: Int
  ): Option[LegacyRunnerModule] = {
    val isScala3    = scalaVersion.startsWith("3")
    val scalaTooOld =
      scalaVersion.startsWith("2") ||
      isScala3 && scalaVersion.coursierVersion < s"$scala3LegacyLtsPrefix.0".coursierVersion
    val jvmTooOld = jvmVersion < Constants.minimumRunnerJavaVersion
    Option.when(scalaTooOld || jvmTooOld) {
      val version =
        if !scalaTooOld then runnerJava8LegacyVersion
        else if isScala3 then runnerScala30LegacyVersion
        else runnerScala2LegacyVersion
      val warnings = Seq(
        Option.when(scalaTooOld)(
          s"Scala $scalaVersion is no longer supported by the $moduleName module."
        ),
        Option.when(jvmTooOld)(
          s"Java $jvmVersion is no longer supported by the $moduleName module."
        ),
        Some(s"Defaulting to a legacy $moduleName module version: $version."),
        Option.when(scalaTooOld)(
          s"To use the latest $moduleName, upgrade Scala to at least $scala3LegacyLtsPrefix."
        ),
        Option.when(jvmTooOld)(
          s"To use the latest $moduleName, upgrade Java to at least ${Constants.minimumRunnerJavaVersion}."
        )
      ).flatten.map(warning => s"$warnPrefix $warning")
      LegacyRunnerModule(version, warnings)
    }
  }

  /** The version of the `runner` / `test-runner` module to use, reporting the relevant warnings if
    * a legacy one has to be used.
    */
  private def runnerModuleVersion(
    moduleName: String,
    scalaVersion: String,
    jvmVersion: Int,
    currentVersion: String,
    logger: Logger
  ): String =
    legacyRunnerModule(moduleName, scalaVersion, jvmVersion)
      .map { legacy =>
        legacy.warnings.foreach(warning => logger.message(warning))
        legacy.version
      }
      .getOrElse(currentVersion)

  def apply(
    scalaArtifactsParamsOpt: Option[ScalaArtifactsParams],
    javacPluginDependencies: Seq[Positioned[AnyDependency]],
    extraJavacPlugins: Seq[os.Path],
    defaultDependencies: Seq[Positioned[AnyDependency]],
    extraDependencies: Seq[Positioned[AnyDependency]],
    compileOnlyDependencies: Seq[Positioned[AnyDependency]],
    extraClassPath: Seq[os.Path],
    extraCompileOnlyJars: Seq[os.Path],
    extraSourceJars: Seq[os.Path],
    fetchSources: Boolean,
    jvmVersion: Int,
    addJvmRunner: Option[Boolean],
    addJvmTestRunner: Boolean,
    addJvmJavaTestRunner: Boolean,
    addJmhDependencies: Option[String],
    extraRepositories: Seq[Repository],
    keepResolution: Boolean,
    includeBuildServerDeps: Boolean,
    cache: FileCache[Task],
    logger: Logger,
    maybeRecoverOnError: BuildException => Option[BuildException]
  ): Either[BuildException, Artifacts] = either {
    val dependencies = defaultDependencies ++ extraDependencies

    val scalaParamsForDepResolution =
      scalaArtifactsParamsOpt.map(_.params).orElse(Some {
        // default Scala params for dependency resolution
        // used in projects with no Scala configuration (i.e. pure Java projects)
        ScalaParameters(
          Constants.defaultScalaVersion,
          ScalaVersion.binary(Constants.defaultScalaVersion),
          None
        )
      })

    val scalaVersion = (for {
      scalaArtifactsParams <- scalaArtifactsParamsOpt
      scalaParams  = scalaArtifactsParams.params
      scalaVersion = scalaParams.scalaVersion
    } yield scalaVersion).getOrElse(defaultScalaVersion)

    val jvmTestRunnerDependencies =
      if addJvmTestRunner then {
        val testRunnerVersion0 =
          runnerModuleVersion("test-runner", scalaVersion, jvmVersion, testRunnerVersion, logger)
        Seq(dep"$testRunnerOrganization::$testRunnerModuleName:$testRunnerVersion0")
      }
      else Nil

    val jvmJavaTestRunnerDependencies =
      if addJvmJavaTestRunner then
        Seq(
          dep"${Constants.javaTestRunnerOrganization}:${Constants.javaTestRunnerModuleName}:${Constants.javaTestRunnerVersion}"
        )
      else Nil

    val jmhDependencies = addJmhDependencies.toSeq
      .map(version => dep"${Constants.jmhOrg}:${Constants.jmhGeneratorBytecodeModule}:$version")

    val maybeSnapshotRepo = {
      val hasSnapshots = jvmTestRunnerDependencies.exists(_.version.endsWith("SNAPSHOT")) ||
        jvmJavaTestRunnerDependencies.exists(_.version.endsWith("SNAPSHOT")) ||
        scalaArtifactsParamsOpt.flatMap(_.scalaNativeCliVersion).exists(_.endsWith("SNAPSHOT"))
      val hasNightlies = scalaArtifactsParamsOpt.exists(a =>
        a.params.scalaVersion.endsWith("-NIGHTLY") ||
        a.params.scalaBinaryVersion.endsWith("-NIGHTLY")
      )
      if hasSnapshots || hasNightlies then
        Seq(
          RepositoryUtils.snapshotsRepository,
          RepositoryUtils.scala3NightlyRepository
        )
      else Nil
    }

    val allExtraRepositories = (maybeSnapshotRepo ++ extraRepositories).distinct

    val scalaOpt = scalaArtifactsParamsOpt match {
      case Some(scalaArtifactsParams) =>
        val scalaOrg             = scalaArtifactsParams.organization
        val compilerDependencies =
          compilerDependenciesFor(scalaOrg, scalaArtifactsParams.params.scalaVersion)
        val compilerDependenciesMessage =
          s"Downloading Scala ${scalaArtifactsParams.params.scalaVersion} compiler"

        val compilerPlugins0 = value {
          scalaArtifactsParams.compilerPlugins
            .map { posDep =>
              val posDep0 =
                posDep.map(dep =>
                  dep.copy(userParams = dep.userParams ++ Seq("intransitive" -> None))
                )
              artifacts(
                Seq(posDep0),
                allExtraRepositories,
                Some(scalaArtifactsParams.params),
                logger,
                cache.withMessage(s"Downloading compiler plugin ${posDep.value.render}"),
                toolchain = ScalaToolchain(scalaOrg)
              ).map(_.map { case (url, path) => (posDep0.value, url, path) })
            }
            .sequence
            .left.flatMap {
              CompositeBuildException(_)
                .maybeRecoverWithDefault(Seq.empty, maybeRecoverOnError)
            }
            .map(_.flatten)
        }

        val compilerResult = value {
          fetchAnyDependencies(
            compilerDependencies.map(Positioned.none),
            allExtraRepositories,
            Some(scalaArtifactsParams.params),
            logger,
            cache.withMessage(compilerDependenciesMessage),
            classifiersOpt = None,
            maybeRecoverOnError = maybeRecoverOnError,
            toolchain = ScalaToolchain(scalaOrg)
          ).left.flatMap(_.maybeRecoverWithDefault(Fetch.Result(), maybeRecoverOnError))
        }
        val compilerArtifacts =
          compilerResult.artifacts.map { case (a, f) => (a.url, os.Path(f, Os.pwd)) }
        val scalaToolchain = toolchainOf(scalaOrg, compilerResult.resolution)

        val bridgeJarsOpt =
          (scalaArtifactsParams.params.scalaVersion -> includeBuildServerDeps match {
            case (sv, true) if sv.startsWith("3.") =>
              Some(Seq(
                dep"$scalaOrg:scala3-sbt-bridge:${scalaArtifactsParams.params.scalaVersion}"
              ))
            case (sv, true)
                if Version(sv) >= Version("2.13.12") ||
                sv.startsWith(Constants.defaultScala213Version) =>
              Some(Seq(
                dep"$scalaOrg:scala2-sbt-bridge:${scalaArtifactsParams.params.scalaVersion}"
              ))
            case _ => None
          })
            .map { bridgeDependencies =>
              value {
                artifacts(
                  bridgeDependencies.map(Positioned.none),
                  bridgeRepositories(
                    scalaArtifactsParams.params.scalaVersion,
                    allExtraRepositories
                  ),
                  Some(scalaArtifactsParams.params),
                  logger,
                  cache.withMessage(
                    s"Downloading Scala ${scalaArtifactsParams.params.scalaVersion} bridge"
                  ),
                  toolchain = ScalaToolchain(scalaOrg)
                ).left.flatMap(_.maybeRecoverWithDefault(Seq.empty, maybeRecoverOnError))
              }.map(_._2)
            }

        def fetchedArtifactToPath(fetched: Fetch.Result): Either[BuildException, Seq[os.Path]] =
          either {
            value(fetched.fullDetailedArtifacts0.safeFullDetailedArtifacts)
              .collect { case (_, _, _, Some(f)) => os.Path(f, Os.pwd) }
          }

        val scalaJsCliDependency =
          scalaArtifactsParams.scalaJsCliVersion.map { scalaJsCliVersion =>
            val mod = Module(
              Organization("org.virtuslab.scala-cli"),
              ModuleName("scalajscli_3"),
              Map.empty
            )
            Seq(coursier.Dependency(mod, VersionConstraint(s"$scalaJsCliVersion+")))
          }

        val fetchedScalaJsCli = scalaJsCliDependency match {
          case Some(dependency) =>
            val forcedVersions = Seq(
              cmod"org.scala-js:scalajs-linker_2.13" -> VersionConstraint(scalaJsVersion)
            )
            Some {
              val (_, res) = value {
                withCacheRefreshOnFailure(cache.withMessage("Downloading Scala.js CLI"), logger) {
                  cache =>
                    fetchCsDependencies(
                      dependencies = dependency.map(Positioned.none),
                      extraRepositories = allExtraRepositories,
                      forceScalaVersionOpt = None,
                      forcedVersions = forcedVersions,
                      logger = logger,
                      cache = cache,
                      classifiersOpt = None
                    )
                }
              }
              res
            }
          case None =>
            None
        }

        val scalaJsCli = value {
          fetchedScalaJsCli.toSeq
            .map(fetchedArtifactToPath)
            .sequence
            .map(_.flatten)
            .left
            .map(CompositeBuildException(_))
        }

        val scalaNativeCliDependency =
          scalaArtifactsParams.scalaNativeCliVersion.map { version =>
            val module = cmod"org.scala-native:scala-native-cli_2.12"
            Seq(coursier.Dependency(module, VersionConstraint(version)))
          }

        val fetchedScalaNativeCli: Option[Fetch.Result] = scalaNativeCliDependency match {
          case Some(dependency) =>
            Some {
              val (_, res) = value {
                fetchCsDependencies(
                  dependencies = dependency.map(Positioned.none),
                  extraRepositories = allExtraRepositories,
                  forceScalaVersionOpt = None,
                  forcedVersions = Nil,
                  logger = logger,
                  cache = cache.withMessage("Downloading Scala Native CLI"),
                  classifiersOpt = None
                )
              }
              res
            }
          case None =>
            None
        }

        val scalaNativeCli = value {
          fetchedScalaNativeCli.toSeq
            .map(fetchedArtifactToPath)
            .sequence
            .map(_.flatten)
            .left
            .map(CompositeBuildException(_))
        }

        val jsTestBridgeDependencies =
          scalaArtifactsParams.addJsTestBridge.toSeq.map { scalaJsVersion =>
            if (scalaArtifactsParams.params.scalaVersion.startsWith("2."))
              dep"org.scala-js::scalajs-test-bridge:$scalaJsVersion"
            else
              dep"org.scala-js:scalajs-test-bridge_2.13:$scalaJsVersion"
          }
        val nativeTestInterfaceDependencies =
          scalaArtifactsParams.addNativeTestInterface.toSeq.map { scalaNativeVersion =>
            dep"org.scala-native::test-interface::$scalaNativeVersion"
          }

        val scalapyDependencies = scalaArtifactsParams.addScalapy match {
          case Some(scalaPyVersion) =>
            Seq(dep"${scalaPyOrganization(scalaPyVersion)}::scalapy-core::$scalaPyVersion")
          case None =>
            Nil
        }

        val internalDependencies =
          jsTestBridgeDependencies ++
            nativeTestInterfaceDependencies

        val scala = ScalaArtifacts(
          compilerDependencies,
          compilerArtifacts,
          compilerPlugins0,
          scalaJsCli,
          scalaNativeCli,
          internalDependencies,
          scalapyDependencies,
          scalaArtifactsParams.params,
          bridgeJarsOpt,
          scalaToolchain
        )
        Some(scala)

      case None =>
        None
    }

    val internalDependencies =
      jvmTestRunnerDependencies.map(Positioned.none) ++
        jvmJavaTestRunnerDependencies.map(Positioned.none) ++
        scalaOpt.toSeq.flatMap(_.internalDependencies).map(Positioned.none) ++
        jmhDependencies.map(Positioned.none)
    val updatedDependencies = dependencies ++
      scalaOpt.toSeq.flatMap(_.extraDependencies).map(Positioned.none) ++
      internalDependencies
    val allUpdatedDependencies = compileOnlyDependencies ++ updatedDependencies

    val updatedDependenciesMessage = {
      val b           = new mutable.StringBuilder("Downloading ")
      val depLen      = dependencies.length
      val extraDepLen = allUpdatedDependencies.length - depLen
      depLen match {
        case 1          => b.append("one dependency")
        case n if n > 1 => b.append(s"$n dependencies")
        case _          =>
      }

      if (depLen > 0 && extraDepLen > 0)
        b.append(" and ")

      extraDepLen match {
        case 1          => b.append("one internal dependency")
        case n if n > 1 => b.append(s"$n internal dependencies")
        case _          =>
      }

      b.result()
    }

    val scalaToolchainForDeps = scalaOpt.map(_.toolchain).getOrElse(ScalaToolchain())

    val (fetcher: Fetch[Task], fetchRes: Fetch.Result) = value {
      fetchAnyDependenciesWithResult(
        allUpdatedDependencies,
        allExtraRepositories,
        scalaParamsForDepResolution,
        logger,
        cache.withMessage(updatedDependenciesMessage),
        classifiersOpt = Some(Set("_") ++ (if (fetchSources) Set("sources") else Set.empty)),
        maybeRecoverOnError,
        toolchain = scalaToolchainForDeps
      )
    }

    val updatedDependencies0 = value {
      coursierDeps(
        updatedDependencies,
        scalaParamsForDepResolution,
        maybeRecoverOnError
      )
    }
    val runtimeRes = value {
      val resolution = value {
        fetchRes.resolution.subset0(
          rewriteRootDeps(scalaToolchainForDeps)(updatedDependencies0.map(_._2._1))
        )
          .left.map(CoursierDependencyError(_))
      }
      // this is actually fetcher.artifacts, which is a private field…
      val artifacts = coursier.Artifacts().copy(
        cache = fetcher.cache,
        classifiers = fetcher.classifiers,
        mainArtifactsOpt = fetcher.mainArtifactsOpt,
        artifactTypesOpt = fetcher.artifactTypesOpt,
        extraArtifactsSeq = fetcher.extraArtifactsSeq,
        classpathOrder = fetcher.classpathOrder,
        transformArtifacts = fetcher.transformArtifacts
      )
      artifacts
        .withResolution(resolution)
        .runResult()
        .fullDetailedArtifacts0
        .safeFullDetailedArtifacts
    }

    val (hasRunner, extraRunnerJars) =
      if scalaOpt.nonEmpty then {
        val addJvmRunner0 = addJvmRunner.getOrElse(false)
        val runnerJars    =
          if addJvmRunner0 then {
            val maybeSnapshotRepo =
              if runnerVersion.endsWith("SNAPSHOT") then
                Seq(
                  RepositoryUtils.snapshotsRepository,
                  RepositoryUtils.scala3NightlyRepository
                )
              else Nil
            val runnerVersion0 =
              runnerModuleVersion("runner", scalaVersion, jvmVersion, runnerVersion, logger)
            value {
              artifacts(
                Seq(Positioned.none(
                  dep"$runnerOrganization::$runnerModuleName:$runnerVersion0,intransitive"
                )),
                extraRepositories ++ maybeSnapshotRepo,
                scalaParamsForDepResolution,
                logger,
                cache.withMessage("Downloading runner dependency"),
                toolchain = scalaToolchainForDeps
              ).map(_.map(_._2))
            }
          }
          else
            Nil

        (addJvmRunner0, runnerJars)
      }
      else
        (false, Nil)

    val javacPlugins0 = value {
      javacPluginDependencies
        .map { posDep =>
          val cache0 = cache.withMessage(s"Downloading javac plugin ${posDep.value.render}")
          artifacts(
            Seq(posDep),
            allExtraRepositories,
            scalaParamsForDepResolution,
            logger,
            cache0,
            toolchain = scalaToolchainForDeps
          )
            .map(_.map { case (url, path) => (posDep.value, url, path) })
        }
        .sequence
        .left.map(CompositeBuildException(_))
        .map(_.flatten)
    }

    val detailedArtifacts =
      value(fetchRes.fullDetailedArtifacts0.safeFullDetailedArtifacts)
        .collect { case (d, p, a, Some(f)) => (d, p, a, os.Path(f, Os.pwd)) }

    val duplicatedToolchainModules = duplicatedScalaToolchainModules(
      scalaToolchainForDeps.organization,
      detailedArtifacts.map(_._1.module)
    )
    if duplicatedToolchainModules.nonEmpty then
      val organization = scalaToolchainForDeps.organization
      val upstream     = ScalaOptions.defaultOrganization
      val modules      = duplicatedToolchainModules.mkString(", ")
      logger.message(
        s"""$warnPrefix Both $organization and $upstream provide $modules on the class path.
           |$warnPrefix Scala CLI redirects the modules $organization's compiler pulls in; this one isn't among them, so the two copies may not be compatible.""".stripMargin
      )

    Artifacts(
      javacPlugins0,
      extraJavacPlugins,
      defaultDependencies.map(_.value),
      extraDependencies.map(_.value) ++ scalaOpt.toSeq.flatMap(_.extraDependencies),
      compileOnlyDependencies.map(_.value),
      internalDependencies.map(_.value),
      detailedArtifacts,
      runtimeRes.collect { case (d, p, a, Some(f)) =>
        (d, p, a, os.Path(f, Os.pwd))
      },
      extraClassPath,
      extraCompileOnlyJars,
      extraRunnerJars,
      extraSourceJars,
      scalaOpt,
      hasRunner,
      addJvmJavaTestRunner,
      if (keepResolution) Some(fetchRes.resolution) else None
    )
  }

  def scalaPyOrganization(version: String): String = {
    def sortAfterPlus(v: String) = Version(v.replace("+", "-"))
    if (sortAfterPlus(version).compareTo(sortAfterPlus("0.5.2+9-623f0807")) < 0)
      "me.shadaj"
    else
      "dev.scalapy"
  }

  private[build] def artifacts(
    dependencies: Seq[Positioned[AnyDependency]],
    extraRepositories: Seq[Repository],
    paramsOpt: Option[ScalaParameters],
    logger: Logger,
    cache: FileCache[Task],
    classifiersOpt: Option[Set[String]] = None,
    toolchain: ScalaToolchain = ScalaToolchain()
  ): Either[BuildException, Seq[(String, os.Path)]] = either {
    val res =
      value(fetchAnyDependencies(
        dependencies,
        extraRepositories,
        paramsOpt,
        logger,
        cache,
        classifiersOpt,
        toolchain = toolchain
      ))
    val result = res
      .artifacts
      .iterator
      .map { case (a, f) => (a.url, os.Path(f, Os.pwd)) }
      .toList
    logger.debug {
      val elems = Seq(s"Found ${result.length} artifacts:") ++
        result.map("  " + _._2) ++
        Seq("")
      elems.mkString(System.lineSeparator())
    }
    result
  }

  def coursierDeps(
    dependencies: Seq[Positioned[AnyDependency]],
    paramsOpt: Option[ScalaParameters],
    maybeRecoverOnError: BuildException => Option[BuildException]
  ): Either[BuildException, Seq[Positioned[(
    CsDependency,
    Option[((Module, VersionConstraint), (URL, Boolean))]
  )]]] =
    val excludeCrossScalaNativeLibs =
      excludeCrossScalaNativeStandardLibraries(paramsOpt.toSeq.flatMap(
        crossScalaNativeStandardLibraries
      ))
    dependencies
      .map(dep =>
        dep.toCs(paramsOpt)
          .map { case Positioned(pos, csDep) =>
            Positioned(pos, (dep.value, excludeCrossScalaNativeLibs(csDep)))
          }
      )
      .map(_.left.map(maybeRecoverOnError))
      .flatMap {
        case Left(Some(e: NoScalaVersionProvidedError)) => Some(Left(e))
        case Left(_)                                    => None
        case Right(depTuple)                            => Some(Right(depTuple))
      }
      .sequence
      .left.map(CompositeBuildException(_))
      .map(positionedDepTupleSeq =>
        positionedDepTupleSeq.map {
          case Positioned(positions, (dep, csDep)) =>
            val maybeUrl = dep.userParams.find(_._1 == "url").flatMap(_._2.map(new URL(_)))
            val fallback = maybeUrl.map(url =>
              (csDep.module -> csDep.versionConstraint) -> (url -> true)
            )
            Positioned(positions, (csDep, fallback))
        }
      )

  def fetchAnyDependencies(
    dependencies: Seq[Positioned[AnyDependency]],
    extraRepositories: Seq[Repository],
    paramsOpt: Option[ScalaParameters],
    logger: Logger,
    cache: FileCache[Task],
    classifiersOpt: Option[Set[String]],
    maybeRecoverOnError: BuildException => Option[BuildException] = e => Some(e),
    toolchain: ScalaToolchain = ScalaToolchain()
  ): Either[BuildException, Fetch.Result] = either {
    val (_, res) = value {
      fetchAnyDependenciesWithResult(
        dependencies,
        extraRepositories,
        paramsOpt,
        logger,
        cache,
        classifiersOpt,
        maybeRecoverOnError,
        toolchain
      )
    }
    res
  }

  private def fetchAnyDependenciesWithResult(
    dependencies: Seq[Positioned[AnyDependency]],
    extraRepositories: Seq[Repository],
    paramsOpt: Option[ScalaParameters],
    logger: Logger,
    cache: FileCache[Task],
    classifiersOpt: Option[Set[String]],
    maybeRecoverOnError: BuildException => Option[BuildException],
    toolchain: ScalaToolchain
  ): Either[BuildException, (coursier.Fetch[Task], coursier.Fetch.Result)] = either {
    val coursierDependenciesWithFallbacks: Seq[Positioned[(
      CsDependency,
      Option[((Module, VersionConstraint), (URL, Boolean))]
    )]] = value {
      coursierDeps(dependencies, paramsOpt, maybeRecoverOnError)
    }

    val coursierDependencies: Seq[Positioned[CsDependency]] =
      coursierDependenciesWithFallbacks.map(_.map(_._1))
    val fallbacks: Map[(Module, VersionConstraint), (URL, Boolean)] =
      coursierDependenciesWithFallbacks.map(_.value)
        .flatMap(_._2)
        .toMap

    value {
      fetchCsDependencies(
        dependencies = coursierDependencies,
        extraRepositories = extraRepositories,
        forceScalaVersionOpt = paramsOpt.map(_.scalaVersion),
        forcedVersions = Nil,
        logger = logger,
        cache = cache,
        classifiersOpt = classifiersOpt,
        fallbacks = fallbacks,
        toolchain = toolchain
      ).left.flatMap(_.maybeRecoverWithDefault(
        (
          fetcher(
            dependencies = coursierDependencies,
            extraRepositories = extraRepositories,
            forceScalaVersionOpt = paramsOpt.map(_.scalaVersion),
            forcedVersions = Nil,
            cache = cache,
            classifiersOpt = classifiersOpt,
            fallbacks = fallbacks,
            toolchain = toolchain
          ),
          Fetch.Result()
        ),
        maybeRecoverOnError
      ))
    }
  }

  private def fetcher(
    dependencies: Seq[Positioned[coursier.Dependency]],
    extraRepositories: Seq[Repository],
    forceScalaVersionOpt: Option[String],
    forcedVersions: Seq[(coursier.Module, VersionConstraint)],
    cache: FileCache[Task],
    classifiersOpt: Option[Set[String]],
    fallbacks: Map[(Module, VersionConstraint), (URL, Boolean)],
    toolchain: ScalaToolchain
  ): coursier.Fetch[Task] = {

    val fallbackRepository            = TemporaryInMemoryRepository(fallbacks)
    val extraRepositoriesWithFallback = extraRepositories :+ fallbackRepository

    val forceScalaVersions = forceScalaVersionOpt match {
      case None     => Nil
      case Some(sv) =>
        val svc                       = VersionConstraint(sv)
        def scalaModule(name: String) =
          Module(Organization(toolchain.organization), ModuleName(name), Map.empty)
        if (sv.startsWith("2."))
          Seq(
            scalaModule("scala-library")  -> svc,
            scalaModule("scala-compiler") -> svc,
            scalaModule("scala-reflect")  -> svc
          )
        else
          // FIXME Shouldn't we force the scala-library version too?
          // (to a 2.13.x version)
          Seq(
            scalaModule("scala3-library_3")         -> svc,
            scalaModule("scala3-compiler_3")        -> svc,
            scalaModule("scala3-interfaces_3")      -> svc,
            scalaModule("scala3-tasty-inspector_3") -> svc,
            scalaModule("tasty-core_3")             -> svc
          )
    }

    val forceVersion        = forceScalaVersions ++ forcedVersions
    val toolchainRewriteOpt = toolchainRewrite(toolchain)

    // FIXME Many parameters that we could allow to customize here
    val defaultResolve = coursier.Resolve()
    val resolve        = defaultResolve
      .copy(
        cache = cache,
        // repository order matters here, since in some cases coursier resolves only the head
        repositories = extraRepositoriesWithFallback ++ defaultResolve.repositories,
        dependencies = rewriteRootDeps(toolchain)(dependencies.map(_.value)),
        mapDependenciesOpt = toolchainRewriteOpt
      )
      .mapResolutionParams(_.addForceVersion0(forceVersion*))

    var fetcher = coursier.Fetch()
      .copy(resolve = resolve)
      .withArtifactsCache(cache)

    for (classifiers <- classifiersOpt) {
      if (classifiers("_"))
        fetcher = fetcher.withMainArtifacts()
      fetcher = fetcher
        .addClassifiers(classifiers.toSeq.filter(_ != "_").map(coursier.Classifier(_))*)
    }
    fetcher
  }

  def compilerDependenciesFor(scalaOrganization: String, scalaVersion: String): Seq[AnyDependency] =
    if scalaVersion.startsWith("3.") then
      Seq(dep"$scalaOrganization::scala3-compiler:$scalaVersion")
    else Seq(dep"$scalaOrganization:scala-compiler:$scalaVersion")

  private def toolchainOf(scalaOrganization: String, resolution: Resolution): ScalaToolchain =
    ScalaToolchain(
      scalaOrganization,
      resolution.orderedDependencies
        .collect {
          case d if d.module.organization.value == scalaOrganization =>
            d.module.name.value -> d.versionConstraint
        }
        .toMap
    )

  def discoverToolchain(
    scalaOrganization: String,
    scalaVersion: String,
    repositories: Seq[Repository],
    logger: Logger,
    cache: FileCache[Task]
  ): Either[BuildException, ScalaToolchain] =
    if scalaOrganization == ScalaOptions.defaultOrganization then
      Right(ScalaToolchain(scalaOrganization))
    else
      fetchAnyDependencies(
        compilerDependenciesFor(scalaOrganization, scalaVersion).map(Positioned.none),
        repositories,
        Some(ScalaParameters(scalaVersion, ScalaVersion.binary(scalaVersion), None)),
        logger,
        cache.withMessage(s"Checking what $scalaOrganization provides"),
        classifiersOpt = None,
        toolchain = ScalaToolchain(scalaOrganization)
      ).map(res => toolchainOf(scalaOrganization, res.resolution))

  def excludeUpstreamToolchain(
    toolchain: ScalaToolchain,
    moduleNames: Set[String]
  )(dependencies: Seq[coursier.Dependency]): Seq[coursier.Dependency] =
    if toolchain.organization == ScalaOptions.defaultOrganization || moduleNames.isEmpty then
      dependencies
    else
      val upstreamToolchain = csCore.MinimizedExclusions:
        moduleNames.map(name => Organization(ScalaOptions.defaultOrganization) -> ModuleName(name))
      dependencies.map: dep =>
        if dep.module.organization.value == toolchain.organization then dep
        else dep.copy(minimizedExclusions = dep.minimizedExclusions.join(upstreamToolchain))

  private val scalaNativeStandardLibraries =
    Seq("nativelib", "clib", "posixlib", "windowslib", "javalib", "auxlib")

  /** The Scala Native standard libraries published for the Scala binary version a Scala Native
    * build doesn't use, which sbt-scala-native excludes from all the dependencies of a project.
    *
    * Libraries published without these exclusions in their POMs (like munit 1.3.7) would otherwise
    * pull in a second, older copy of those libraries, whose native sources then fail to compile.
    */
  private[build] def crossScalaNativeStandardLibraries(
    params: ScalaParameters
  ): Seq[(Organization, ModuleName)] =
    val scalaVersion                                           = params.scalaVersion
    val excludedForScalaVersion: Option[(String, Seq[String])] =
      if scalaVersion.startsWith("3.") then
        // since Scala 3.8, the whole standard library is published for Scala 3
        val scalalib = Option.when(scalaVersion.coursierVersion.isScala38OrNewer)("scalalib")
        Some("2.13" -> (scalaNativeStandardLibraries ++ scalalib))
      else if scalaVersion.startsWith("2.13.") then Some("3" -> scalaNativeStandardLibraries)
      else None
    for
      platform                      <- params.platform.filter(_.startsWith("native")).toSeq
      (otherScalaBinary, libraries) <- excludedForScalaVersion.toSeq
      library                       <- libraries
    yield Organization("org.scala-native") ->
      ModuleName(s"${library}_${platform}_$otherScalaBinary")

  def excludeCrossScalaNativeStandardLibraries(
    libraries: Seq[(Organization, ModuleName)]
  )(dependency: CsDependency): CsDependency =
    if libraries.isEmpty then dependency
    else
      dependency.copy(minimizedExclusions =
        dependency.minimizedExclusions.join(csCore.MinimizedExclusions(libraries.toSet))
      )

  def forkToolchainDependencies(
    toolchain: ScalaToolchain,
    resolution: Resolution
  ): Seq[coursier.Dependency] =
    if toolchain.organization == ScalaOptions.defaultOrganization then Nil
    else
      resolution.orderedDependencies
        .filter(_.module.organization.value == toolchain.organization)
        .distinctBy(_.module)

  private[build] def duplicatedScalaToolchainModules(
    scalaOrganization: String,
    modules: Seq[Module]
  ): Seq[String] =
    if scalaOrganization == ScalaOptions.defaultOrganization then Nil
    else
      val upstream = Organization(ScalaOptions.defaultOrganization)
      val fork     = Organization(scalaOrganization)
      modules.distinct
        .groupBy(_.name)
        .collect:
          case (name, provided)
              if provided.exists(_.organization == fork) &&
              provided.exists(_.organization == upstream) => name.value
        .toSeq
        .sorted

  def rewriteRootDeps(
    toolchain: ScalaToolchain
  )(dependencies: Seq[coursier.Dependency]): Seq[coursier.Dependency] =
    toolchainRewrite(toolchain) match
      case Some(swap) => dependencies.map(swap)
      case None       => dependencies

  def forkedVersionOf(toolchain: ScalaToolchain, moduleName: String): Option[VersionConstraint] =
    if toolchain.organization == ScalaOptions.defaultOrganization then None
    else
      toolchain.providedModules.get(moduleName).orElse {
        if moduleName.startsWith("scala3-library_") then
          toolchain.providedModules.get("scala3-library_3")
        else None
      }

  def forkedModule(toolchain: ScalaToolchain, module: Module): Option[(Module, VersionConstraint)] =
    if module.organization.value != ScalaOptions.defaultOrganization ||
      module.attributes.nonEmpty
    then None
    else
      forkedVersionOf(toolchain, module.name.value).map { version =>
        module.copy(organization = Organization(toolchain.organization)) -> version
      }

  /** Repositories to fetch the compiler bridge of `scalaVersion` from.
    *
    * Extra repositories are tried before the default ones, so the Scala 3 nightly repository is
    * only added for nightlies: the bridges of the other versions are on Maven Central, and asking
    * the nightly repository first makes their builds fail whenever it is unreachable or slow.
    */
  private[build] def bridgeRepositories(
    scalaVersion: String,
    extraRepositories: Seq[Repository]
  ): Seq[Repository] =
    if ScalaVersionUtil.isScala3Nightly(scalaVersion) then
      (extraRepositories :+ RepositoryUtils.scala3NightlyRepository).distinct
    else extraRepositories

  private[build] def toolchainRewrite(
    toolchain: ScalaToolchain
  ): Option[coursier.Dependency => coursier.Dependency] =
    if toolchain.organization == ScalaOptions.defaultOrganization ||
      toolchain.providedModules.isEmpty
    then None
    else
      Some: dep =>
        forkedModule(toolchain, dep.module) match
          case Some((forkModule, forkVersion)) =>
            dep.copy(module = forkModule, versionConstraint = forkVersion)
          case None => dep

  /** Runs `fetch`, and if it fails, runs it again with the cache refreshed (TTL 0).
    *
    * Version ranges (like `1.23.0+`) are resolved from cached version listings, which can predate
    * the release of the version needed, until the cache TTL (24h by default) expires.
    */
  def withCacheRefreshOnFailure[E, T](cache: FileCache[Task], logger: Logger)(
    fetch: FileCache[Task] => Either[E, T]
  ): Either[E, T] =
    fetch(cache).left.flatMap { _ =>
      logger.debug("Fetching failed, trying again with a refreshed cache")
      fetch(cache.withTtl(0.seconds))
    }

  def fetchCsDependencies(
    dependencies: Seq[Positioned[coursier.Dependency]],
    extraRepositories: Seq[Repository],
    forceScalaVersionOpt: Option[String],
    forcedVersions: Seq[(coursier.Module, VersionConstraint)],
    logger: Logger,
    cache: FileCache[Task],
    classifiersOpt: Option[Set[String]],
    fallbacks: Map[(Module, VersionConstraint), (URL, Boolean)] = Map.empty,
    toolchain: ScalaToolchain = ScalaToolchain()
  ): Either[BuildException, (coursier.Fetch[Task], coursier.Fetch.Result)] = either {
    logger.debug {
      s"Fetching ${dependencies.map(_.value)}" +
        (if (extraRepositories.isEmpty) "" else s", adding $extraRepositories")
    }

    val fetcher0 = fetcher(
      dependencies = dependencies,
      extraRepositories = extraRepositories,
      forceScalaVersionOpt = forceScalaVersionOpt,
      forcedVersions = forcedVersions,
      cache = cache,
      classifiersOpt = classifiersOpt,
      fallbacks = fallbacks,
      toolchain = toolchain
    )

    val res = cache.logger.use {
      fetcher0.eitherResult()
    }
    value {
      res.left.map {
        case ex: ResolutionError.Several =>
          CompositeBuildException(
            ex.errors.map(toFetchingDependenciesError(dependencies, _))
          )
        case ex: ResolutionError.Simple =>
          toFetchingDependenciesError(dependencies, ex)
        case ex => new FetchingDependenciesError(ex, dependencies.flatMap(_.positions))
      }.map((fetcher0, _))
    }
  }

  def toFetchingDependenciesError(
    dependencies: Seq[Positioned[coursier.Dependency]],
    resolutionError: coursier.error.ResolutionError.Simple
  ) = resolutionError match {
    case ex: ResolutionError.CantDownloadModule
        if ex.module.name.value == s"${Constants.toolkitName}_2.12" ||
        ex.module.name
          .value == s"${Constants.toolkitTestName}_2.12" =>
      val errorPositions = dependencies.collect {
        case Positioned(pos, dep)
            if ex.module == dep.module => pos
      }.flatten
      new ToolkitVersionError(
        "Toolkits do not support Scala 2.12",
        errorPositions
      )
    case ex: ResolutionError.CantDownloadModule =>
      val errorPositions = dependencies.collect {
        case Positioned(pos, dep)
            if ex.module == dep.module => pos
      }.flatten
      new FetchingDependenciesError(ex, errorPositions)
    case ex => new FetchingDependenciesError(ex, dependencies.flatMap(_.positions))
  }
}
