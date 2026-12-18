package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

@Data
@Schema(description = "三个导单机器人收集到的一条订单")
public class RobotOrderCollectedVO {

    @Schema(description = "行 ID", example = "1")
    private Long id;

    @Schema(description = "机器人编码：SHIP 发货单，COLLECT 小灵通，ERP 订单助手", example = "SHIP")
    private String agentCode;

    @Schema(description = "机器人名称", example = "发货单机器人")
    private String agentName;

    @Schema(description = "跟机器人聊天的人", example = "小雪")
    private String chatName;

    @Schema(description = "会话：单聊，或群名称", example = "单聊")
    private String chatPlace;

    @Schema(description = "发货人")
    private String senderName;

    @Schema(description = "发货人电话")
    private String senderMobile;

    @Schema(description = "收货人")
    private String receiverName;

    @Schema(description = "收货人电话")
    private String receiverMobile;

    @Schema(description = "地址")
    private String address;

    @Schema(description = "商品")
    private String productName;

    @Schema(description = "数量")
    private BigDecimal quantity;

    @Schema(description = "营业员")
    private String salesperson;

    @Schema(description = "会员")
    private String memberName;

    @Schema(description = "会员电话")
    private String memberMobile;

    @Schema(description = "备注")
    private String remark;

    @Schema(description = "业务日", example = "2026-12-16")
    private String bizDate;

    @Schema(description = "时段", example = "A")
    private String periodCode;

    @Schema(description = "员工")
    private String staffId;

    @Schema(description = "是否加单。正文写了加单且不是不加单、加单完毕")
    private Boolean addon;

    @Schema(description = "原文摘要")
    private String content;

    @Schema(description = "收集时间")
    private String createTime;
}
