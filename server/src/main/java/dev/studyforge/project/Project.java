package dev.studyforge.project;

import com.baomidou.mybatisplus.annotation.*;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName(value = "project", autoResultMap = true)
class Project {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String title;
    private String goal;

    @TableField(value = "options_json", typeHandler = JacksonTypeHandler.class)
    private Options options;

    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;

    record Options(boolean handbook, boolean quiz, int targetWords, int questionCount) {}
}
