package io.github.joeyzhou.hermes.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.joeyzhou.hermes.auth.entity.HmsUser;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface HmsUserMapper extends BaseMapper<HmsUser> {
}
