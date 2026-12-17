package dev.studyforge.auth;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
class AppUser {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String loginName;
    private String passwordHash;
    private String status;
}
