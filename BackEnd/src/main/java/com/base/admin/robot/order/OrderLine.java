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
    /** 收件人电话，对应 ERP 表「收件人电话」。 */
    private String receiverPhone = "";
    /** 买家昵称，对应 ERP 表「买家昵称」。 */
    private String buyerNick = "";
    /** 会员名称，对应 ERP 表「会员名称」。 */
    private String memberName = "";
    private String payTime = "";
    /** 订单被收录的时间，只写入 ERP「支付时间」列，不改列名。 */
    private String collectedAt = "";
    private String payMethod = "";
    private BigDecimal freight;
    private String systemRemark = "";
    private String salesperson = "";
    private String invoiceType = "";
    private String invoiceKind = "";
    private String invoiceTitleType = "";
    private String invoiceTitle = "";
    private String taxpayerNumber = "";
    private BigDecimal invoiceAmount;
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
    /** 来源 Excel 的位置，回写补全结果时用。 */
    private int sheetIndex = -1;
    private int sheetRow = -1;
    private int headerRow = -1;
    private int addressCol = -1;
    private int productCol = -1;
    /** 补全前的品名，用来对比是否改过。 */
    private String originalProductName = "";
    /** 原文里写了数量。没写时不能把默认 1 当成已收集。 */
    private boolean quantityStated;
    /** 大客户清单没写数量时按 1 补上，只出现在截图备注。 */
    private boolean autoQuantity;
    /** 只用于截图的信息备注，不写入发货单文件。 */
    private String displayInfoRemark = "";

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

    public String getReceiverPhone() {
        return receiverPhone;
    }

    public void setReceiverPhone(String receiverPhone) {
        this.receiverPhone = receiverPhone == null ? "" : receiverPhone;
    }

    public String getBuyerNick() {
        return buyerNick;
    }

    public void setBuyerNick(String buyerNick) {
        this.buyerNick = buyerNick == null ? "" : buyerNick;
    }

    public String getMemberName() {
        return memberName;
    }

    public void setMemberName(String memberName) {
        this.memberName = memberName == null ? "" : memberName;
    }

    public String getPayTime() {
        return payTime;
    }

    public void setPayTime(String payTime) {
        this.payTime = payTime == null ? "" : payTime;
    }

    public String getCollectedAt() {
        return collectedAt;
    }

    public void setCollectedAt(String collectedAt) {
        this.collectedAt = collectedAt == null ? "" : collectedAt;
    }

    public String getPayMethod() {
        return payMethod;
    }

    public void setPayMethod(String payMethod) {
        this.payMethod = payMethod == null ? "" : payMethod;
    }

    public BigDecimal getFreight() {
        return freight;
    }

    public void setFreight(BigDecimal freight) {
        this.freight = freight;
    }

    public String getSystemRemark() {
        return systemRemark;
    }

    public void setSystemRemark(String systemRemark) {
        this.systemRemark = systemRemark == null ? "" : systemRemark;
    }

    public String getSalesperson() {
        return salesperson;
    }

    public void setSalesperson(String salesperson) {
        this.salesperson = salesperson == null ? "" : salesperson;
    }

    public String getInvoiceType() {
        return invoiceType;
    }

    public void setInvoiceType(String invoiceType) {
        this.invoiceType = invoiceType == null ? "" : invoiceType;
    }

    public String getInvoiceKind() {
        return invoiceKind;
    }

    public void setInvoiceKind(String invoiceKind) {
        this.invoiceKind = invoiceKind == null ? "" : invoiceKind;
    }

    public String getInvoiceTitleType() {
        return invoiceTitleType;
    }

    public void setInvoiceTitleType(String invoiceTitleType) {
        this.invoiceTitleType = invoiceTitleType == null ? "" : invoiceTitleType;
    }

    public String getInvoiceTitle() {
        return invoiceTitle;
    }

    public void setInvoiceTitle(String invoiceTitle) {
        this.invoiceTitle = invoiceTitle == null ? "" : invoiceTitle;
    }

    public String getTaxpayerNumber() {
        return taxpayerNumber;
    }

    public void setTaxpayerNumber(String taxpayerNumber) {
        this.taxpayerNumber = taxpayerNumber == null ? "" : taxpayerNumber;
    }

    public BigDecimal getInvoiceAmount() {
        return invoiceAmount;
    }

    public void setInvoiceAmount(BigDecimal invoiceAmount) {
        this.invoiceAmount = invoiceAmount;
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
        this.quantity = quantity == null || quantity.compareTo(BigDecimal.ZERO) == 0
                ? BigDecimal.ONE : quantity;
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

    public int getSheetIndex() {
        return sheetIndex;
    }

    public void setSheetIndex(int sheetIndex) {
        this.sheetIndex = sheetIndex;
    }

    public int getSheetRow() {
        return sheetRow;
    }

    public void setSheetRow(int sheetRow) {
        this.sheetRow = sheetRow;
    }

    public int getHeaderRow() {
        return headerRow;
    }

    public void setHeaderRow(int headerRow) {
        this.headerRow = headerRow;
    }

    public int getAddressCol() {
        return addressCol;
    }

    public void setAddressCol(int addressCol) {
        this.addressCol = addressCol;
    }

    public int getProductCol() {
        return productCol;
    }

    public void setProductCol(int productCol) {
        this.productCol = productCol;
    }

    public String getOriginalProductName() {
        return originalProductName;
    }

    public void setOriginalProductName(String originalProductName) {
        this.originalProductName = originalProductName == null ? "" : originalProductName;
    }

    public boolean isQuantityStated() {
        return quantityStated;
    }

    public void setQuantityStated(boolean quantityStated) {
        this.quantityStated = quantityStated;
    }

    public boolean isAutoQuantity() {
        return autoQuantity;
    }

    public void setAutoQuantity(boolean autoQuantity) {
        this.autoQuantity = autoQuantity;
    }

    public String getDisplayInfoRemark() {
        return displayInfoRemark;
    }

    public void setDisplayInfoRemark(String displayInfoRemark) {
        this.displayInfoRemark = displayInfoRemark == null ? "" : displayInfoRemark;
    }

    public boolean importable() {
        return addressStatus == OrderAddressStatus.OK || addressStatus == OrderAddressStatus.FIXED;
    }
}
