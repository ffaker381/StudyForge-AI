package dev.studyforge;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ArchitectureTest {
    @Test
    void dependencyBoundaries() {
        var app =
                new ClassFileImporter()
                        .withImportOption(new ImportOption.DoNotIncludeTests())
                        .importPackages("dev.studyforge");
        noFields()
                .should()
                .beAnnotatedWith(org.springframework.beans.factory.annotation.Autowired.class)
                .check(app);
        noClasses()
                .that()
                .haveSimpleNameEndingWith("Controller")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("org.springframework.jdbc..")
                .check(app);
        noClasses()
                .that()
                .areAnnotatedWith(org.springframework.stereotype.Service.class)
                .or()
                .areAnnotatedWith(org.springframework.stereotype.Repository.class)
                .should()
                .dependOnClassesThat()
                .haveSimpleNameEndingWith("Controller")
                .check(app);
        noClasses()
                .that()
                .haveSimpleName("TaskDispatcher")
                .or()
                .haveSimpleName("TaskWorker")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework.jdbc..", "org.springframework.transaction..")
                .check(app);
        noClasses()
                .that()
                .haveSimpleName("DispatchStore")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.apache.rocketmq..", "dev.studyforge.generation..")
                .check(app);
        noClasses()
                .that()
                .haveSimpleName("ReviewReport")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..", "java.net..", "..retrieval..", "..task..")
                .check(app);
        noClasses()
                .that()
                .resideInAPackage("..ops..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..task..", "..generation..", "..project..", "..auth..")
                .check(app);
    }
}
