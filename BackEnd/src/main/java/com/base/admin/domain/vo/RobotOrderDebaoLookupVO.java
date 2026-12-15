package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "按订单号查企得宝的结果，展示文案与 ERP 订单助手一致")
public class RobotOrderDebaoLookupVO {

    @Schema(description = "查询的订单号", example = "SO281A0902929669")
    private String orderNo;

    @Schema(description = "是否查到订单", example = "true")
    private boolean found;

    @Schema(description = "耗时毫秒", example = "1800")
    private long elapsedMs;

    @Schema(description = "调用失败原因；查无订单时为空")
    private String error;

    @Schema(description = "带网页订单号条件的 orders.list 实验结果")
    private String filterSummary;

    @Schema(description = "与 ERP 订单助手相同的订单基本信息和物流轨迹")
    private String reply;
}
