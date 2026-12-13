package com.energy.system.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.system.service.LicenseService;
import com.energy.system.service.ModuleCatalog;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 模块授权接口：激活码签发/激活、直接开通/吊销、状态查询。
 *
 * <p>门禁分层（复审 P0-1/P1-2）：</p>
 * <ul>
 *   <li>模块层 {@code ModuleAccessRules.any("/api/licenses/**", "admin")}——租户须开通 admin 模块
 *       （FREE，随租户种子预置；运营约定：新建租户必含 admin 行，否则自助激活入口被模块拦截器 403）</li>
 *   <li>角色层（类级）：{@code @SaCheckRole(SUPER_ADMIN | admin)}——杜绝租户内普通操作员触达授权接口</li>
 *   <li>计费动作层（方法级）：generate/grant/revoke 仅 SUPER_ADMIN——开通/签发/吊销是平台方计费动作，
 *       下放给租户管理员（'admin' 角色码）等于自行开通付费模块绕过付费</li>
 *   <li>租户作用域：status/activate 校验 tenantId==登录租户（SUPER_ADMIN 豁免可代操作）</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/licenses")
@SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
@RequiredArgsConstructor
public class TenantLicenseController {

    private final LicenseService licenseService;

    /** 全模块清单（code/name/tier，前端授权页渲染用）——无敏感数据，admin 角色即可读。
     * 仅返回租户可见模块（隐藏 admin 平台管理门禁标记）。 */
    @GetMapping("/catalog")
    public Result<List<ModuleCatalog.ModuleDef>> catalog() {
        return Result.success(ModuleCatalog.tenantVisible());
    }

    /** 租户模块授权状态（开通/到期）：只可查本租户，SUPER_ADMIN 可查任意租户（复审 P1-2）。 */
    @GetMapping("/status/{tenantId}")
    public Result<List<Map<String, Object>>> status(@PathVariable Long tenantId) {
        Long current = TenantContext.getTenantId();
        if (!tenantId.equals(current) && !StpUtil.hasRole("SUPER_ADMIN")) {
            throw new BusinessException(403, "无权查看其他租户的授权状态");
        }
        return Result.success(licenseService.status(tenantId));
    }

    /** 生成激活码（离线交付给客户，码绑定目标租户）——平台侧计费动作，仅 SUPER_ADMIN（复审 P1-2）。 */
    @PostMapping("/generate")
    @SaCheckRole("SUPER_ADMIN")
    @OpLog(module = "模块授权", action = "签发激活码")
    public Result<Map<String, String>> generate(@RequestBody Map<String, Object> body) {
        Long tenantId = reqTenantId(body.get("tenantId"));
        List<String> modules = reqModules(body.get("modules"));
        String code = licenseService.generate(tenantId, modules, optExpiry(body.get("expiry")));
        return Result.success(Map.of("code", code));
    }

    /** 激活（租户侧输入激活码）：tenantId 须与登录租户一致，SUPER_ADMIN 可代任意租户激活（复审 P0-1）。 */
    @PostMapping("/activate/{tenantId}")
    @OpLog(module = "模块授权", action = "激活授权")
    public Result<Map<String, Object>> activate(@PathVariable Long tenantId,
                                                @RequestBody Map<String, String> body) {
        Long current = TenantContext.getTenantId();
        if (!tenantId.equals(current) && !StpUtil.hasRole("SUPER_ADMIN")) {
            throw new BusinessException(403, "无权为其他租户激活");
        }
        return Result.success(licenseService.activate(tenantId, body.get("code")));
    }

    /** 直接开通（选到期日）——平台侧计费动作，仅 SUPER_ADMIN（复审 P1-2：开通权下放=计费绕过）。
     * 2026-11-05 方案 A：仅限免费模块；付费模块（premium）调用将 400，须走签发激活码→客户激活。 */
    @PostMapping("/grant")
    @SaCheckRole("SUPER_ADMIN")
    @OpLog(module = "模块授权", action = "开通模块")
    public Result<Void> grant(@RequestBody Map<String, Object> body) {
        Long tenantId = reqTenantId(body.get("tenantId"));
        String module = reqString(body.get("module"), "module");
        licenseService.grant(tenantId, module, optExpiry(body.get("expiry")));
        return Result.success();
    }

    /** 吊销付费模块——平台侧计费动作，仅 SUPER_ADMIN（复审 P1-2）。 */
    @PostMapping("/revoke")
    @SaCheckRole("SUPER_ADMIN")
    @OpLog(module = "模块授权", action = "吊销模块")
    public Result<Void> revoke(@RequestBody Map<String, Object> body) {
        Long tenantId = reqTenantId(body.get("tenantId"));
        String module = reqString(body.get("module"), "module");
        licenseService.revoke(tenantId, module);
        return Result.success();
    }

    // ==================== 入参校验（复审 P2-8：类型/解析异常统一 400，不 500） ====================

    /** 租户ID：须为数字或数字字符串 */
    private static Long reqTenantId(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(reqString(v, "tenantId")));
        } catch (NumberFormatException e) {
            throw new BusinessException(400, "tenantId 须为数字");
        }
    }

    /** 必填字符串 */
    private static String reqString(Object v, String field) {
        if (v == null || String.valueOf(v).isBlank()) {
            throw new BusinessException(400, field + " 必填");
        }
        return String.valueOf(v);
    }

    /** 模块清单：须为字符串数组（上限与 LicenseService.MAX_MODULES 同源，复审 P3-4 防漂移） */
    private static List<String> reqModules(Object v) {
        if (!(v instanceof List<?> list) || list.isEmpty() || list.size() > LicenseService.MAX_MODULES) {
            throw new BusinessException(400, "modules 须为 1-" + LicenseService.MAX_MODULES + " 个模块的数组");
        }
        for (Object o : list) {
            if (!(o instanceof String s) || s.isBlank()) {
                throw new BusinessException(400, "modules 含非法模块码");
            }
        }
        @SuppressWarnings("unchecked")
        List<String> out = (List<String>) list;
        return out;
    }

    /** 可选到期日：格式非法 400（DateTimeParseException 非 IllegalArgumentException，须显式接住） */
    private static LocalDate optExpiry(Object v) {
        if (v == null || String.valueOf(v).isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(String.valueOf(v));
        } catch (java.time.format.DateTimeParseException e) {
            throw new BusinessException(400, "到期日格式须为 yyyy-MM-dd");
        }
    }
}
