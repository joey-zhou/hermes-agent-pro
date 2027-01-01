package io.github.joeyzhou.hermes.runtime.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("hms_tenant_profile")
public class HmsTenantProfile {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private String deptId;
    private String deptName;
    private String profileCode;
    private String runtimeMode;
    private String containerId;
    private String endpointUrl;
    private Integer hostPort;
    private String mountPath;
    private String apiTokenEnc;
    private String status;
    private String allowedSkillsJson;
    private String allowedMcpsJson;
    private String defaultModel;
    private String sensitivityLevel;
    private String sourceTemplateCode;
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

    public String getDeptName() {
        return deptName;
    }

    public void setDeptName(String deptName) {
        this.deptName = deptName;
    }

    public String getProfileCode() {
        return profileCode;
    }

    public void setProfileCode(String profileCode) {
        this.profileCode = profileCode;
    }

    public String getRuntimeMode() {
        return runtimeMode;
    }

    public void setRuntimeMode(String runtimeMode) {
        this.runtimeMode = runtimeMode;
    }

    public String getContainerId() {
        return containerId;
    }

    public void setContainerId(String containerId) {
        this.containerId = containerId;
    }

    public String getEndpointUrl() {
        return endpointUrl;
    }

    public void setEndpointUrl(String endpointUrl) {
        this.endpointUrl = endpointUrl;
    }

    public Integer getHostPort() {
        return hostPort;
    }

    public void setHostPort(Integer hostPort) {
        this.hostPort = hostPort;
    }

    public String getMountPath() {
        return mountPath;
    }

    public void setMountPath(String mountPath) {
        this.mountPath = mountPath;
    }

    public String getApiTokenEnc() {
        return apiTokenEnc;
    }

    public void setApiTokenEnc(String apiTokenEnc) {
        this.apiTokenEnc = apiTokenEnc;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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

    public String getDefaultModel() {
        return defaultModel;
    }

    public void setDefaultModel(String defaultModel) {
        this.defaultModel = defaultModel;
    }

    public String getSensitivityLevel() {
        return sensitivityLevel;
    }

    public void setSensitivityLevel(String sensitivityLevel) {
        this.sensitivityLevel = sensitivityLevel;
    }

    public String getSourceTemplateCode() {
        return sourceTemplateCode;
    }

    public void setSourceTemplateCode(String sourceTemplateCode) {
        this.sourceTemplateCode = sourceTemplateCode;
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
