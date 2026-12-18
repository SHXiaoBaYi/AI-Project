package com.base.admin.robot.order;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次导单批次：页脚信息 + 订单行。
 */
public class OrderBatch {

    private String payTime = "";
    private String memberMobile = "";
    private String memberName = "";
    private String salesperson = "";
    private String footerRemark = "";
    /** 来源发货单第一行标题，如「发货单-线下客服丹丹-李巧玉」。 */
    private String sheetTitle = "";
    /** 企得宝商品主数据回填说明（整批） */
    private String goodsLookupNote = "";
    /** 确认图最上方的整单补录，不进 Excel，也不进每一行信息备注。 */
    private String displayCollected = "";
    /** DeepSeek 判定：retail 散客，wholesale 大客户。空表示没走模型。 */
    private String customerKind = "";
    /** 散客原文里的提货、寄存、扣卡、对公支付、现金。没有就不收集。 */
    private List<String> keptNotes = new ArrayList<>();
    private final List<OrderLine> lines = new ArrayList<>();

    public String getPayTime() {
        return payTime;
    }

    public void setPayTime(String payTime) {
        this.payTime = payTime == null ? "" : payTime;
    }

    public String getMemberMobile() {
        return memberMobile;
    }

    public void setMemberMobile(String memberMobile) {
        this.memberMobile = memberMobile == null ? "" : memberMobile;
    }

    public String getMemberName() {
        return memberName;
    }

    public void setMemberName(String memberName) {
        this.memberName = memberName == null ? "" : memberName;
    }

    public String getSalesperson() {
        return salesperson;
    }

    public void setSalesperson(String salesperson) {
        this.salesperson = salesperson == null ? "" : salesperson;
    }

    public String getFooterRemark() {
        return footerRemark;
    }

    public void setFooterRemark(String footerRemark) {
        this.footerRemark = footerRemark == null ? "" : footerRemark;
    }

    public String getSheetTitle() {
        return sheetTitle;
    }

    public void setSheetTitle(String sheetTitle) {
        this.sheetTitle = sheetTitle == null ? "" : sheetTitle;
    }

    public String getGoodsLookupNote() {
        return goodsLookupNote;
    }

    public void setGoodsLookupNote(String goodsLookupNote) {
        this.goodsLookupNote = goodsLookupNote == null ? "" : goodsLookupNote;
    }

    public String getDisplayCollected() {
        return displayCollected;
    }

    public void setDisplayCollected(String displayCollected) {
        this.displayCollected = displayCollected == null ? "" : displayCollected;
    }

    public String getCustomerKind() {
        return customerKind;
    }

    public void setCustomerKind(String customerKind) {
        this.customerKind = customerKind == null ? "" : customerKind.trim();
    }

    public List<String> getKeptNotes() {
        if (keptNotes == null) {
            keptNotes = new ArrayList<>();
        }
        return keptNotes;
    }

    public void setKeptNotes(List<String> keptNotes) {
        this.keptNotes = keptNotes == null ? new ArrayList<>() : new ArrayList<>(keptNotes);
    }

    public List<OrderLine> getLines() {
        return lines;
    }

    public void setLines(List<OrderLine> incoming) {
        lines.clear();
        if (incoming != null) {
            lines.addAll(incoming);
        }
    }

    public int importableCount() {
        int n = 0;
        for (OrderLine line : lines) {
            if (line.importable()) {
                n++;
            }
        }
        return n;
    }

    public int blockedCount() {
        return lines.size() - importableCount();
    }
}
