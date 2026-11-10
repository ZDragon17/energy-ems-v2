package com.energy.arch;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.freeze.FreezingArchRule;
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition;

/**
 * 模块架构守护（蜂群复审 P0-3 落地）。
 *
 * <p>现状：device → billing → revenue → dashboard → device 存在四模块循环
 * （快照账本冻结，见 src/test/resources/archunit-store/）。规则一旦生效，
 * <b>新增</b>的跨模块环会直接挂测试，存量环逐步随重构收敛后从冻结账本删除。</p>
 *
 * <p>重新生成冻结账本（仅在有意重构后）：
 * {@code mvn test -Darchunit.freeze.refreeze=true}</p>
 */
@AnalyzeClasses(packages = "com.energy", importOptions = ImportOption.DoNotIncludeTests.class)
class ModuleDependencyArchTest {

    @ArchTest
    static final ArchRule modules_should_be_free_of_cycles = FreezingArchRule.freeze(
            SlicesRuleDefinition.slices().matching("com.energy.(*)..")
                    .should().beFreeOfCycles());
}
