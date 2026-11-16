package com.energy.common.config;

import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.energy.common.context.TenantContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 租户行级隔离兜底（第二道防线）：对租户态请求的所有 MyBatis SQL 自动追加 {@code tenant_id = ?}。
 *
 * <p>手写的 service 层租户过滤保留不动；本插件只防"漏写"——它对已过滤的查询是幂等收窄。</p>
 *
 * <p>生效规则：平台超管（跨租户）与无租户上下文的线程（调度、MQTT、登录、匿名接口）完全旁路，
 * 连 SQL 解析都跳过；已登录但会话缺租户号的普通用户 fail-closed（匹配 -1，什么都查不到）。</p>
 *
 * <p>忽略表：实体无 {@code tenant_id} 列的表（含中间表/聚合视图/未映射表），
 * 以及 {@link #SHARED_CATALOG} 平台共享目录表。</p>
 */
public class TenantRowFilterInterceptor extends TenantLineInnerInterceptor {

    /** 平台共享目录：所有租户读同一批行（平台行盖 tenant_id=1 / siteId=0 全局默认），不能按租户过滤。 */
    public static final Set<String> SHARED_CATALOG = Set.of(
            "product_template",
            "thing_model_version",
            "thing_register_map",
            "tariff_scheme");

    private static final long FAIL_CLOSED_TENANT = -1L;

    public TenantRowFilterInterceptor() {
        super(new Handler());
    }

    private static boolean bypass() {
        if (TenantContext.isCrossTenant()) {
            return true;
        }
        return TenantContext.getTenantId() == null && TenantContext.getUserId() == null;
    }

    @Override
    public void beforeQuery(Executor executor, MappedStatement ms, Object parameter, RowBounds rowBounds,
                            ResultHandler resultHandler, BoundSql boundSql) throws SQLException {
        if (bypass()) {
            return;
        }
        super.beforeQuery(executor, ms, parameter, rowBounds, resultHandler, boundSql);
    }

    @Override
    public void beforePrepare(StatementHandler sh, Connection connection, Integer transactionTimeout) {
        if (bypass()) {
            return;
        }
        super.beforePrepare(sh, connection, transactionTimeout);
    }

    /** 判定某表是否需要租户过滤（供覆盖完整性测试复用）。 */
    public static boolean isTenantTable(String rawName) {
        return Handler.TENANT_TABLES.computeIfAbsent(normalize(rawName), Handler::resolve);
    }

    private static String normalize(String name) {
        return name.replace("\"", "").replace("`", "").toLowerCase(Locale.ROOT);
    }

    private static final class Handler implements TenantLineHandler {

        static final Map<String, Boolean> TENANT_TABLES = new ConcurrentHashMap<>();

        static boolean resolve(String table) {
            if (SHARED_CATALOG.contains(table)) {
                return false;
            }
            for (TableInfo info : TableInfoHelper.getTableInfos()) {
                if (table.equalsIgnoreCase(info.getTableName())) {
                    return info.getFieldList().stream().anyMatch(f -> "tenant_id".equals(f.getColumn()));
                }
            }
            return false;
        }

        @Override
        public Expression getTenantId() {
            Long tenantId = TenantContext.getTenantId();
            return new LongValue(tenantId != null ? tenantId : FAIL_CLOSED_TENANT);
        }

        @Override
        public boolean ignoreTable(String tableName) {
            return !isTenantTable(tableName);
        }
    }
}
