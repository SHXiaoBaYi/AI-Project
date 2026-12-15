package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@Schema(description = "企得宝近 30 天订单列表抽样，用于核对 foonsu.erp.orders.list 的真实返回")
public class RobotOrderDebaoOrdersProbeVO {

    @Schema(description = "查询开始时间", example = "2026-11-15 10:00:00")
    private String beginDate;

    @Schema(description = "查询结束时间", example = "2026-12-15 10:00:00")
    private String endDate;

    @Schema(description = "时间类型：0 创建时间", example = "0")
    private String timeType;

    @Schema(description = "页码", example = "1")
    private int pageIndex;

    @Schema(description = "本页条数上限", example = "5")
    private int pageSize;

    @Schema(description = "HTTP 状态码", example = "200")
    private int httpStatus;

    @Schema(description = "耗时毫秒", example = "800")
    private long elapsedMs;

    @Schema(description = "本地或网络错误；网关业务拒绝看 gatewayMsg")
    private String error;

    @Schema(description = "网关 success", example = "true")
    private boolean success;

    @Schema(description = "网关 msg / errorCode")
    private String gatewayMsg;

    @Schema(description = "网关返回的 total", example = "120")
    private int total;

    @Schema(description = "本页实际条数", example = "5")
    private int returnedCount;

    @Schema(description = "本页订单的 orderNo")
    private List<String> orderNos = new ArrayList<>();

    @Schema(description = "第一条订单对象上的字段名")
    private List<String> firstOrderFields = new ArrayList<>();

    @Schema(description = "网关响应原文（过长会截断）。不含签名和凭证")
    private String responseJson;
}
