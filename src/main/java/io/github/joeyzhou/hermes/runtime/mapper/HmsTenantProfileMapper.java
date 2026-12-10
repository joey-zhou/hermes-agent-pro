package io.github.joeyzhou.hermes.runtime.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface HmsTenantProfileMapper extends BaseMapper<HmsTenantProfile> {
}
