package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "清除指定测试人与导单机器人的对话数据")
public class RobotOrderTesterPurgeVO {

    @Schema(description = "匹配到的钉钉账号数", example = "1")
    private int accountCount;

    @Schema(description = "删除的记录行数", example = "12")
    private int deletedRows;

    @Schema(description = "结果说明")
    private String message;
}
