package io.github.joeyzhou.hermes.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.joeyzhou.hermes.audit.entity.HmsAuditEvent;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface HmsAuditEventMapper extends BaseMapper<HmsAuditEvent> {
}
