package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "一键删除没有收件人、商品和地址的收集记录")
public class RobotOrderCollectedPurgeVO {

    @Schema(description = "删除的空订单行数", example = "3")
    private int lineCount;

    @Schema(description = "删除的空批次数", example = "2")
    private int batchCount;

    @Schema(description = "删除的空原文数", example = "2")
    private int rawCount;

    @Schema(description = "结果说明")
    private String message;
}
