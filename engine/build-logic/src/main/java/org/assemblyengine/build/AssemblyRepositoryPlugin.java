package org.assemblyengine.build;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.build.findings.FindingCatalogCheck;
import org.assemblyengine.build.fixtures.CanonicalJsonFixtureCheck;
import org.assemblyengine.build.fixtures.CanonicalJsonFixtures;
import org.assemblyengine.build.fixtures.LspFixtureCheck;
import org.assemblyengine.build.fixtures.SyncProtocolFixtureCheck;
import org.assemblyengine.build.fixtures.SyncProtocolFixtures;
import org.assemblyengine.build.modules.ModuleTableListCheck;
import org.assemblyengine.build.vanilla.VanillaPack;
import org.assemblyengine.build.vanilla.VanillaPackCheck;
import org.assemblyengine.build.vanilla.VanillaPackGenerate;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Dependency;
import org.gradle.api.artifacts.VersionCatalog;
import org.gradle.api.artifacts.VersionCatalogsExtension;
import org.gradle.api.attributes.Bundling;
import org.gradle.api.attributes.Category;
import org.gradle.api.attributes.LibraryElements;
import org.gradle.api.attributes.Usage;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.Directory;
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.jvm.toolchain.JavaToolchainService;

/// The repository-level gates on the engine build's root project: the module table list, the
/// fixture checks, the finding-catalog check, the vanilla block
/// pack check and the task that generates its jar, the Eclipse compiler check of the gate-checks
/// sources, and a `check`
/// that runs them together with every module's own checks and the included builds' checks.
///
/// Every gate declares each file it reads as an input and a stamp as its output (`PassStamp`), so
/// a run on an unchanged tree skips it and a run after any input changed does not.
public final class AssemblyRepositoryPlugin implements Plugin<Project> {
  private static final String CONTRACTS = "contracts";
  private static final String FIXTURES = "engine/conformance/fixtures";
  private static final int GATE_CHECKS_LEVEL = 25;

  @Override
  public void apply(Project project) {
    project.getPluginManager().apply("lifecycle-base");
    // The attribute rules that choose between a library's variants, which resolving the
    // gate-checks classpath needs.
    project.getPluginManager().apply("java-base");

    var repository = project.getLayout().getProjectDirectory().dir("..");
    var links = SymbolicLinks.register(project, repository, List.of(CONTRACTS, FIXTURES));
    var fixtureJarInventory = project.getTasks().register("fixtureJarInventory", FixtureJarInventoryCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Checks the independent inventory of generated, retained and excluded fixture archives.");
      task.getRepository().set(repository);
      task.getInventoryFiles().from(repository.dir("engine/conformance"),
          repository.dir("engine/engine/src/test/resources"), repository.dir("engine/packs"), repository.dir("engine/gradle/wrapper"));
      task.getInputs().property("symbolicLinks", project.provider(() -> FixtureJarsGenerate.symbolicLinks(repository,
          List.of("engine/conformance", "engine/engine/src/test/resources", "engine/packs", "engine/gradle/wrapper"))));
      PassStamp.declare(task);
    });
    project.getTasks().register("fixtureJars", FixtureJarsGenerate.class, task -> {
      task.setGroup("build");
      task.setDescription("Builds the complete conformance fixture tree and component test resources.");
      task.dependsOn(fixtureJarInventory);
      task.getRepository().set(repository);
      task.getSourceFiles().from(repository.dir("engine/conformance"), repository.dir("engine/extension-api/src/main/java"),
          repository.dir("engine/engine/src/test/component-sources"), repository.dir("engine/engine/src/test/resources"));
      task.getGeneratorClasspath().from(FixtureJarsGenerate.runtimeClasspath());
      task.getFixtureRoot().set(project.getLayout().getBuildDirectory().dir("conformance-fixtures"));
      task.getTestResources().set(project.getLayout().getBuildDirectory().dir("test-resources"));
      task.getPassed().set(project.getLayout().getBuildDirectory().file("conformance-fixtures.passed"));
      task.getWork().set(project.getLayout().getBuildDirectory().dir("tmp/fixtureJars"));
      var toolchains = project.getExtensions().getByType(JavaToolchainService.class);
      task.getJavaLauncher().set(toolchains.launcherFor(spec -> spec.getLanguageVersion().set(JavaLanguageVersion.of(25))));
      task.getInputs().property("symbolicLinks", project.provider(() -> FixtureJarsGenerate.symbolicLinks(repository,
          List.of("engine/conformance", "engine/extension-api/src/main/java", "engine/engine/src/test/component-sources", "engine/engine/src/test/resources"))));
    });
    Provider<Directory> fixtureRoot = FixtureJarsGenerate.fixtureRoot(project);

    var packageCycles = project.getTasks().register("packageCycleCheck", PackageCycleCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Checks the engine main source package graph for cycles.");
      task.getSources().from(project.fileTree("engine/src/main/java", tree -> tree.include("**/*.java")));
      PassStamp.declare(task);
    });

    var commentCitations = project.getTasks().register("commentCitationCheck", CommentCitationCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Checks Java comments for citations.");
      task.getSources().from(project.provider(() -> project.getSubprojects().stream()
          .map(p -> p.fileTree("src", tree -> tree.include("**/*.java")))
          .toList()));
      task.getSources().from(project.fileTree("build-logic/src", tree -> tree.include("**/*.java")));
      task.getSources().from(project.fileTree("gate-checks/src", tree -> tree.include("**/*.java")));
      task.getSources().from(project.fileTree("tools", tree -> tree.include("**/*.java")));
      PassStamp.declare(task);
    });

    var gateChecksDiagnostics = project.getTasks().register("ecjGateChecks", EclipseDiagnosticsCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Compiles the gate-checks sources with the Eclipse compiler under .vscode/java.prefs.");
      task.getSources().from(project.fileTree("gate-checks/src", tree -> tree.include("**/*.java")));
      task.getClasspath().from(gateChecksClasspath(project, true));
      task.getAnnotationClasspath().from(gateChecksClasspath(project, false));
      task.getPreferences().set(repository.file(".vscode/java.prefs"));
      task.getRelease().set(GATE_CHECKS_LEVEL);
      task.getModular().set(false);
      // The checks read javac's trees, which the compiler does not export.
      for (String javacPackage : List.of("code", "parser", "tree", "util", "api")) {
        task.getOptions().addAll("--add-exports", "jdk.compiler/com.sun.tools.javac." + javacPackage + "=ALL-UNNAMED");
      }
      PassStamp.declare(task);
    });

    var canonicalJson = project.getTasks().register("canonicalJsonFixtures", CanonicalJsonFixtureCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Checks canonical JSON bytes, rejections and fingerprints.");
      task.getContract().set(project.file("../" + CanonicalJsonFixtures.CONTRACT));
      task.getFixtures().set(fixtureRoot.map(root -> root.dir("canonical-json")));
      FixtureJarsGenerate.declareFixtureLinks(task, fixtureRoot);
      SymbolicLinks.declare(task, links, List.of(CanonicalJsonFixtures.CONTRACT, FIXTURES + "/canonical-json"));
      PassStamp.declare(task);
    });

    var lspFixtures = project.getTasks().register("lspFixtures", LspFixtureCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Checks language-server transcripts against schemas and same-byte planner findings.");
      task.getRepository().set(repository);
      task.getFixtureRoot().set(fixtureRoot);
      FixtureJarsGenerate.declareFixtureLinks(task, fixtureRoot);
      readsContractsAndFixtures(task, task.getContractFiles(), repository, links);
      task.getPlannerClasspath().from(project.provider(() -> project.project(":cli").getExtensions().getByType(SourceSetContainer.class).getByName("main").getRuntimeClasspath()));
      task.getPlannerClasspath().from(project.provider(() -> project.project(":engine").getExtensions().getByType(SourceSetContainer.class).getByName("test").getRuntimeClasspath()));
      task.dependsOn(":cli:classes", ":engine:testClasses");
      PassStamp.declare(task);
    });

    var findingCatalog = project.getTasks().register("findingCatalogCheck", FindingCatalogCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Checks contracts/findings.json against its schema, the fixtures and the main source.");
      task.getRepository().set(repository);
      readsContractsAndFixtures(task, task.getContractFiles(), repository, links);
      task.getSources().from(project.provider(() -> project.getSubprojects().stream()
          .map(p -> p.fileTree("src/main/java", tree -> tree.include("**/*.java")))
          .toList()));
      PassStamp.declare(task);
    });

    var syncProtocol = project.getTasks().register("syncProtocolFixtures", SyncProtocolFixtureCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Checks the sync protocol fixtures against contracts/sync-protocol.openapi.yaml.");
      task.getContract().set(project.file("../" + SyncProtocolFixtures.CONTRACT));
      task.getFixtures().set(fixtureRoot.map(root -> root.dir("sync-protocol")));
      FixtureJarsGenerate.declareFixtureLinks(task, fixtureRoot);
      SymbolicLinks.declare(task, links, List.of(SyncProtocolFixtures.CONTRACT, FIXTURES + "/sync-protocol"));
      PassStamp.declare(task);
    });

    var vanillaPack = project.getTasks().register("vanillaPackCheck", VanillaPackCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Fails when the vanilla block pack's jar is not what its generator writes for its source.");
      task.getRepository().set(repository);
      task.getPackFiles().from(repository.dir(VanillaPack.DIRECTORY));
      PassStamp.declare(task);
    });

    project.getTasks().register("vanillaPackGenerate", VanillaPackGenerate.class, task -> {
      task.setGroup("build");
      task.setDescription("Writes the vanilla block pack's jar from its source.");
      task.getRepository().set(repository);
    });

    var tableList = project.getTasks().register("moduleTableList", ModuleTableListCheck.class, task -> {
      task.setGroup("verification");
      task.setDescription("Fails when the module table lists a module the build does not have.");
      task.getTable().set(project.file("module-table.txt"));
      task.getProjects().set(project.provider(() -> project.getSubprojects().stream().map(Project::getName).sorted().toList()));
      PassStamp.declare(task);
    });

    var moduleTable = project.getTasks().register("moduleTableCheck", task -> {
      task.setGroup("verification");
      task.setDescription("Checks the module table against the build's modules and each module's edges.");
      task.dependsOn(tableList);
      task.dependsOn(project.provider(() -> project.getSubprojects().stream().map(p -> p.getPath() + ":moduleTableCheck").toList()));
    });

    project.getTasks().named("check", check -> {
      check.dependsOn(packageCycles);
      check.dependsOn(commentCitations);
      check.dependsOn(gateChecksDiagnostics);
      check.dependsOn(moduleTable);
      check.dependsOn(canonicalJson);
      check.dependsOn(lspFixtures);
      check.dependsOn(findingCatalog);
      check.dependsOn(syncProtocol);
      check.dependsOn(vanillaPack);

      check.dependsOn(project.provider(() -> project.getSubprojects().stream().map(p -> p.getPath() + ":check").toList()));
      check.dependsOn(project.getGradle().getIncludedBuilds().stream().map(b -> b.task(":check")).toList());
    });
  }

  // What the gate-checks build compiles against, resolved here because that build is not one this
  // build can read the classpath of: the Error Prone check API for its main sources, and with the
  // test sources, its test helpers and JUnit.
  private static FileCollection gateChecksClasspath(Project project, boolean withTests) {
    VersionCatalog libs = project.getExtensions().getByType(VersionCatalogsExtension.class).named("libs");
    var dependencies = project.getDependencies();
    var declared = new ArrayList<Dependency>();
    declared.add(dependencies.create(libs.findLibrary("errorprone-check-api").orElseThrow().get()));

    if (withTests) {
      declared.add(dependencies.create(libs.findLibrary("errorprone-test-helpers").orElseThrow().get()));
      declared.add(dependencies.platform(libs.findLibrary("junit-bom").orElseThrow().get()));
      declared.add(dependencies.create(libs.findLibrary("junit-jupiter").orElseThrow().get()));
    }

    var configuration = project.getConfigurations().detachedConfiguration(declared.toArray(Dependency[]::new));
    var objects = project.getObjects();
    configuration.getAttributes()
        .attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.class, Usage.JAVA_API))
        .attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.class, Category.LIBRARY))
        .attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.class, LibraryElements.JAR))
        .attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.class, Bundling.EXTERNAL));
    return configuration;
  }

  // A check follows a name in a case's files into another fixture, into a schema and into the
  // catalog, and a fidelity case's site and exchange bodies may be any fixture, so each declares
  // both whole trees instead of the files it is known to read today. A check that starts reading
  // another file is then covered without a list to keep, the way the test tasks are. The checks
  // tell a link from a file, which the files' fingerprint does not, so the links under the trees
  // are an input too.
  private static void readsContractsAndFixtures(Task task, ConfigurableFileCollection files, Directory repository, Provider<SymbolicLinks> links) {
    files.from(repository.dir(CONTRACTS), repository.dir(FIXTURES));
    SymbolicLinks.declare(task, links, List.of(CONTRACTS, FIXTURES));
  }
}
