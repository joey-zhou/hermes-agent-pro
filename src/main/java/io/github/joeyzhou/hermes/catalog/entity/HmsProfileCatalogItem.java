package io.github.joeyzhou.hermes.catalog.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("hms_profile_catalog_item")
public class HmsProfileCatalogItem {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String templateCode;
    private String tenantId;
    private String displayName;
    private String category;
    private String description;
    private String version;
    private String status;
    private String runtimeMode;
    private String defaultModel;
    private String toolTier;
    private String allowedSkillsJson;
    private String allowedMcpsJson;
    private String guardMode;
    private String sensitivityLevel;
    private BigDecimal dailyBudgetUsd;
    private BigDecimal monthlyBudgetUsd;
    private String memoryPolicyCode;
    private String submittedBy;
    private String reviewedBy;
    private String reviewComment;
    private LocalDateTime reviewedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTemplateCode() {
        return templateCode;
    }

    public void setTemplateCode(String templateCode) {
        this.templateCode = templateCode;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getRuntimeMode() {
        return runtimeMode;
    }

    public void setRuntimeMode(String runtimeMode) {
        this.runtimeMode = runtimeMode;
    }

    public String getDefaultModel() {
        return defaultModel;
    }

    public void setDefaultModel(String defaultModel) {
        this.defaultModel = defaultModel;
    }

    public String getToolTier() {
        return toolTier;
    }

    public void setToolTier(String toolTier) {
        this.toolTier = toolTier;
    }

    public String getAllowedSkillsJson() {
        return allowedSkillsJson;
    }

    public void setAllowedSkillsJson(String allowedSkillsJson) {
        this.allowedSkillsJson = allowedSkillsJson;
    }

    public String getAllowedMcpsJson() {
        return allowedMcpsJson;
    }

    public void setAllowedMcpsJson(String allowedMcpsJson) {
        this.allowedMcpsJson = allowedMcpsJson;
    }

    public String getGuardMode() {
        return guardMode;
    }

    public void setGuardMode(String guardMode) {
        this.guardMode = guardMode;
    }

    public String getSensitivityLevel() {
        return sensitivityLevel;
    }

    public void setSensitivityLevel(String sensitivityLevel) {
        this.sensitivityLevel = sensitivityLevel;
    }

    public BigDecimal getDailyBudgetUsd() {
        return dailyBudgetUsd;
    }

    public void setDailyBudgetUsd(BigDecimal dailyBudgetUsd) {
        this.dailyBudgetUsd = dailyBudgetUsd;
    }

    public BigDecimal getMonthlyBudgetUsd() {
        return monthlyBudgetUsd;
    }

    public void setMonthlyBudgetUsd(BigDecimal monthlyBudgetUsd) {
        this.monthlyBudgetUsd = monthlyBudgetUsd;
    }

    public String getMemoryPolicyCode() {
        return memoryPolicyCode;
    }

    public void setMemoryPolicyCode(String memoryPolicyCode) {
        this.memoryPolicyCode = memoryPolicyCode;
    }

    public String getSubmittedBy() {
        return submittedBy;
    }

    public void setSubmittedBy(String submittedBy) {
        this.submittedBy = submittedBy;
    }

    public String getReviewedBy() {
        return reviewedBy;
    }

    public void setReviewedBy(String reviewedBy) {
        this.reviewedBy = reviewedBy;
    }

    public String getReviewComment() {
        return reviewComment;
    }

    public void setReviewComment(String reviewComment) {
        this.reviewComment = reviewComment;
    }

    public LocalDateTime getReviewedAt() {
        return reviewedAt;
    }

    public void setReviewedAt(LocalDateTime reviewedAt) {
        this.reviewedAt = reviewedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
