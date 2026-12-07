package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
@Schema(description = "企得宝按手机号查订单物流轨迹参数；时间窗留空默认查最近 7 天")
public class OnlineKfDebaoTraceDTO {

    @NotBlank(message = "请填写手机号")
    @Pattern(regexp = "\\d{4,15}", message = "手机号只能是 4~15 位数字")
    @Schema(description = "收件人手机号；支持查脱敏手机（如 138****1234 会按通配匹配）", requiredMode = Schema.RequiredMode.REQUIRED)
    private String mobile;

    @Schema(description = "起始时间，格式 yyyy-MM-dd HH:mm:ss；留空默认最近 7 天", example = "2026-11-30 00:00:00")
    private String beginDate;

    @Schema(description = "结束时间，格式 yyyy-MM-dd HH:mm:ss；留空默认当前时间", example = "2026-12-07 14:00:00")
    private String endDate;

    @Schema(description = "时间范围类型【0-创建时间；1-修改时间；2-付款时间；3-审核时间】；默认 1（修改时间）", example = "1")
    private String timeType;

    @Schema(description = "店铺ID，可选")
    private Long shopId;

    @Schema(description = "只查已发货订单（有运单号才查得到轨迹）。默认 true", example = "true")
    private Boolean onlyDelivered = true;
}
