package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@Schema(description = "导单汇总规则（群关键字 + 每日时刻，可多条）")
public class RobotOrderImportRuleVO {

    @Schema(description = "规则 ID")
    private Long id;

    @Schema(description = "规则名称")
    private String ruleName;

    @Schema(description = "群名包含关键字，如「下单」")
    private String groupTitleKeyword;

    @Schema(description = "每日汇总时刻 HH:mm，如 16:00")
    private String collectTime;

    @Schema(description = "是否启用 1/0")
    private Integer enabled;

    @Schema(description = "发现变更后统一出表 1/0。开启后，本规则时间段到点回群推送下载ERP、报单、审单")
    private Integer unifyChangeEnabled;

    @Schema(description = "本规则的导单结果提示")
    private String resultHint;

    @Schema(description = "本规则的交易单号时间段")
    private List<RobotOrderTradePeriodVO> periods = new ArrayList<>();

    @Schema(description = "排序，越小越靠前")
    private Integer sortOrder;

    @Schema(description = "最近执行时间")
    private String lastRunAt;

    @Schema(description = "最近执行说明")
    private String lastRunMsg;
}
