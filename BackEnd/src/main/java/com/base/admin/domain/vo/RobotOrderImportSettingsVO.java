package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@Schema(description = "导单配置总览：全局提示 + 多条汇总规则")
public class RobotOrderImportSettingsVO {

    @Schema(description = "导单结果提示文案")
    private String resultHint;

    @Schema(description = "汇总规则列表（群关键字 + 每日时刻，可多条）")
    private List<RobotOrderImportRuleVO> rules = new ArrayList<>();

    @Schema(description = "交易单号时间段列表")
    private List<RobotOrderTradePeriodVO> periods = new ArrayList<>();
}
