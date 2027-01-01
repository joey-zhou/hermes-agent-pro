package io.github.joeyzhou.hermes.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.catalog.entity.HmsProfileCatalogItem;
import io.github.joeyzhou.hermes.catalog.mapper.HmsProfileCatalogItemMapper;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class ProfileCatalogTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    void lifecycleTransitionsAndRbacEnforceStrictGovernance() {
        HmsProfileCatalogItemMapper mapper = mock(HmsProfileCatalogItemMapper.class);
        ProfilePoolManager pool = mock(ProfilePoolManager.class);
        AuditService audit = mock(AuditService.class);
        ProfileCatalogService service = new ProfileCatalogService(
                mapper, pool, new AuthContextService(), audit, objectMapper);

        Map<Long, HmsProfileCatalogItem> store = new HashMap<>();
        AtomicLong seq = new AtomicLong(1);
        when(mapper.insert(any(HmsProfileCatalogItem.class))).thenAnswer(inv -> {
            HmsProfileCatalogItem item = inv.getArgument(0);
            item.setId(seq.getAndIncrement());
            store.put(item.getId(), item);
            return 1;
        });
        when(mapper.selectById(any(Long.class))).thenAnswer(inv -> store.get(inv.getArgument(0)));
        when(mapper.selectOne(any())).thenReturn(null);

        UserContext admin = new UserContext("u-admin", "admin", "Admin", "acme", "finance", 1L, Role.ORG_ADMIN);
        UserContext builder = new UserContext("u-bld", "fin_builder", "Builder", "acme", "finance", 1L, Role.BUILDER);
        UserContext member = new UserContext("u-alice", "fin_alice", "Alice", "acme", "finance", 1L, Role.MEMBER);

        // 普通成员禁止建草稿或查未发布模板。
        assertThatThrownBy(() -> service.createDraft(member, draftCmd("bad-tpl")))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> service.listTemplates(member, "DRAFT"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 构建者建草稿 -> 直接审批或下架均被拒绝 -> 提交审批 -> 管理员驳回回草稿 -> 再提交 -> 管理员批准发布 -> 下架。
        HmsProfileCatalogItem draft = service.createDraft(builder, draftCmd("fin-std"));
        assertThat(draft.getStatus()).isEqualTo("DRAFT");

        assertThatThrownBy(() -> service.review(admin, draft.getId(), true, "jump"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getCode())
                .isEqualTo("INVALID_CATALOG_TRANSITION");

        HmsProfileCatalogItem pending = service.submitForReview(builder, draft.getId());
        assertThat(pending.getStatus()).isEqualTo("PENDING_REVIEW");

        assertThatThrownBy(() -> service.review(builder, draft.getId(), true, "self-approve"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        HmsProfileCatalogItem rejected = service.review(admin, draft.getId(), false, "补充说明");
        assertThat(rejected.getStatus()).isEqualTo("DRAFT");

        service.submitForReview(builder, draft.getId());
        HmsProfileCatalogItem published = service.review(admin, draft.getId(), true, "ok");
        assertThat(published.getStatus()).isEqualTo("PUBLISHED");

        assertThatThrownBy(() -> service.deprecate(builder, draft.getId(), "nope"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        HmsProfileCatalogItem deprecated = service.deprecate(admin, draft.getId(), "retired");
        assertThat(deprecated.getStatus()).isEqualTo("DEPRECATED");

        assertThatThrownBy(() -> service.submitForReview(builder, draft.getId()))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getCode())
                .isEqualTo("INVALID_CATALOG_TRANSITION");
    }

    @Test
    void cloneBlocksUnpublishedTemplatesAndAnyPrivilegeEscalation() {
        HmsProfileCatalogItemMapper mapper = mock(HmsProfileCatalogItemMapper.class);
        ProfilePoolManager pool = mock(ProfilePoolManager.class);
        AuditService audit = mock(AuditService.class);
        ProfileCatalogService service = new ProfileCatalogService(
                mapper, pool, new AuthContextService(), audit, objectMapper);

        HmsProfileCatalogItem draftTpl = template(1L, "draft-tpl", "DRAFT");
        HmsProfileCatalogItem publishedTpl = template(2L, "fin-analyst", "PUBLISHED");
        when(mapper.selectById(1L)).thenReturn(draftTpl);
        when(mapper.selectById(2L)).thenReturn(publishedTpl);

        UserContext alice = new UserContext("u-alice", "fin_alice", "Alice", "acme", "finance", 1L, Role.MEMBER);

        // 未发布模板禁止克隆。
        assertThatThrownBy(() -> service.cloneToProfile(alice, 1L, cloneCmd("p-1", null, null, null, null, null, null, null)))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 提权工具档位 / 超日预算 / 放宽护栏 / 降敏感等级 / 私加 Skill / 跨部门克隆均须 403。
        assertThatThrownBy(() -> service.cloneToProfile(alice, 2L, cloneCmd("p-tier", null, "ELEVATED", null, null, null, null, null)))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> service.cloneToProfile(alice, 2L, cloneCmd("p-budget", null, null, new BigDecimal("50.00"), null, null, null, null)))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> service.cloneToProfile(alice, 2L, cloneCmd("p-guard", null, null, null, "AUDIT_ONLY", null, null, null)))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> service.cloneToProfile(alice, 2L, cloneCmd("p-sens", null, null, null, null, "PUBLIC", null, null)))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> service.cloneToProfile(alice, 2L, cloneCmd("p-skill", null, null, null, null, null, "[\"shell-exec\"]", null)))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> service.cloneToProfile(alice, 2L, cloneCmd("p-dept", "rnd", null, null, null, null, null, null)))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 合规子集克隆成功并继承模板锁定属性。
        ProfilePoolManager.ProfileView fakeView = new ProfilePoolManager.ProfileView(
                10L, "acme", "finance", "财务分析", "fin-clone-1",
                "PROCESS_PROFILE", null, "http://127.0.0.1:8710", 8710, "/tmp/fin",
                "STOPPED", "[\"ledger-summary\"]", "[\"erp-readonly\"]", "gpt-4o",
                "RESTRICTED", "fin-analyst", LocalDateTime.now(), LocalDateTime.now()
        );
        when(pool.provisionFromCatalog(eq(alice), eq("finance"), any(), eq("RESTRICTED"), eq("fin-analyst")))
                .thenReturn(fakeView);

        ProfilePoolManager.ProfileView cloned = service.cloneToProfile(
                alice, 2L, cloneCmd("fin-clone-1", null, "RESTRICTED", new BigDecimal("3.00"),
                        "BLOCK", "RESTRICTED", "[\"ledger-summary\"]", "[\"erp-readonly\"]"));
        assertThat(cloned.sourceTemplateCode()).isEqualTo("fin-analyst");
        assertThat(cloned.sensitivityLevel()).isEqualTo("RESTRICTED");
    }

    private static ProfileCatalogService.CreateTemplateCommand draftCmd(String code) {
        return new ProfileCatalogService.CreateTemplateCommand(
                code, "财务标准模板", "finance", "受控模板", "1.0.0",
                "PROCESS_PROFILE", "gpt-4o", "RESTRICTED",
                "[\"ledger-summary\"]", "[\"erp-readonly\"]", "BLOCK", "RESTRICTED",
                new BigDecimal("5.000000"), new BigDecimal("100.000000"), "fin-restricted-pgvec"
        );
    }

    private static HmsProfileCatalogItem template(Long id, String code, String status) {
        HmsProfileCatalogItem item = new HmsProfileCatalogItem();
        item.setId(id);
        item.setTemplateCode(code);
        item.setTenantId("acme");
        item.setDisplayName("财务分析标准模板");
        item.setStatus(status);
        item.setRuntimeMode("PROCESS_PROFILE");
        item.setDefaultModel("gpt-4o");
        item.setToolTier("RESTRICTED");
        item.setAllowedSkillsJson("[\"ledger-summary\",\"invoice-check\"]");
        item.setAllowedMcpsJson("[\"erp-readonly\"]");
        item.setGuardMode("BLOCK");
        item.setSensitivityLevel("RESTRICTED");
        item.setDailyBudgetUsd(new BigDecimal("5.000000"));
        item.setMonthlyBudgetUsd(new BigDecimal("100.000000"));
        return item;
    }

    private static ProfileCatalogService.CloneTemplateCommand cloneCmd(
            String profileCode,
            String deptId,
            String tier,
            BigDecimal daily,
            String guard,
            String sensitivity,
            String skills,
            String mcps
    ) {
        return new ProfileCatalogService.CloneTemplateCommand(
                profileCode, deptId, null, tier, daily, null, guard, sensitivity, skills, mcps);
    }
}
