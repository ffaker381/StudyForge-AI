package dev.studyforge.auth;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface UserMapper extends BaseMapper<AppUser> {}
