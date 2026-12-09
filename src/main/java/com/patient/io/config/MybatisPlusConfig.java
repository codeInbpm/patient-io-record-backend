package com.patient.io.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;
import java.util.List;

@Configuration
public class MybatisPlusConfig {

    // 平台级白名单表，不追加 hospital_id 过滤
    // sys_dict_* 需要同时读到平台通用(hospital_id=0)与本院数据，过滤条件在 Service 内显式拼装
    private static final List<String> IGNORE_TABLES = Arrays.asList(
            "hospital",
            "sys_admin_user",
            "sys_user",
            "infusion_image",
            "sys_dict_type",
            "sys_dict_item",
            // RBAC 表由 RbacService 显式控制 hospital_id 条件：
            // sys_role 需同时读平台内置(hospital_id=0)与本院自建；
            // 关联表与审计表没有 hospital_id 列，绝不能被租户插件拼条件。
            "sys_role",
            "sys_permission",
            "sys_role_permission",
            "sys_user_role",
            "sys_audit_log",
            // 删除留痕表与记错反馈表没有 hospital_id 列
            "record_delete_log",
            "record_correction_request",
            // 排班班次定义表使用 hospital_id=0 存平台默认班次，过滤条件显式控制
            "shift_definition",
            // 小程序订阅消息配额池按 sys_user.id 维度存储，无 hospital_id 列
            "user_subscribe_quota"
    );

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();

        // 1. 注入多租户插件
        interceptor.addInnerInterceptor(new TenantLineInnerInterceptor(new TenantLineHandler() {
            @Override
            public Expression getTenantId() {
                Long hospitalId = TenantContext.getHospitalId();
                if (hospitalId == null || hospitalId <= 0) {
                    // 未绑定或无租户上下文的受控用户强制落入不存在的租户ID，杜绝越权拉取全平台数据
                    return new LongValue(-1L);
                }
                return new LongValue(hospitalId);
            }

            @Override
            public String getTenantIdColumn() {
                return "hospital_id";
            }

            @Override
            public boolean ignoreTable(String tableName) {
                // 如果标记了全局忽略租户，或属于平台白名单表，则不拦截
                if (TenantContext.isIgnoreTenant()) {
                    return true;
                }
                if (IGNORE_TABLES.stream().anyMatch(t -> t.equalsIgnoreCase(tableName))) {
                    return true;
                }
                // T2-01 安全收紧：仅允许「系统内部任务(无HTTP角色)」或「SUPER_ADMIN未选定医院」跳过租户过滤；
                // 未绑定身份的微信用户(role=NONE)或缺失hospitalId的普通角色严禁绕过多租户隔离！
                if (TenantContext.getHospitalId() == null) {
                    String role = UserContext.getRole();
                    return role == null || "SUPER_ADMIN".equals(role);
                }
                return false;
            }
        }));

        // 2. 分页插件
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
