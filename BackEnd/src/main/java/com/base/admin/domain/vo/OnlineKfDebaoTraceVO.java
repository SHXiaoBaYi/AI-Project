package com.base.admin.domain.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@Schema(description = "企得宝按手机号查到的订单物流轨迹")
public class OnlineKfDebaoTraceVO {

    @Schema(description = "查询用的手机号")
    private String mobile;

    @Schema(description = "实际使用的起始时间")
    private String beginDate;

    @Schema(description = "实际使用的结束时间")
    private String endDate;

    @Schema(description = "实际使用的时间范围类型")
    private String timeType;

    @Schema(description = "本次从订单接口扫描的订单总数")
    private Integer scannedOrders;

    @Schema(description = "命中手机号的订单数")
    private Integer matchedOrders;

    @Schema(description = "实际去查轨迹的运单号数（上限 20）")
    private Integer tracedWaybills;

    @Schema(description = "命中的订单及其轨迹")
    private List<OrderTrace> orders = new ArrayList<>();

    @Schema(description = "整体失败原因（如网关报错）；命中部分结果时为空")
    private String error;

    @Schema(description = "总耗时（毫秒）")
    private Long elapsedMs;

    @Data
    @Schema(description = "命中手机号的一笔订单及其物流轨迹")
    public static class OrderTrace {

        @Schema(description = "订单编号")
        private String orderNo;

        @Schema(description = "平台交易单号")
        private String tradeNo;

        @Schema(description = "订单状态：0-未审核；1-已审核；2-待财审；9-作废")
        private String orderStatus;

        @Schema(description = "发货时间")
        private String deliveryDate;

        @Schema(description = "收件人姓名")
        private String receiverName;

        @Schema(description = "收件人手机（网关可能回脱敏值）")
        private String receiverMobile;

        @Schema(description = "收件地区：省 市 区")
        private String receiverRegion;

        @Schema(description = "收件详细地址")
        private String receiverAddress;

        @Schema(description = "店铺名称")
        private String shopName;

        @Schema(description = "卖家备注/跟单信息")
        private String sellerMessage;

        @Schema(description = "商品及数量")
        private String goodsSummary;

        @Schema(description = "销售")
        private String salesperson;

        @Schema(description = "发货人")
        private String senderName;

        @Schema(description = "下单人")
        private String buyerName;

        @Schema(description = "下单人联系方式")
        private String buyerContact;

        @Schema(description = "客服跟进人")
        private String followerName;

        @Schema(description = "下单时间")
        private String orderTime;

        @Schema(description = "商品数量")
        private String goodsCount;

        @Schema(description = "订单类别")
        private String orderCategory;

        @Schema(description = "第三方让利金额")
        private String thirdDiscountAmount;

        @Schema(description = "订单重量")
        private String orderWeight;

        @Schema(description = "订单来源")
        private String orderSource;

        @Schema(description = "包裹重量")
        private String packageWeight;

        @Schema(description = "买家留言")
        private String buyerMessage;

        @Schema(description = "平台备注")
        private String platformRemark;

        @Schema(description = "系统备注")
        private String systemRemark;

        @Schema(description = "发货仓库")
        private String warehouseName;

        @Schema(description = "运单号")
        private String logisticsNo;

        @Schema(description = "系统物流公司编码")
        private String systemLogisticsCompanyCode;

        @Schema(description = "包裹状态：1-已发货未揽件；2-已发货未中转；3-已中转未派送；4-已派送未签收；5-已派送已签收；6-异常单")
        private String parcelType;

        @Schema(description = "异常状态：0-正常；1-揽件超时；2-中转超时；3-派送超时；4-虚假签收；5-问题件；6-退件")
        private String exceptionType;

        @Schema(description = "物流轨迹（按路由发生时间倒序，即最新在前）")
        private List<RouteNode> traces = new ArrayList<>();

        @Schema(description = "查这笔订单轨迹时的失败原因")
        private String error;
    }

    @Data
    @Schema(description = "一条路由轨迹")
    public static class RouteNode {

        @Schema(description = "路由发生时间")
        private String acceptTime;

        @Schema(description = "路由发生地点")
        private String acceptAddress;

        @Schema(description = "具体描述")
        private String remark;

        @Schema(description = "包裹状态编码")
        private String parcelType;
    }
}
