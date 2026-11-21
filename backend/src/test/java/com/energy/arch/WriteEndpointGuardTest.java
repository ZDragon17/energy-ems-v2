package com.energy.arch;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaCheckRole;
import com.energy.system.aop.NoAudit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 权限矩阵守护：每个写接口（POST/PUT/DELETE/PATCH）必须声明角色门（@SaCheckRole / @SaCheckPermission），
 * 或登记在下方白名单并写明为何无需角色门。以后新增写接口漏了角色注解，这里直接挂测试，而不是上线后才发现。
 */
class WriteEndpointGuardTest {

    private static final Set<RequestMethod> WRITE = Set.of(
            RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE, RequestMethod.PATCH);

    /** 无角色门的写接口白名单：key = 类名#方法名，value = 放行理由。新增条目须经评审。 */
    private static final Map<String, String> NO_ROLE_GATE = Map.of(
            "DeviceAuthController#verify", "设备 API-Key 校验：ANON 白名单，设备侧无登录态，仅凭 Key",
            "AuthController#login", "登录入口：匿名可达，身份由账号密码证明",
            "AuthController#logout", "仅注销自己的会话，已登录即可",
            "AuthController#changePassword", "仅改自己的密码，需旧密码校验",
            "AuthController#updateProfile", "仅改自己的资料",
            "EmqxHookController#authn", "EMQX 回调：由 broker 调用，ANON 白名单 + 设备凭据校验",
            "EmqxHookController#authz", "EMQX 回调：由 broker 调用，ANON 白名单 + 主题权限校验",
            "DeviceInstanceController#report", "设备遥测上报：ANON 白名单，靠设备 API-Key 鉴权",
            "WorkOrderController#transition", "工单状态流转：处理权限取决于资源级指派，无法用角色注解表达。"
                    + "WorkOrderService.transition 只允许当前处理人执行 start/resolve（管理员同样受指派限制），"
                    + "close/cancel/reopen 仅管理员。两类权限均由 WorkOrderServiceTest 和 WorkOrderInternalsIT 覆盖");

    private static List<Class<?>> controllers() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> result = new ArrayList<>();
        for (BeanDefinition bd : scanner.findCandidateComponents("com.energy")) {
            result.add(Class.forName(bd.getBeanClassName()));
        }
        return result;
    }

    private static boolean isWrite(Method m) {
        RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
        if (rm == null) {
            return false;
        }
        for (RequestMethod method : rm.method()) {
            if (WRITE.contains(method)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRoleGate(Class<?> c, Method m) {
        return AnnotatedElementUtils.hasAnnotation(m, SaCheckRole.class)
                || AnnotatedElementUtils.hasAnnotation(m, SaCheckPermission.class)
                || AnnotatedElementUtils.hasAnnotation(c, SaCheckRole.class)
                || AnnotatedElementUtils.hasAnnotation(c, SaCheckPermission.class);
    }

    @Test
    void everyWriteEndpointHasRoleGateOrIsWhitelisted() throws Exception {
        Set<String> violations = new TreeSet<>();
        Set<String> seenWhitelisted = new TreeSet<>();
        int writes = 0;
        for (Class<?> c : controllers()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!isWrite(m)) {
                    continue;
                }
                writes++;
                String key = c.getSimpleName() + "#" + m.getName();
                if (hasRoleGate(c, m)) {
                    continue;
                }
                if (NO_ROLE_GATE.containsKey(key)) {
                    seenWhitelisted.add(key);
                } else {
                    violations.add(key);
                }
            }
        }
        assertTrue(writes > 100, "扫描到的写接口数量异常（应 >100），扫描可能失效: " + writes);
        assertTrue(violations.isEmpty(),
                "写接口缺少 @SaCheckRole/@SaCheckPermission，且不在白名单（补注解，或登记白名单并写明理由）: " + violations);
        Set<String> stale = new TreeSet<>(NO_ROLE_GATE.keySet());
        stale.removeAll(seenWhitelisted);
        assertTrue(stale.isEmpty(), "白名单条目已不再对应无角色门的写接口，请清理: " + stale);
    }

    @Test
    void everyNoAuditHasRealReason() throws Exception {
        List<String> blank = new ArrayList<>();
        for (Class<?> c : controllers()) {
            for (Method m : c.getDeclaredMethods()) {
                NoAudit na = m.getAnnotation(NoAudit.class);
                if (na != null && na.value().isBlank()) {
                    blank.add(c.getSimpleName() + "#" + m.getName());
                }
            }
        }
        assertTrue(blank.isEmpty(), "@NoAudit 必须写明豁免原因: " + blank);
    }
}
