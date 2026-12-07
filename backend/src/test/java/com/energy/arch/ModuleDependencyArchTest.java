package com.energy.arch;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition;

/**
 * 模块架构守护：全仓业务模块严格无环。
 *
 * <p>历史四模块循环已清零并撤除冻结账本，任何新增跨模块循环依赖均会在单测阶段直接阻断。</p>
 */
@AnalyzeClasses(packages = "com.energy", importOptions = ImportOption.DoNotIncludeTests.class)
class ModuleDependencyArchTest {

    @ArchTest
    static final ArchRule modules_should_be_free_of_cycles =
            SlicesRuleDefinition.slices().matching("com.energy.(*)..")
                    .should().beFreeOfCycles();
}
