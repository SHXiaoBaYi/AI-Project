package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
@Schema(description = "保存交易单号时间段")
public class RobotOrderTradePeriodDTO {

    @NotBlank(message = "请填写时间段代号")
    @Pattern(regexp = "^[A-Za-z0-9]{1,8}$", message = "时间段代号为 1-8 位字母或数字")
    @Schema(description = "时间段代号，如 B", requiredMode = Schema.RequiredMode.REQUIRED, example = "B")
    private String periodCode;

    @NotBlank(message = "请填写开始时刻")
    @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$", message = "开始时刻格式应为 HH:mm")
    @Schema(description = "开始时刻 HH:mm", requiredMode = Schema.RequiredMode.REQUIRED, example = "12:00")
    private String startTime;

    @NotBlank(message = "请填写结束时刻")
    @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$", message = "结束时刻格式应为 HH:mm")
    @Schema(description = "结束时刻 HH:mm", requiredMode = Schema.RequiredMode.REQUIRED, example = "18:00")
    private String endTime;

    @NotNull(message = "请选择是否启用")
    @Schema(description = "是否启用 1/0", requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer enabled;

    @Schema(description = "排序")
    private Integer sortOrder;

    @NotNull(message = "请选择下单群规则")
    @Schema(description = "所属下单群规则 ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long ruleId;
}
