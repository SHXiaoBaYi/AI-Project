package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "手动收录结果")
public class RobotOrderManualCollectVO {

    @Schema(description = "按当前规则解析出的订单行数", example = "1")
    private int lineCount;

    @Schema(description = "结果说明")
    private String message;
}
