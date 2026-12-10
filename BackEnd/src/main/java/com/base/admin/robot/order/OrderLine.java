package com.base.admin.robot.order;

import java.math.BigDecimal;

/**
 * 导单中间行：发货单 / ERP 导入 / 核对表共用。
 */
public class OrderLine {

    private int seq;
    /** ERP 导入表中的交易单号；有值时写入企得宝沿用该单号。 */
    private String tradeNo = "";
    /** 来自冷鲜顺丰导入表时为 true，精品表为 false；空则按品名判断。 */
    private Boolean coldFresh;
    private String senderName = "";
    private String senderMobile = "";
    private String receiverName = "";
    private String receiverMobile = "";
    private String rawAddress = "";
    private String province = "";
    private String city = "";
    private String district = "";
    private String detailAddress = "";
    private String fullAddress = "";
    private String productName = "";
    private BigDecimal quantity = BigDecimal.ONE;
    private BigDecimal unitPrice;
    private BigDecimal amount;
    private String remark = "";
    private String goodsCode = "";
    private String goodsSpec = "";
    /** 企得宝商品匹配说明：已匹配 / 未匹配 / 多候选等 */
    private String goodsMatchNote = "";
    private OrderAddressStatus addressStatus = OrderAddressStatus.OK;
    private String addressNote = "";

    public int getSeq() {
        return seq;
    }

    public void setSeq(int seq) {
        this.seq = seq;
    }

    public String getTradeNo() {
        return tradeNo;
    }

    public void setTradeNo(String tradeNo) {
        this.tradeNo = tradeNo == null ? "" : tradeNo;
    }

    public Boolean getColdFresh() {
        return coldFresh;
    }

    public void setColdFresh(Boolean coldFresh) {
        this.coldFresh = coldFresh;
    }

    public String getSenderName() {
        return senderName;
    }

    public void setSenderName(String senderName) {
        this.senderName = senderName == null ? "" : senderName;
    }

    public String getSenderMobile() {
        return senderMobile;
    }

    public void setSenderMobile(String senderMobile) {
        this.senderMobile = senderMobile == null ? "" : senderMobile;
    }

    public String getReceiverName() {
        return receiverName;
    }

    public void setReceiverName(String receiverName) {
        this.receiverName = receiverName == null ? "" : receiverName;
    }

    public String getReceiverMobile() {
        return receiverMobile;
    }

    public void setReceiverMobile(String receiverMobile) {
        this.receiverMobile = receiverMobile == null ? "" : receiverMobile;
    }

    public String getRawAddress() {
        return rawAddress;
    }

    public void setRawAddress(String rawAddress) {
        this.rawAddress = rawAddress == null ? "" : rawAddress;
    }

    public String getProvince() {
        return province;
    }

    public void setProvince(String province) {
        this.province = province == null ? "" : province;
    }

    public String getCity() {
        return city;
    }

    public void setCity(String city) {
        this.city = city == null ? "" : city;
    }

    public String getDistrict() {
        return district;
    }

    public void setDistrict(String district) {
        this.district = district == null ? "" : district;
    }

    public String getDetailAddress() {
        return detailAddress;
    }

    public void setDetailAddress(String detailAddress) {
        this.detailAddress = detailAddress == null ? "" : detailAddress;
    }

    public String getFullAddress() {
        return fullAddress;
    }

    public void setFullAddress(String fullAddress) {
        this.fullAddress = fullAddress == null ? "" : fullAddress;
    }

    public String getProductName() {
        return productName;
    }

    public void setProductName(String productName) {
        this.productName = productName == null ? "" : productName;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public void setQuantity(BigDecimal quantity) {
        this.quantity = quantity == null ? BigDecimal.ONE : quantity;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public void setUnitPrice(BigDecimal unitPrice) {
        this.unitPrice = unitPrice;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark == null ? "" : remark;
    }

    public String getGoodsCode() {
        return goodsCode;
    }

    public void setGoodsCode(String goodsCode) {
        this.goodsCode = goodsCode == null ? "" : goodsCode;
    }

    public String getGoodsSpec() {
        return goodsSpec;
    }

    public void setGoodsSpec(String goodsSpec) {
        this.goodsSpec = goodsSpec == null ? "" : goodsSpec;
    }

    public String getGoodsMatchNote() {
        return goodsMatchNote;
    }

    public void setGoodsMatchNote(String goodsMatchNote) {
        this.goodsMatchNote = goodsMatchNote == null ? "" : goodsMatchNote;
    }

    public OrderAddressStatus getAddressStatus() {
        return addressStatus;
    }

    public void setAddressStatus(OrderAddressStatus addressStatus) {
        this.addressStatus = addressStatus == null ? OrderAddressStatus.OK : addressStatus;
    }

    public String getAddressNote() {
        return addressNote;
    }

    public void setAddressNote(String addressNote) {
        this.addressNote = addressNote == null ? "" : addressNote;
    }

    public boolean importable() {
        return addressStatus == OrderAddressStatus.OK || addressStatus == OrderAddressStatus.FIXED;
    }
}
