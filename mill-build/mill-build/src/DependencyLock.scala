package millbuild.dependencylock

import coursier.params.ResolutionParams
import coursier.{BomDependency, Dependency}
import mill.*
import mill.api.{BuildCtx, BuildInfo, Discover, ExternalModule, ModuleRef, PathRef, TaskCtx}
import mill.javalib.classgraph.ClassgraphWorkerModule
import mill.javalib.api.JvmWorkerUtil
import mill.javalib.{CoursierModule, Dep, DepSyntax, JavaModule, JvmWorkerModule}
import mill.scalalib.ScalaModule

import java.util.concurrent.{ConcurrentHashMap, Executors}

import scala.concurrent.duration.Duration
import scala.concurrent.{Await, ExecutionContext, Future}

import DependencyLockFile.{Artifacts, Hashes, Problem}

/** Pins the artifacts the build depends on: `project/dependencies.lock` lists every artifact
  * resolved by the modules of the build and by its meta-build (the Mill plugins, and the libraries
  * of Mill itself), with its SHA-1 and SHA-256 hashes.
  *
  * We resolve from Maven Central, and from a mirror of it when it fails us (see
  * `googleMavenCentralMirror` in project/deps/package.mill). The lock file is how we know that we
  * get the same artifacts either way:
  *   - whenever a module resolves dependencies (see [[DependencyLockModule]]), it fails unless the
  *     artifacts are in the lock file, with its hashes,
  *   - `dependencyLock.check` checks that the resolved artifacts are exactly the ones of the lock
  *     file,
  *   - `dependencyLock.verify` checks the lock file against the SHA-1 checksums Maven Central
  *     publishes,
  *   - `dependencyLock.write` writes the lock file, to run (then verify) when changing
  *     dependencies. It needs `DEPENDENCY_LOCK_WRITE=true` in the environment, which is what lets
  *     artifacts which are not pinned yet be resolved.
  *
  * SHA-1 is the one checksum Maven Central publishes for every artifact, SHA-256 is the stronger
  * pin.
  *
  * The logic is in [[DependencyLockFile]], this is its Mill side. Both are compiled twice: by the
  * meta-build of the meta-build (as its sources), for the meta-build to check its own dependencies,
  * and by the meta-build (see mill-build/build.mill), for the build.
  */
object DependencyLock {

  /** Keep in sync with `googleMavenCentralMirror` in project/deps/package.mill */
  val googleMavenCentralMirror = "https://maven-central.storage-download.googleapis.com/maven2"

  /** The environment variable to set to `true` to resolve artifacts which are not pinned yet */
  val writeEnvVar = "DEPENDENCY_LOCK_WRITE"

  /** The resource of the meta-build listing the files it resolved, for the build to pin them */
  val metaBuildResource = "dependency-lock-meta-build.txt"

  def lockFile: os.Path = BuildCtx.workspaceRoot / "project" / "dependencies.lock"

  private def lockFileName = lockFile.relativeTo(BuildCtx.workspaceRoot).toString

  /** The default cache of coursier, which Mill resolves to */
  private lazy val coursierCache = coursier.cache.CacheDefaults.location.toPath

  /** The id of the artifact coursier downloaded to `file`, if it did */
  def artifactId(file: os.Path): Option[String] =
    DependencyLockFile.artifactId(
      coursierCache,
      Seq(DependencyLockFile.mavenCentral, googleMavenCentralMirror),
      file.toNIO
    )

  /** The hashes of the files we already hashed, as modules share most of their dependencies */
  private val hashesCache = new ConcurrentHashMap[(os.Path, Long, Long), Hashes]

  private def hashes(file: os.Path): Hashes =
    hashesCache.computeIfAbsent(
      (file, os.mtime(file), os.size(file)),
      _ => DependencyLockFile.hashes(file.toNIO)
    )

  private val lockedCache = new ConcurrentHashMap[(os.Path, Long, Long), Artifacts]

  /** The artifacts of the lock file, none if it doesn't exist yet */
  def locked(): Artifacts = BuildCtx.withFilesystemCheckerDisabled {
    val file = lockFile
    if os.exists(file) then
      lockedCache.computeIfAbsent(
        (file, os.mtime(file), os.size(file)),
        _ =>
          DependencyLockFile.parse(os.read(file))
            .fold(error => sys.error(s"$lockFileName: $error"), identity)
      )
    else Map.empty
  }

  def isWriting(env: Map[String, String]): Boolean = env.get(writeEnvVar).contains("true")

  /** The artifacts of coursier among `files`, with their file */
  def artifactFiles(files: Seq[os.Path]): Map[String, os.Path] =
    files.flatMap(file => artifactId(file).filter(_ => os.isFile(file)).map(_ -> file)).toMap

  def message(description: String, artifacts: Seq[String]): String =
    artifacts.mkString(s"$description (see `DependencyLock`, $lockFileName):\n  ", "\n  ", "")

  /** Fails if artifacts among `files` don't have the hashes of the lock file, or are not in it
    * (unless `allowNotPinned`, or we are writing the lock file).
    *
    * @param allowedNotPinned
    *   the ids of artifacts which only get a warning when they are not in the lock file
    */
  def checkResolved(
    files: Seq[os.Path],
    allowNotPinned: Boolean = false,
    allowedNotPinned: Set[String] = Set.empty
  )(using ctx: TaskCtx): Unit =
    BuildCtx.withFilesystemCheckerDisabled {
      val pinned     = locked()
      val resolved   = artifactFiles(files)
      val mismatches =
        DependencyLockFile.mismatches(pinned, resolved.view.mapValues(hashes).toMap)
      if mismatches.nonEmpty then
        ctx.fail(message(
          DependencyLockFile.mismatchDescription,
          mismatches.map(id => s"$id (${resolved(id)})")
        ))
      val (allowed, notPinned) =
        DependencyLockFile.notPinned(pinned, resolved.keys).partition(allowedNotPinned)
      if notPinned.nonEmpty && !allowNotPinned && !isWriting(ctx.env) then
        ctx.fail(message(DependencyLockFile.notPinnedDescription, notPinned))
      if allowed.nonEmpty && !allowNotPinned then
        ctx.log.warn(message(DependencyLockFile.allowedNotPinnedDescription, allowed))
    }

  /** Checks artifacts which were fetched by other means than the resolver of a module (e.g. by the
    * coursier CLI): like the ones it resolves, they have to be pinned in the lock file.
    */
  def checkFetched(files: Seq[os.Path])(using ctx: TaskCtx): Unit = {
    val notInCache = files.filter(artifactId(_).isEmpty)
    if notInCache.nonEmpty then
      ctx.fail(notInCache.mkString(
        s"Not in the cache of coursier ($coursierCache), so can't be checked against $lockFileName:\n  ",
        "\n  ",
        ""
      ))
    checkResolved(files)
  }

  /** A resolver which only gives artifacts which are pinned in the lock file, with its hashes.
    *
    * Source JARs don't have to be pinned, as they are for IDEs, and nothing of them gets run. The
    * exception is the sources of the compiler bridges of Scala 2, which Zinc compiles: those are
    * pinned (see [[DependencyLockModule.dependencyLockClasspaths]]), and the ones which are pinned
    * have to have the hashes of the lock file.
    */
  final class Resolver(
    underlying: CoursierModule.Resolver,
    allowedNotPinned: Set[String] = Set.empty
  ) extends CoursierModule.Resolver(
        repositories = Nil,
        bind = _ => sys.error("Not used, resolution is delegated"),
        offline = false,
        checkGradleModules = false
      ) {
    override def classpath[T: CoursierModule.Resolvable](
      deps: IterableOnce[T],
      sources: Boolean,
      artifactTypes: Option[Set[coursier.Type]],
      resolutionParamsMapOpt: Option[ResolutionParams => ResolutionParams],
      mapDependencies: Option[Dependency => Dependency],
      boms: IterableOnce[BomDependency]
    )(using ctx: TaskCtx): Seq[PathRef] = {
      val result = underlying.classpath(
        deps,
        sources,
        artifactTypes,
        resolutionParamsMapOpt,
        mapDependencies,
        boms
      )
      checkResolved(result.map(_.path), allowNotPinned = sources, allowedNotPinned)
      result
    }

    override def resolution[T: CoursierModule.Resolvable](
      deps: IterableOnce[T],
      boms: IterableOnce[BomDependency]
    )(using ctx: TaskCtx): coursier.core.Resolution = underlying.resolution(deps, boms)

    override def fetchArtifacts[T: CoursierModule.Resolvable](
      deps: IterableOnce[T],
      sources: Boolean
    )(implicit ctx: TaskCtx): coursier.Fetch.Result = {
      val result = underlying.fetchArtifacts(deps, sources)
      checkResolved(result.files.map(os.Path(_)), allowNotPinned = sources, allowedNotPinned)
      result
    }

    override def artifacts[T: CoursierModule.Resolvable](
      deps: IterableOnce[T],
      sources: Boolean,
      artifactTypes: Option[Set[coursier.Type]]
    )(using ctx: TaskCtx): coursier.Artifacts.Result = {
      val result = underlying.artifacts(deps, sources, artifactTypes)
      checkResolved(result.files.map(os.Path(_)), allowNotPinned = sources, allowedNotPinned)
      result
    }
  }

  /** The Zinc worker of the modules of the build, whose own dependencies (and the compiler bridges
    * it resolves) are pinned as well
    */
  object JvmWorker extends ExternalModule with JvmWorkerModule with DependencyLockModule {
    lazy val millDiscover = Discover[this.type]

    /** The workers which modules of Mill itself (`SemanticDbJavaModule`, `AssemblyModule`,
      * `SonatypeCentralPublishModule`) resolve on their own, without checking them: they are pinned
      * as well, for `dependencyLock.check` to check them.
      */
    def millWorkersClasspath: T[Seq[PathRef]] = Task {
      val workers = Seq("scalameta-worker", "jarjarabrams-worker", "pgp-worker", "maven-worker")
      defaultResolver().classpath(
        workers.map(worker =>
          mvn"com.lihaoyi:mill-libs-javalib-${worker}_3:${BuildInfo.millVersion}"
        )
      )
    }
    override def dependencyLockExtraClasspaths: Task[Seq[PathRef]] =
      Task.Anon(super.dependencyLockExtraClasspaths() ++ millWorkersClasspath())
  }

  object ClassgraphWorker extends ExternalModule with ClassgraphWorkerModule
      with DependencyLockModule {
    lazy val millDiscover = Discover[this.type]
  }

  /** The artifacts of coursier among `files`, with their hashes */
  def resolvedArtifacts(files: Seq[os.Path]): Artifacts =
    BuildCtx.withFilesystemCheckerDisabled {
      artifactFiles(files).view.mapValues(hashes).toMap
    }

  /** The files the meta-build resolved, which it lists in one of its resources */
  def metaBuildFiles(classLoader: ClassLoader): Seq[os.Path] =
    Option(classLoader.getResourceAsStream(metaBuildResource)) match {
      case Some(stream) =>
        try String(stream.readAllBytes(), "UTF-8").linesIterator.filter(_.nonEmpty).map(os.Path(_))
            .toSeq
        finally stream.close()
      case None => sys.error(s"$metaBuildResource not found, the meta-build should generate it")
    }

  def failOn(problems: Seq[Problem])(using ctx: TaskCtx): Unit =
    for Problem(description, artifacts) <- problems.headOption do
      ctx.fail(message(description, artifacts))
}

/** A module whose dependencies are pinned: it fails to resolve artifacts which are not in the lock
  * file, or don't have its hashes (see [[DependencyLock]]).
  *
  * Every module of the build has to be one (which `dependencyLock.check` checks).
  */
trait DependencyLockModule extends CoursierModule {
  override def millResolver: Task[CoursierModule.Resolver] = {
    val underlying = super.millResolver
    Task.Anon(new DependencyLock.Resolver(underlying(), dependencyLockAllowedNotPinned()))
  }

  override def defaultResolver: Task[CoursierModule.Resolver] = {
    val underlying = uncheckedDefaultResolver
    Task.Anon(new DependencyLock.Resolver(underlying(), dependencyLockAllowedNotPinned()))
  }

  /** The resolver of the module without the checks, for [[dependencyLockAllowedNotPinned]] */
  protected def uncheckedDefaultResolver: Task[CoursierModule.Resolver] = super.defaultResolver

  /** The ids of the artifacts this module only warns about when they are not in the lock file,
    * rather than failing to resolve them: none, but for what `--import` adds to the meta-build (see
    * mill-build/build.mill).
    */
  def dependencyLockAllowedNotPinned: Task[Set[String]] = Task.Anon(Set.empty[String])

  /** More of what this module resolves, when [[dependencyLockClasspaths]] doesn't know of it */
  def dependencyLockExtraClasspaths: Task[Seq[PathRef]] = Task.Anon(Seq.empty[PathRef])

  /** All that this module may resolve, for the lock file to pin it.
    *
    * A task of the module failing on artifacts which `dependencyLock.write` doesn't pin means that
    * what it resolves is missing here.
    *
    * It can't depend on commands (like `prepareOffline`): the meta-build needs it to load the
    * build, which Mill never gets done with when that takes running a command.
    */
  def dependencyLockClasspaths: Task[Seq[PathRef]] =
    Task.Anon(dependencyLockExtraClasspaths().distinct)
}

/** A Java or Scala module whose dependencies are pinned, the ones of its workers included */
trait DependencyLockJavaModule extends JavaModule with DependencyLockModule {
  override def jvmWorker: ModuleRef[JvmWorkerModule] = ModuleRef(DependencyLock.JvmWorker)
  override def classgraphWorkerModule: ModuleRef[ClassgraphWorkerModule] =
    ModuleRef(DependencyLock.ClassgraphWorker)

  override def dependencyLockClasspaths: Task[Seq[PathRef]] = {
    val module = this
    val scala  = module match {
      case module: ScalaModule =>
        Task.Anon {
          val scalaVersion = module.scalaVersion()
          // what the Zinc worker resolves when it compiles the module, see
          // `JvmWorkerModule.scalaCompilerBridgeJarV2`
          val scalaOrganization = JvmWorkerUtil.scalaOrganization(scalaVersion)
          val (bridgeDep, _, _) =
            JvmWorkerUtil.scalaCompilerBridgeDep(scalaVersion, scalaOrganization)
          val bridgeIsCompiled = JvmWorkerUtil.isBinaryBridgeAvailable(scalaVersion)
          val resolver         = module.defaultResolver()
          val bridge           = resolver.classpath(
            Seq(Dep.parse(bridgeDep).bindDep("", "", "")),
            sources = !bridgeIsCompiled,
            resolutionParamsMapOpt = Some(_.withScalaVersion(scalaVersion))
          )
          val compilerInterface =
            if bridgeIsCompiled then Nil
            else
              module.jvmWorker().compilerInterfaceClasspath(
                scalaVersion,
                scalaOrganization,
                resolver
              )
          bridge ++ compilerInterface ++
            module.scalaCompilerClasspath() ++
            module.scalacPluginClasspath() ++
            module.scalaConsoleClasspath() ++
            module.scalaDocClasspath() ++
            module.scalaDocPluginClasspath()
        }
      case _ => Task.Anon(Seq.empty[PathRef])
    }
    Task.Anon {
      val java = resolvedMvnDeps() ++
        resolvedRunMvnDeps() ++
        annotationProcessorsResolvedMvnDeps() ++
        resolvedSemanticDbJavaPluginMvnDeps() ++
        semanticDbPluginClasspath() ++
        jvmWorker().classpath() ++
        jvmWorker().scalalibClasspath() ++
        jvmWorker().testrunnerEntrypointClasspath() ++
        jvmWorker().backgroundWrapperClasspath() ++
        classgraphWorkerModule().classgraphWorkerClasspath()
      (java ++ scala() ++ dependencyLockExtraClasspaths()).distinct
    }
  }
}

/** The tasks of the dependency lock, see [[DependencyLock]] */
trait DependencyLockTasks extends Module {

  /** All the modules of the build */
  def buildModules: Seq[Module]

  private def lockedModules: Seq[DependencyLockModule] =
    (buildModules ++ Seq(DependencyLock.JvmWorker, DependencyLock.ClassgraphWorker))
      .collect { case module: DependencyLockModule => module }

  /** The modules of the build which resolve dependencies without checking them, which is a bug */
  private def notLockedModules: Seq[String] = buildModules.collect {
    case module: CoursierModule if !module.isInstanceOf[DependencyLockModule] => module.toString
    case module: JavaModule
        if module.jvmWorker() != DependencyLock.JvmWorker ||
        module.classgraphWorkerModule() != DependencyLock.ClassgraphWorker =>
      s"$module (its workers)"
  }

  /** The artifacts resolved by all the modules of the build, and by its meta-build */
  private def resolved: Task[Artifacts] = {
    val classpaths = Task.sequence(lockedModules.map(_.dependencyLockClasspaths))
    Task.Anon {
      if notLockedModules.nonEmpty then
        Task.fail(
          notLockedModules.mkString(
            "Modules whose dependencies are not pinned, make them `DependencyLockJavaModule`s:\n  ",
            "\n  ",
            ""
          )
        )
      val files = classpaths().flatten.map(_.path) ++
        DependencyLock.metaBuildFiles(getClass.getClassLoader)
      DependencyLock.resolvedArtifacts(files.distinct)
    }
  }

  /** Writes the lock file from the resolved artifacts. Needs `DEPENDENCY_LOCK_WRITE=true`. */
  def write(): Command[Unit] = Task.Command {
    if !DependencyLock.isWriting(Task.env) then
      Task.fail(s"Run it as `${DependencyLockFile.writeCommand}`")
    val artifacts = resolved()
    BuildCtx.withFilesystemCheckerDisabled {
      os.write.over(DependencyLock.lockFile, DependencyLockFile.format(artifacts))
    }
    Task.log.info(s"Wrote the hashes of ${artifacts.size} artifacts to ${DependencyLock.lockFile}")
  }

  /** Checks that the resolved artifacts are exactly the ones of the lock file */
  def check(): Command[Unit] = Task.Command {
    val artifacts = resolved()
    DependencyLock.failOn(DependencyLockFile.check(DependencyLock.locked(), artifacts))
    Task.log.info(
      s"The ${artifacts.size} artifacts we depend on are the ones of ${DependencyLock.lockFile}"
    )
  }

  /** Checks the lock file against the SHA-1 checksums published on Maven Central.
    *
    * @param since
    *   a git revision: only check the artifacts the lock file doesn't pin, or pins with other
    *   hashes, in that revision
    */
  def verify(since: Option[String] = None): Command[Unit] = Task.Command {
    val comments = "+https://github.com/VirtusLab/scala-cli" +:
      (if Task.env.contains("CI") then Seq("ci") else Nil)
    val userAgent = s"Scala-CLI (${comments.mkString("; ")}) dependency lock"
    val locked    = DependencyLock.locked()
    val previous  = since.fold[Artifacts](Map.empty) { revision =>
      val lockFile = DependencyLock.lockFile.relativeTo(BuildCtx.workspaceRoot)
      val shown    = os.proc("git", "show", s"$revision:$lockFile")
        .call(cwd = BuildCtx.workspaceRoot, check = false, stderr = os.Pipe)
      if shown.exitCode == 0 then
        DependencyLockFile.parse(shown.out.text()).getOrElse(Map.empty)
      else Map.empty
    }
    val toVerify              = locked.filterNot((id, hashes) => previous.get(id).contains(hashes))
    val (central, notCentral) =
      toVerify.partition((id, _) => DependencyLockFile.isInMavenCentral(id))
    val log           = Task.log
    val publishedSha1 = DependencyLockFile.publishedSha1(
      DependencyLockFile.mavenCentral,
      // Maven Central asks tools to identify themselves, see `csUserAgent`
      userAgent = Some(userAgent),
      retries = 5,
      retryDelayMillis = 60000,
      onRetry = log.warn(_)
    )
    val executor  = Executors.newFixedThreadPool(4)
    val published =
      try {
        given ExecutionContext = ExecutionContext.fromExecutor(executor)
        val requests           = central.keys.toSeq.map(id => Future(id -> publishedSha1(id)))
        Await.result(Future.sequence(requests), Duration.Inf).toMap
      }
      finally executor.shutdown()
    DependencyLock.failOn(DependencyLockFile.verify(central, published))
    if notCentral.nonEmpty then
      log.warn(DependencyLock.message(
        "Artifacts which are not from Maven Central, whose hashes can't be checked against it",
        notCentral.keys.toSeq.sorted
      ))
    log.info(
      s"${central.size} artifacts of ${DependencyLock.lockFile} have the SHA-1 Maven Central publishes"
    )
  }
}
