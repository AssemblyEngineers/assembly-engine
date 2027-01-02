package org.assemblyengine.build;

import com.diffplug.gradle.spotless.SpotlessExtension;
import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import net.ltgt.gradle.errorprone.CheckSeverity;
import net.ltgt.gradle.errorprone.ErrorProneOptions;
import org.assemblyengine.build.api.PublishedApiCheck;
import org.assemblyengine.build.api.RecordPublishedApi;
import org.assemblyengine.build.modules.ModuleTableCheck;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ProjectDependency;
import org.gradle.api.artifacts.VersionCatalog;
import org.gradle.api.artifacts.VersionCatalogsExtension;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.artifacts.result.ResolvedDependencyResult;
import org.gradle.api.plugins.ExtensionAware;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository;
import org.gradle.api.tasks.ClasspathNormalizer;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.TestDescriptor;
import org.gradle.api.tasks.testing.TestListener;
import org.gradle.api.tasks.testing.TestResult;
import org.gradle.api.tasks.testing.logging.TestExceptionFormat;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.jvm.toolchain.JavaToolchainService;
import org.gradle.process.CommandLineArgumentProvider;
import org.gradle.testing.jacoco.tasks.JacocoReport;

/// The convention every engine module applies: the Java 25 compiler targeting the module's level,
/// the compile-time gates, the Eclipse compiler check of every source set, the formatter, JUnit, a
/// conformance test source set, the module table check and, for a published module, the check of
/// its API against the published one.
public final class AssemblyJavaPlugin implements Plugin<Project> {
  private static final String BASE_PACKAGE = "org.assemblyengine";
  private static final int COMPILER_LEVEL = 25;

  @Override
  public void apply(Project project) {
    project.getPluginManager().apply("java-library");
    project.getPluginManager().apply("jacoco");
    project.getPluginManager().apply("net.ltgt.errorprone");
    project.getPluginManager().apply("com.diffplug.spotless");

    var settings = project.getExtensions().create("assembly", AssemblyExtension.class);
    settings.getJavaLevel().convention(COMPILER_LEVEL);
    settings.getVersionModule().convention(false);

    VersionCatalog libs =
        project.getExtensions().getByType(VersionCatalogsExtension.class).named("libs");

    project
        .getExtensions()
        .getByType(JavaPluginExtension.class)
        .getToolchain()
        .getLanguageVersion()
        .set(JavaLanguageVersion.of(COMPILER_LEVEL));

    addDependencies(project, libs);

    createConformanceSuite(project);
    configureCoverage(project);

    configureFormatting(project, libs);

    project.afterEvaluate(evaluated -> {
      configureCompilation(project, settings);
      registerEclipseDiagnostics(project);
      configureTests(project, settings);
      registerModuleTableCheck(project, settings);
    });
    // Every module that can be published gets these checks, without having to ask for them.
    project
        .getPluginManager()
        .withPlugin("maven-publish", _ -> registerPublishedApiChecks(project));
  }

  private static void registerPublishedApiChecks(Project project) {
    var tasks = project.getTasks();
    var record = project.getLayout().getProjectDirectory().file("published-api.txt");
    var classes =
        tasks.named("compileJava", JavaCompile.class).flatMap(JavaCompile::getDestinationDirectory);
    Provider<String> version = project.provider(() -> project.getVersion().toString());

    tasks
        .withType(PublishedApiCheck.class)
        .configureEach(check -> {
          check.setGroup("verification");
          check.getClasses().set(classes);
          check.getRecord().from(record);
          check.getModule().set(project.getName());
          check.getModuleVersion().set(version);
        });
    var published =
        tasks.register(
            "publishedApiCheck",
            PublishedApiCheck.class,
            check -> {
              check.setDescription("Fails when the API differs from the one this version has.");
              check.getPublishing().set(false);
            });
    tasks.named("check", check -> check.dependsOn(published));

    var recorded =
        tasks.register(
            "recordedApiCheck",
            PublishedApiCheck.class,
            check -> {
              check.setDescription("Fails when the version to publish is not recorded.");
              check.getPublishing().set(true);
            });
    // A local repository is for trying a version out, so it takes one that is not recorded.
    tasks
        .withType(PublishToMavenRepository.class)
        .configureEach(publish ->
            publish.dependsOn(
                project.provider(() ->
                    "file".equals(publish.getRepository().getUrl().getScheme())
                        ? List.of()
                        : List.of(recorded))));

    tasks.register(
        "recordPublishedApi",
        RecordPublishedApi.class,
        task -> {
          task.setGroup("publishing");
          task.setDescription("Records the API of the version that is published next.");
          task.getClasses().set(classes);
          task.getRecord().set(record);
          task.getModuleVersion().set(version);
        });
  }

  private static void addDependencies(Project project, VersionCatalog libs) {
    var deps = project.getDependencies();
    deps.add("errorprone", libs.findLibrary("errorprone-core").orElseThrow());
    deps.add("errorprone", libs.findLibrary("nullaway").orElseThrow());
    deps.add("errorprone", "org.assemblyengine:gate-checks");
    deps.add("compileOnly", libs.findLibrary("jspecify").orElseThrow());
    deps.add("testImplementation", deps.platform(libs.findLibrary("junit-bom").orElseThrow()));
    deps.add("testImplementation", libs.findLibrary("junit-jupiter").orElseThrow());
    deps.add("testRuntimeOnly", libs.findLibrary("junit-launcher").orElseThrow());
  }

  // Conformance tests live in their own tree so the code owners can protect it, and run with
  // the unit tests under `check`.
  private static void createConformanceSuite(Project project) {
    SourceSetContainer sourceSets = project.getExtensions().getByType(SourceSetContainer.class);
    SourceSet main = sourceSets.getByName("main");
    SourceSet conformance = sourceSets.create("conformance");
    var configurations = project.getConfigurations();

    conformance.setCompileClasspath(conformance.getCompileClasspath().plus(main.getOutput()));
    conformance.setRuntimeClasspath(conformance.getRuntimeClasspath().plus(main.getOutput()));
    configurations
        .getByName("conformanceImplementation")
        .extendsFrom(
            configurations.getByName("implementation"),
            configurations.getByName("testImplementation"));
    configurations
        .getByName("conformanceRuntimeOnly")
        .extendsFrom(
            configurations.getByName("runtimeOnly"), configurations.getByName("testRuntimeOnly"));
    configurations
        .getByName("conformanceCompileOnly")
        .extendsFrom(configurations.getByName("compileOnly"));
    configurations
        .getByName("conformanceAnnotationProcessor")
        .extendsFrom(configurations.getByName("errorprone"));

    TaskProvider<Test> task =
        project
            .getTasks()
            .register(
                "conformance",
                Test.class,
                test -> {
                  test.setGroup("verification");
                  test.setDescription("Runs the conformance tests under src/conformance.");
                  test.setTestClassesDirs(conformance.getOutput().getClassesDirs());
                  test.setClasspath(conformance.getRuntimeClasspath());
                  test.useJUnitPlatform();
                });

    project.getTasks().named("check", check -> check.dependsOn(task));
  }

  private static void configureFormatting(Project project, VersionCatalog libs) {
    String version = libs.findVersion("googleJavaFormat").orElseThrow().getRequiredVersion();
    project
        .getExtensions()
        .getByType(SpotlessExtension.class)
        .java(java -> {
          java.target("src/**/*.java");
          java.googleJavaFormat(version);
          java.endWithNewline();
        });
  }

  private static void configureCoverage(Project project) {
    var tests = project.getTasks().named("test", Test.class);
    var conformance = project.getTasks().named("conformance", Test.class);
    project
        .getTasks()
        .named(
            "jacocoTestReport",
            JacocoReport.class,
            report -> {
              report.dependsOn(tests, conformance);
              report.executionData(tests.get(), conformance.get());
              report.getReports().getXml().getRequired().set(true);
              report.getReports().getHtml().getRequired().set(true);
            });
  }

  private static void configureCompilation(Project project, AssemblyExtension settings) {
    boolean versionModule = settings.getVersionModule().get();
    int level = settings.getJavaLevel().get();

    project
        .getTasks()
        .withType(JavaCompile.class)
        .configureEach(compile -> {
          boolean main = compile.getName().equals("compileJava");
          compile.getOptions().getRelease().set(level);

          compile
              .getOptions()
              .getCompilerArgs()
              .addAll(List.of("-Xlint:all", "-Werror", "-Xdoclint:all,-missing"));
          configureErrorProne(compile.getOptions(), main, versionModule);
        });
  }

  // Which gates apply where: documentation, switch, and instanceof rules everywhere, the
  // failure and determinism rules on main source of the engine side, null safety, record
  // collection ownership and the absence of requirement ids in text on all main source.
  private static void configureErrorProne(
      org.gradle.api.tasks.compile.CompileOptions options, boolean main, boolean versionModule) {
    var errorprone = ((ExtensionAware) options).getExtensions().getByType(ErrorProneOptions.class);
    errorprone.getDisableWarningsInGeneratedCode().set(true);
    errorprone.check("MissingCasesInEnumSwitch", CheckSeverity.ERROR);
    errorprone.error(
        "DefaultOnClosedSwitch", "BlockDocComment", "MissingTypeDoc", "OptionalPosition");
    errorprone.error("PatternMatchingInstanceof");
    errorprone.error("StatementSwitchToExpressionSwitch");
    if (!main) {
      // Tests may catch broadly, read the clock, leave small helpers undocumented and name the
      // requirement a case verifies.
      errorprone.disable(
          "BroadCatch",
          "SwallowedException",
          "OrElseOnExceptionPath",
          "MissingMethodDoc",
          "ForbiddenApi",
          "NullAway",
          "RecordCollectionCopy",
          "BooleanParameterDeclaration",
          "RequirementIdLiteral");
      return;
    }

    errorprone.error(
        "BroadCatch",
        "SwallowedException",
        "OrElseOnExceptionPath",
        "MissingMethodDoc",
        "RecordCollectionCopy",
        "BooleanParameterDeclaration",
        "RequirementIdLiteral");

    if (versionModule) {
      errorprone.disable("ForbiddenApi");
    } else {
      errorprone.error("ForbiddenApi");
    }

    errorprone.check("NullAway", CheckSeverity.ERROR);
    errorprone.option("NullAway:AnnotatedPackages", BASE_PACKAGE);
    errorprone.option("NullAway:JSpecifyMode", "true");
    errorprone.option("NullAway:CheckOptionalEmptiness", "true");
    errorprone.option("NullAway:CheckContracts", "true");
    errorprone.option("NullAway:ExhaustiveOverride", "true");
    // Picocli sets these fields from the command line by reflection after construction, and a
    // command of cli runs only once its line has parsed, with every required option and id bound.
    errorprone.option(
        "NullAway:ExcludedFieldAnnotations",
        "picocli.CommandLine.Option,picocli.CommandLine.Parameters");
  }

  // The editor's Java server compiles every source set with the Eclipse compiler under the
  // repository's preferences, and none of javac's gates see what it reports. One task per source
  // set
  // runs that compiler over the same sources and classpath as the javac task, so a problem the
  // editor shows fails the build.
  private static void registerEclipseDiagnostics(Project project) {
    var preferences = project.getRootProject().file("../.vscode/java.prefs");
    var sourceSets = project.getExtensions().getByType(SourceSetContainer.class);
    var tasks = new ArrayList<TaskProvider<EclipseDiagnosticsCheck>>();

    // The editor picks the null annotations once per project, from the classpath of the main
    // sources, so every source set reads that classpath for them.
    var main = sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME);
    var mainClasspath =
        project
            .getTasks()
            .named(main.getCompileJavaTaskName(), JavaCompile.class)
            .map(JavaCompile::getClasspath);

    for (SourceSet sourceSet : sourceSets) {
      var compile = project.getTasks().named(sourceSet.getCompileJavaTaskName(), JavaCompile.class);
      tasks.add(
          project
              .getTasks()
              .register(
                  sourceSet.getTaskName("ecj", "java"),
                  EclipseDiagnosticsCheck.class,
                  task -> {
                    describeEclipseDiagnostics(task, sourceSet, preferences);
                    task.getSources().from(sourceSet.getJava());
                    task.getClasspath().from(compile.map(JavaCompile::getClasspath));
                    task.getAnnotationClasspath().from(mainClasspath);
                    task.getRelease()
                        .set(compile.flatMap(javac -> javac.getOptions().getRelease()));
                    task.getModular().set(project.provider(() -> hasModuleInfo(sourceSet)));
                    task.dependsOn(compile);
                    PassStamp.declare(task);
                  }));
    }

    var all =
        project
            .getTasks()
            .register(
                "ecjCheck",
                task -> {
                  task.setGroup("verification");
                  task.setDescription(
                      "Compiles every source set with the Eclipse compiler under .vscode/java.prefs.");
                  task.dependsOn(tasks);
                });
    project.getTasks().named("check", check -> check.dependsOn(all));
  }

  private static void describeEclipseDiagnostics(
      EclipseDiagnosticsCheck task, SourceSet sourceSet, File preferences) {
    task.setGroup("verification");
    task.setDescription(
        "Compiles the "
            + sourceSet.getName()
            + " sources with the Eclipse compiler under .vscode/java.prefs.");
    task.getPreferences().set(preferences);
  }

  private static boolean hasModuleInfo(SourceSet sourceSet) {
    return !sourceSet
        .getJava()
        .matching(sources -> sources.include("**/module-info.java"))
        .isEmpty();
  }

  private static void configureTests(Project project, AssemblyExtension settings) {
    var toolchains = project.getExtensions().getByType(JavaToolchainService.class);
    var fixtureRoot = FixtureJarsGenerate.fixtureRoot(project);
    var fixtureJars =
        project.getRootProject().getTasks().named("fixtureJars", FixtureJarsGenerate.class).get();
    project
        .getTasks()
        .withType(Test.class)
        .configureEach(test -> {
          test.useJUnitPlatform();
          // A test that starts `ae` must not write into the log folder of whoever runs the build.
          test.environment("AE_LOG", "off");
          // A failure on another machine may have only the console to explain it.
          test.testLogging(logging -> {
            logging.setExceptionFormat(TestExceptionFormat.FULL);
            logging.setShowCauses(true);
            logging.setShowStackTraces(true);
          });
          test.addTestListener(
              new TestListener() {
                @Override
                public void beforeSuite(TestDescriptor suite) {}

                @Override
                public void afterSuite(TestDescriptor suite, TestResult result) {}

                @Override
                public void beforeTest(TestDescriptor descriptor) {}

                @Override
                public void afterTest(TestDescriptor descriptor, TestResult result) {
                  for (Throwable failure : result.getExceptions()) {
                    if (hasSuppressed(failure)) {
                      var text = new StringWriter();
                      failure.printStackTrace(new PrintWriter(text));
                      project
                          .getLogger()
                          .lifecycle("Complete failure for {}: {}", descriptor, text);
                    }
                  }
                }
              });
          // Tests of any module read the contracts, the shared fixtures and the checked-in block
          // packs
          // by path at run time, so an edit to any of the trees must rerun every test task instead
          // of
          // leaving it up to date or restored from the cache. The whole trees are declared, not the
          // files a test names today, so a test that starts reading another file is covered without
          // a
          // list to keep. Paths are relative because case names are directory names; contents are
          // hashed as bytes because a fixture or a jar is bytes, so there is no line ending
          // normalization.
          test.getInputs()
              .files(project.getRootProject().file("../contracts"))
              .withPropertyName("contracts")
              .withPathSensitivity(PathSensitivity.RELATIVE);
          test.getInputs()
              .files(fixtureRoot)
              .withPropertyName("conformanceFixtures")
              .withPathSensitivity(PathSensitivity.RELATIVE);
          test.getInputs()
              .files(project.getRootProject().file("packs"))
              .withPropertyName("packs")
              .withPathSensitivity(PathSensitivity.RELATIVE);
          test.getJvmArgumentProviders()
              .add(
                  (CommandLineArgumentProvider)
                      () ->
                          List.of(
                              "-Dassembly.fixtureRoot="
                                  + fixtureRoot.get().getAsFile().getAbsolutePath()));
          FixtureJarsGenerate.declareFixtureLinks(test, fixtureRoot);
          test.getInputs()
              .files(fixtureJars.getSourceFiles())
              .withPropertyName("fixtureSources")
              .withPathSensitivity(PathSensitivity.RELATIVE);
          test.getInputs()
              .files(fixtureJars.getToolchainFiles())
              .withPropertyName("fixtureToolchain")
              .withPathSensitivity(PathSensitivity.RELATIVE);
          test.getInputs()
              .files(fixtureJars.getGeneratorClasspath())
              .withPropertyName("fixtureBuilderClasspath")
              .withNormalizer(ClasspathNormalizer.class);
          test.getJavaLauncher()
              .set(
                  toolchains.launcherFor(spec ->
                      spec.getLanguageVersion()
                          .set(settings.getJavaLevel().map(JavaLanguageVersion::of))));
        });
  }

  private static boolean hasSuppressed(Throwable failure) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    for (Throwable current = failure;
        current != null && seen.add(current);
        current = current.getCause()) {
      if (current.getSuppressed().length != 0) return true;
    }
    return false;
  }

  private static void registerModuleTableCheck(Project project, AssemblyExtension settings) {
    var configurations = project.getConfigurations();
    List<Configuration> main =
        List.of(
            configurations.getByName("compileClasspath"),
            configurations.getByName("runtimeClasspath"));
    List<Configuration> tests =
        List.of(
            configurations.getByName("testCompileClasspath"),
            configurations.getByName("testRuntimeClasspath"),
            configurations.getByName("conformanceCompileClasspath"),
            configurations.getByName("conformanceRuntimeClasspath"));

    List<Configuration> fixtures = new ArrayList<>();
    if (project.getPlugins().hasPlugin("java-test-fixtures")) {
      fixtures.add(configurations.getByName("testFixturesCompileClasspath"));
      fixtures.add(configurations.getByName("testFixturesRuntimeClasspath"));
    }

    var moduleInfo = project.file("src/main/java/module-info.java");

    TaskProvider<ModuleTableCheck> check =
        project
            .getTasks()
            .register(
                "moduleTableCheck",
                ModuleTableCheck.class,
                task -> {
                  task.setGroup("verification");
                  task.setDescription("Fails on a dependency the module table does not allow.");
                  task.getTable().set(project.getRootProject().file("module-table.txt"));
                  task.getModule().set(project.getName());
                  task.getVersionModule().set(settings.getVersionModule());

                  task.getMainProjectEdges().set(projectEdges(main, EdgeScope.MAIN));
                  var testEdges = projectEdges(tests, EdgeScope.TEST);
                  if (!fixtures.isEmpty()) {
                    testEdges =
                        testEdges.zip(
                            projectEdges(fixtures, EdgeScope.FIXTURE), AssemblyJavaPlugin::merge);

                    var explicitSelf =
                        project.provider(() ->
                            Stream.of(
                                    "testFixturesImplementation",
                                    "testFixturesCompileOnly",
                                    "testFixturesRuntimeOnly")
                                .map(configurations::getByName)
                                .flatMap(configuration ->
                                    configuration
                                        .getDependencies()
                                        .withType(ProjectDependency.class)
                                        .stream())
                                .filter(
                                    dependency -> dependency.getName().equals(project.getName()))
                                .map(ProjectDependency::getName)
                                .toList());

                    testEdges = testEdges.zip(explicitSelf, AssemblyJavaPlugin::merge);
                  }

                  task.getTestProjectEdges().set(testEdges);

                  var testAndFixtures = new ArrayList<>(tests);
                  testAndFixtures.addAll(fixtures);
                  task.getExternalCoordinates().set(coordinates(main, testAndFixtures));

                  if (moduleInfo.exists()) {
                    task.getModuleInfo().set(moduleInfo);
                  }

                  PassStamp.declare(task);
                });

    project.getTasks().named("check", task -> task.dependsOn(check));
  }

  private enum EdgeScope {
    MAIN,
    TEST,
    FIXTURE
  }

  // Fixture classpaths include a self-main edge added by Gradle, and test classpaths include the
  // module's fixture variant. Both are implicit, while the other direct edges need checking.
  private static Provider<List<String>> projectEdges(
      List<Configuration> configurations, EdgeScope scope) {
    Provider<List<String>> combined = null;

    for (Configuration configuration : configurations) {
      var resolution = configuration.getIncoming().getResolutionResult();
      Provider<List<String>> next =
          resolution
              .getRootComponent()
              .zip(
                  resolution.getRootVariant(),
                  (root, variant) -> {
                    var names = new ArrayList<String>();
                    for (var dependency : root.getDependenciesForVariant(variant)) {
                      if (dependency instanceof ResolvedDependencyResult resolved
                          && resolved.getSelected().getId()
                              instanceof ProjectComponentIdentifier id) {
                        if (scope == EdgeScope.FIXTURE && id.equals(root.getId())) {
                          continue;
                        }

                        if (scope == EdgeScope.TEST
                            && id.equals(root.getId())
                            && resolved.getResolvedVariant().getCapabilities().stream()
                                .anyMatch(capability ->
                                    capability
                                        .getName()
                                        .equals(id.getProjectName() + "-test-fixtures"))) {
                          continue;
                        }

                        names.add(id.getProjectName());
                      }
                    }

                    return names;
                  });

      combined = combined == null ? next : combined.zip(next, AssemblyJavaPlugin::merge);
    }

    return combined;
  }

  // Every external coordinate on any classpath, transitively, because a game library can arrive
  // through a dependency that looks harmless.
  private static Provider<List<String>> coordinates(
      List<Configuration> main, List<Configuration> tests) {
    var all = new ArrayList<>(main);
    all.addAll(tests);
    return resolve(all, AssemblyJavaPlugin::externalCoordinates);
  }

  private static List<String> externalCoordinates(ResolvedComponentResult root) {
    var seen = new LinkedHashSet<ResolvedComponentResult>();
    var pending = new ArrayDeque<ResolvedComponentResult>(List.of(root));
    var names = new ArrayList<String>();

    while (!pending.isEmpty()) {
      ResolvedComponentResult component = pending.pop();
      if (!seen.add(component)) {
        continue;
      }

      if (component.getId() instanceof ModuleComponentIdentifier id) {
        names.add(id.getGroup() + ":" + id.getModule());
      }

      for (var dependency : component.getDependencies()) {
        if (dependency instanceof ResolvedDependencyResult resolved) {
          pending.push(resolved.getSelected());
        }
      }
    }

    return names;
  }

  private static Provider<List<String>> resolve(
      List<Configuration> configurations, Function<ResolvedComponentResult, List<String>> read) {
    Provider<List<String>> combined = null;
    for (Configuration configuration : configurations) {
      Provider<List<String>> next =
          configuration.getIncoming().getResolutionResult().getRootComponent().map(read::apply);
      combined = combined == null ? next : combined.zip(next, AssemblyJavaPlugin::merge);
    }

    return combined;
  }

  private static List<String> merge(List<String> a, List<String> b) {
    return Stream.concat(a.stream(), b.stream()).distinct().sorted().toList();
  }
}
