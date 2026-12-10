package io.github.joeyzhou.hermes.ledger.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("hms_virtual_key")
public class HmsVirtualKey {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private String deptId;
    private Long profileId;
    private String keyName;
    private String keyPrefix;
    private String keyHash;
    private String keyCipher;
    private BigDecimal dailyBudgetUsd;
    private BigDecimal monthlyBudgetUsd;
    private BigDecimal dailyBudgetCny;
    private BigDecimal monthlyBudgetCny;
    private BigDecimal softAlertRatio;
    private String currency;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getDeptId() {
        return deptId;
    }

    public void setDeptId(String deptId) {
        this.deptId = deptId;
    }

    public Long getProfileId() {
        return profileId;
    }

    public void setProfileId(Long profileId) {
        this.profileId = profileId;
    }

    public String getKeyName() {
        return keyName;
    }

    public void setKeyName(String keyName) {
        this.keyName = keyName;
    }

    public String getKeyPrefix() {
        return keyPrefix;
    }

    public void setKeyPrefix(String keyPrefix) {
        this.keyPrefix = keyPrefix;
    }

    public String getKeyHash() {
        return keyHash;
    }

    public void setKeyHash(String keyHash) {
        this.keyHash = keyHash;
    }

    public String getKeyCipher() {
        return keyCipher;
    }

    public void setKeyCipher(String keyCipher) {
        this.keyCipher = keyCipher;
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

    public BigDecimal getDailyBudgetCny() {
        return dailyBudgetCny;
    }

    public void setDailyBudgetCny(BigDecimal dailyBudgetCny) {
        this.dailyBudgetCny = dailyBudgetCny;
    }

    public BigDecimal getMonthlyBudgetCny() {
        return monthlyBudgetCny;
    }

    public void setMonthlyBudgetCny(BigDecimal monthlyBudgetCny) {
        this.monthlyBudgetCny = monthlyBudgetCny;
    }

    public BigDecimal getSoftAlertRatio() {
        return softAlertRatio;
    }

    public void setSoftAlertRatio(BigDecimal softAlertRatio) {
        this.softAlertRatio = softAlertRatio;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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
