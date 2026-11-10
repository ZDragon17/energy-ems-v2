package com.energy.system.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.system.entity.TenantModule;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 租户功能模块 Mapper。
 */
@Mapper
public interface TenantModuleMapper extends BaseMapper<TenantModule> {

    /**
     * 激活/开通 upsert（PG 原生 ON CONFLICT，复审 P2-4）：
     * 旧「insert→catch DuplicateKeyException 回读更新」在 PG 上因约束冲突后事务进入
     * aborted 态而整体失效（回读必抛 current transaction is aborted）；
     * 原生 upsert 不抛冲突，同一事务内安全。
     *
     * <p>复审 P3-3：expires_at 不降级——已有更长授权保留（GREATEST）；
     * <b>已有永久（NULL）同样保留</b>（CASE 显式判空——COALESCE(null, excluded) 会把永久误缩为短码，
     * 整体复核时发现并修正，LicenseUpsertIT 锁行为）。降权只能走 revoke/upsertGrantRaw 显式操作。</p>
     */
    @Insert("INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled, sort, expires_at) "
            + "VALUES (#{tenantId}, #{moduleCode}, #{moduleName}, 1, #{sort}, #{expiresAt}) "
            + "ON CONFLICT (tenant_id, module_code) DO UPDATE SET "
            + "enabled = 1, "
            + "module_name = EXCLUDED.module_name, "
            + "expires_at = CASE WHEN tenant_module.expires_at IS NULL THEN NULL "
            + "ELSE GREATEST(tenant_module.expires_at, EXCLUDED.expires_at) END")
    int upsertGrant(@Param("tenantId") Long tenantId,
                    @Param("moduleCode") String moduleCode,
                    @Param("moduleName") String moduleName,
                    @Param("sort") int sort,
                    @Param("expiresAt") LocalDateTime expiresAt);

    /**
     * 平台开通 upsert（覆写语义，区别于 {@link #upsertGrant} 的 GREATEST 保留语义）：
     * admin 主动调整授权（含缩短到期日/清空为永久 NULL）必须生效，不保留既有更长授权。
     */
    @Insert("INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled, sort, expires_at) "
            + "VALUES (#{tenantId}, #{moduleCode}, #{moduleName}, 1, 100, #{expiresAt}) "
            + "ON CONFLICT (tenant_id, module_code) DO UPDATE SET "
            + "enabled = 1, "
            + "module_name = EXCLUDED.module_name, "
            + "expires_at = EXCLUDED.expires_at")
    int upsertGrantRaw(@Param("tenantId") Long tenantId,
                       @Param("moduleCode") String moduleCode,
                       @Param("moduleName") String moduleName,
                       @Param("expiresAt") LocalDateTime expiresAt);

    /** 一次拉取租户全部积木行（复审 P3-5：status 15 次 selectOne N+1 收敛为一次）。 */
    @Select("SELECT id, tenant_id, module_code, module_name, enabled, sort, expires_at, create_time "
            + "FROM tenant_module WHERE tenant_id = #{tenantId}")
    List<TenantModule> selectByTenantId(@Param("tenantId") Long tenantId);
}
