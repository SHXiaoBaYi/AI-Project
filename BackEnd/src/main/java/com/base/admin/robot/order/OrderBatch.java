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
    /** 企得宝商品主数据回填说明（整批） */
    private String goodsLookupNote = "";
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

    public String getGoodsLookupNote() {
        return goodsLookupNote;
    }

    public void setGoodsLookupNote(String goodsLookupNote) {
        this.goodsLookupNote = goodsLookupNote == null ? "" : goodsLookupNote;
    }

    public List<OrderLine> getLines() {
        return lines;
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
