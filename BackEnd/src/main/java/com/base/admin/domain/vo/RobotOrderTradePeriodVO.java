package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "交易单号的一天内时间段")
public class RobotOrderTradePeriodVO {

    @Schema(description = "时间段 ID")
    private Long id;

    @Schema(description = "所属下单群规则 ID")
    private Long ruleId;

    @Schema(description = "时间段代号，如 B")
    private String periodCode;

    @Schema(description = "开始时刻 HH:mm")
    private String startTime;

    @Schema(description = "结束时刻 HH:mm")
    private String endTime;

    @Schema(description = "是否启用 1/0")
    private Integer enabled;

    @Schema(description = "排序，越小越靠前")
    private Integer sortOrder;
}
