package dev.strutwork.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

@AnalyzeClasses(packages = "dev.strutwork", importOptions = ImportOption.DoNotIncludeTests.class)
class LayerRulesTest {

    @ArchTest
    static final ArchRule coreDoesNotKnowFrameworksOrOtherModules = noClasses().that().resideInAPackage("dev.strutwork.core..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "io.github.resilience4j..", "io.micrometer..",
                    "io.grpc..", "io.lettuce..", "org.apache.kafka..", "jakarta..", "java.sql..");

    @ArchTest
    static final ArchRule businessContractsDoNotKnowTheEngine = noClasses().that()
            .resideInAnyPackage("dev.strutwork.core.service..", "dev.strutwork.core.model..", "dev.strutwork.core.spi..", "dev.strutwork.core.error..")
            .should().dependOnClassesThat().resideInAPackage("dev.strutwork.core.engine..");

    /** Feature modules meet only through strutwork-core. The starter wires them and is therefore excluded. */
    @ArchTest
    static final ArchRule featureModulesDoNotKnowEachOther = slices().matching("dev.strutwork.(*)..").namingSlices("$1")
            .should().notDependOnEachOther()
            .ignoreDependency(com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage("dev.strutwork.boot.."),
                    com.tngtech.archunit.base.DescribedPredicate.alwaysTrue())
            .ignoreDependency(com.tngtech.archunit.base.DescribedPredicate.alwaysTrue(),
                    com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage("dev.strutwork.core.."));

    @ArchTest
    static final ArchRule onlyTheMcpModuleKnowsItsProtocol = noClasses().that().resideOutsideOfPackage("dev.strutwork.mcp..")
            .should().dependOnClassesThat().resideInAPackage("io.modelcontextprotocol..");

    @ArchTest
    static final ArchRule onlyTheStarterUsesSpringBoot = noClasses().that().resideOutsideOfPackage("dev.strutwork.boot..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.boot..");
}
