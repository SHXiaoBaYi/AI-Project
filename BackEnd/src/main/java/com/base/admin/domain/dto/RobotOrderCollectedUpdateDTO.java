package com.base.admin.domain.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

@Data
@Schema(description = "改正一条已经收集的订单")
public class RobotOrderCollectedUpdateDTO {

    @Schema(description = "发货人", example = "小巴依")
    private String senderName;

    @Schema(description = "发货电话", example = "4000005181")
    private String senderMobile;

    @Schema(description = "收货人", example = "郭兴元")
    private String receiverName;

    @Schema(description = "收货电话", example = "15991856206")
    private String receiverMobile;

    @Schema(description = "地址")
    private String address;

    @Schema(description = "商品", example = "乳羔羊全羊")
    private String productName;

    @Schema(description = "数量", example = "1")
    private BigDecimal quantity;

    @Schema(description = "营业员", example = "初儿")
    private String salesperson;

    @Schema(description = "会员姓名")
    private String memberName;

    @Schema(description = "会员号", example = "3999989429")
    private String memberMobile;

    @Schema(description = "备注")
    private String remark;

    @Schema(description = "收录时间，改成群里实际发出的时间", example = "2026-12-17 18:06:00")
    private String collectedAt;

    @Schema(description = "收录人，改成当时在群里发出这条消息的人", example = "阳阳")
    private String collectorName;
}
