package com.base.admin.robot.order;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 小批量标准文本解析（发件人/收件人N/地址/产品/款已付/积分/营业员）。
 */
@Component
public class OrderTextParser {

    private static final Pattern RECEIVER_HEAD = Pattern.compile(
            "^收(?:件|货)人\\s*(\\d*)\\s*[:：]\\s*(.+)$");
    private static final Pattern SENDER_HEAD = Pattern.compile(
            "^(?:发件人|发货人|寄件人)\\s*[:：]\\s*(.+)$");
    private static final Pattern ADDRESS_LINE = Pattern.compile(
            "^地址\\s*[:：]\\s*(.+)$");
    private static final Pattern PRODUCT_LINE = Pattern.compile(
            "^产品\\s*[:：]?\\s*$");
    private static final Pattern QTY = Pattern.compile(
            "^(.+?)\\s*(\\d+(?:\\.\\d+)?)\\s*件\\s*$");
    private static final Pattern PAY = Pattern.compile(
            "款已付\\s*[:：]?\\s*(.+)");
    private static final Pattern MEMBER = Pattern.compile(
            "积分到\\s*[:：]?\\s*(.+)");
    /** 「积分：韩新刚15578870101」和「积分到」是同一件事。 */
    private static final Pattern MEMBER_SHORT = Pattern.compile(
            "^积分\\s*[:：]\\s*(.+)");
    /** 「新办会员：韦女士15309911525」和「新办会员何文13923476640」都是会员。「新办会员/积分」不是这个标签。 */
    private static final Pattern NEW_MEMBER = Pattern.compile(
            "^新办会员(?:\\s*[:：]\\s*|\\s+)(.+)$");
    /** 「扣款25001368」「款扣肉票22175447」都是会员号，不是商品，也不是付款说明。 */
    private static final Pattern MEMBER_NO = Pattern.compile(
            "^(?:扣款(?:会员号|会员)?|款扣肉票)\\s*[:：]?\\s*(\\d{4,})\\s*[；;。.]?\\s*(.*)$");
    private static final Pattern SALES = Pattern.compile(
            "^(?:营业员|销售员)\\s*[:：]?\\s*(.+)$|^销售\\s*[:：]\\s*(.+)$");
    private static final Pattern REMARK = Pattern.compile(
            "^备注\\s*[:：]\\s*(.+)$");
    /** 地址里的「收件人：王丽彩」不是新的一单，要留在地址末尾。 */
    private static final Pattern ADDRESS_RECEIVER_NOTE = Pattern.compile(
            "((?:收件人|收货人)(?:姓名)?\\s*[:：]\\s*[\\u4e00-\\u9fa5·]{1,16})");

    private static void applyMember(OrderBatch batch, String memberText) {
        String text = memberText == null ? "" : memberText.replaceFirst("^[\\s:：]+", "").trim();
        if (!StringUtils.hasText(text)) {
            return;
        }
        String[] nm = OrderAddressEngine.splitNameMobile(text);
        if (StringUtils.hasText(nm[0])) {
            batch.setMemberName(nm[0]);
        }
        if (StringUtils.hasText(nm[1])) {
            batch.setMemberMobile(nm[1]);
        } else {
            batch.setMemberMobile(text);
        }
    }

    /** 一条消息里有几段「发件人」。末尾的款已付、积分到、营业员是这几段共用的。 */
    public int senderBlockCount(String text) {
        if (!StringUtils.hasText(text)) {
            return 0;
        }
        int count = 0;
        for (String raw : text.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String line = raw == null ? "" : raw.trim();
            if (SENDER_HEAD.matcher(line).find()) {
                count++;
            }
        }
        return count;
    }

    public boolean looksLikeOrderText(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String t = text.replace("\r\n", "\n");
        boolean hasReceiver = t.contains("收件人") || t.contains("收货人");
        boolean hasAddress = t.contains("地址");
        boolean hasProduct = t.contains("产品") || t.contains("件");
        return hasReceiver && hasAddress && hasProduct;
    }

    public OrderBatch parse(String text) {
        OrderBatch batch = new OrderBatch();
        if (!StringUtils.hasText(text)) {
            return batch;
        }
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        String senderName = "";
        String senderMobile = "";
        ReceiverDraft draft = null;
        boolean inProducts = false;
        List<ReceiverDraft> drafts = new ArrayList<>();

        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (!StringUtils.hasText(line)) {
                continue;
            }
            Matcher pay = PAY.matcher(line);
            if (pay.find()) {
                flush(drafts, draft);
                draft = null;
                inProducts = false;
                String rest = pay.group(1).trim();
                int newMemberAt = rest.indexOf("新办会员");
                if (newMemberAt >= 0) {
                    applyMember(batch, rest.substring(newMemberAt + "新办会员".length()));
                    rest = rest.substring(0, newMemberAt).trim();
                }
                batch.setPayTime(rest);
                continue;
            }
            Matcher memberNo = MEMBER_NO.matcher(line);
            if (memberNo.matches()) {
                batch.setMemberMobile(memberNo.group(1));
                String rest = memberNo.group(2) == null ? "" : memberNo.group(2).trim();
                if (StringUtils.hasText(rest) && !StringUtils.hasText(batch.getFooterRemark())) {
                    batch.setFooterRemark(rest);
                }
                inProducts = false;
                continue;
            }
            Matcher member = MEMBER.matcher(line);
            boolean memberHit = member.find();
            Matcher memberShort = MEMBER_SHORT.matcher(line);
            boolean shortHit = !memberHit && memberShort.matches();
            Matcher newMember = NEW_MEMBER.matcher(line);
            String labeledMember = OrderRetailExtras.memberValue(line);
            if (memberHit || shortHit || newMember.matches() || labeledMember != null) {
                flush(drafts, draft);
                draft = null;
                inProducts = false;
                String memberText = memberHit ? member.group(1).trim()
                        : shortHit ? memberShort.group(1).trim()
                        : newMember.matches() ? newMember.group(1).trim() : labeledMember;
                applyMember(batch, memberText);
                continue;
            }
            Matcher sales = SALES.matcher(line);
            if (sales.find()) {
                flush(drafts, draft);
                draft = null;
                inProducts = false;
                batch.setSalesperson(StringUtils.hasText(sales.group(1)) ? sales.group(1).trim() : sales.group(2).trim());
                continue;
            }
            Matcher remark = REMARK.matcher(line);
            if (remark.find()) {
                String value = remark.group(1).trim();
                if (draft != null) {
                    draft.remark = value;
                } else if (!drafts.isEmpty()) {
                    batch.setFooterRemark(value);
                    for (ReceiverDraft d : drafts) {
                        if (!StringUtils.hasText(d.remark)) {
                            d.remark = value;
                        }
                    }
                } else {
                    batch.setFooterRemark(value);
                }
                inProducts = false;
                continue;
            }
            Matcher sender = SENDER_HEAD.matcher(line);
            if (sender.find()) {
                flush(drafts, draft);
                draft = null;
                inProducts = false;
                String[] nm = OrderAddressEngine.splitNameMobile(sender.group(1).trim());
                senderName = nm[0];
                senderMobile = nm[1];
                continue;
            }
            Matcher receiver = RECEIVER_HEAD.matcher(line);
            if (receiver.find()) {
                String receiverBody = receiver.group(2).trim();
                String[] named = OrderAddressEngine.splitNameMobile(receiverBody);
                boolean addressNote = !StringUtils.hasText(named[1])
                        && receiverBody.matches("[\\u4e00-\\u9fa5·]{1,16}")
                        && draft != null
                        && StringUtils.hasText(draft.receiverMobile);
                if (addressNote) {
                    String note = "收件人：" + receiverBody;
                    if (!draft.address.contains(note)) {
                        draft.address = (draft.address + " " + note).trim();
                    }
                    continue;
                }
                flush(drafts, draft);
                draft = new ReceiverDraft();
                String[] nm = OrderAddressEngine.splitNameMobile(receiver.group(2).trim());
                draft.receiverName = nm[0];
                draft.receiverMobile = nm[1];
                draft.senderName = senderName;
                draft.senderMobile = senderMobile;
                inProducts = false;
                continue;
            }
            Matcher addr = ADDRESS_LINE.matcher(line);
            if (addr.find() && draft != null) {
                String previousNote = receiverNote(draft.address);
                draft.address = addr.group(1).trim().replaceAll("[；;]+$", "");
                if (StringUtils.hasText(previousNote) && !draft.address.contains(previousNote)) {
                    draft.address = (draft.address + " " + previousNote).trim();
                }
                inProducts = false;
                continue;
            }
            if (OrderRetailExtras.isExtra(line)) {
                OrderRetailExtras.add(batch, line);
                inProducts = false;
                continue;
            }
            if (PRODUCT_LINE.matcher(line).matches()) {
                inProducts = true;
                continue;
            }
            String productLine = line.replaceAll("[，。！？、；;!?,.]+$", "").trim();
            if (draft != null && (inProducts || QTY.matcher(productLine).matches() || OrderRetailExtras.isProductLine(line))) {
                Matcher q = QTY.matcher(productLine);
                if (q.matches()) {
                    String product = q.group(1).trim().replaceFirst("^(?:产品|商品|品名|商品名称)\\s*[:：]\\s*", "");
                    draft.products.add(new ProductDraft(product, new BigDecimal(q.group(2)), true));
                    inProducts = true;
                } else if (inProducts && (OrderRetailExtras.looksLikeLooseProduct(line)
                        || OrderRetailExtras.looksLikeProductFragment(line))) {
                    draft.products.add(new ProductDraft(productLine, BigDecimal.ONE, false));
                } else {
                    OrderRetailExtras.add(batch, line);
                }
            } else {
                OrderRetailExtras.add(batch, line);
            }
        }
        flush(drafts, draft);

        int seq = 0;
        for (ReceiverDraft d : drafts) {
            peelProductTail(d);
            if (d.products.isEmpty()) {
                OrderLine line = baseLine(++seq, d);
                line.setProductName("");
                line.setQuantity(BigDecimal.ONE);
                batch.getLines().add(line);
                continue;
            }
            boolean first = true;
            for (ProductDraft p : d.products) {
                OrderLine line = baseLine(first ? ++seq : seq, d);
                if (!first) {
                    // 同收件人多品：序号只标首行视觉上，这里仍递增内部行但 seq 同号便于发货单合并展示
                    line.setSeq(seq);
                }
                first = false;
                line.setProductName(p.name);
                line.setQuantity(p.qty);
                line.setQuantityStated(p.stated);
                batch.getLines().add(line);
            }
        }
        if (!StringUtils.hasText(batch.getMemberName()) && !StringUtils.hasText(batch.getMemberMobile())
                && (StringUtils.hasText(senderName) || StringUtils.hasText(senderMobile))) {
            batch.setMemberName(senderName);
            batch.setMemberMobile(senderMobile);
        }
        stampIdentity(batch);
        return batch;
    }

    /**
     * 「提货：毛志新18054652286；剩余3件」是提货人和库存剩余，不是商品，数量也不是订单数量。
     */
    public static boolean isPickupStock(String line) {
        if (!StringUtils.hasText(line)) {
            return false;
        }
        String text = line.trim();
        return text.matches("^(?:提货|自提|取货)\\s*[:：].*")
                || text.matches("^剩余\\s*(?:\\d+(?:\\.\\d+)?\\s*件)?\\s*$")
                || text.matches(".*[；;]\\s*剩余\\s*\\d+(?:\\.\\d+)?\\s*件?\\s*$");
    }

    /** 地址末尾如果粘了商品和数量，从地址里拿掉，收件人说明留在地址里。 */
    static void peelProductTail(ReceiverDraft draft) {
        if (draft == null || draft.products == null || draft.products.isEmpty()) {
            return;
        }
        String address = draft.address == null ? "" : draft.address;
        for (ProductDraft product : draft.products) {
            address = cutProduct(address, product.name);
        }
        draft.address = address;
    }

    public static String cutProduct(String address, String product) {
        if (!StringUtils.hasText(address)) {
            return "";
        }
        String note = receiverNote(address);
        String working = StringUtils.hasText(note) ? removeNote(address) : address;
        String kept = stripProductQty(working, product);
        if (StringUtils.hasText(note) && !kept.contains(note)) {
            kept = (kept + " " + note).trim();
        }
        return kept;
    }

    /** 备注或商品格里的「收件人：姓名」挪回地址，真正的备注留在备注。 */
    public static void keepReceiverNote(OrderLine line) {
        if (line == null) {
            return;
        }
        boolean fromRemark = StringUtils.hasText(receiverNote(line.getRemark()));
        String note = fromRemark ? receiverNote(line.getRemark()) : receiverNote(line.getProductName());
        if (!StringUtils.hasText(note)) {
            return;
        }
        String address = line.getRawAddress() == null ? "" : line.getRawAddress();
        if (!address.contains(note)) {
            line.setRawAddress((address + " " + note).trim());
        }
        if (fromRemark) {
            line.setRemark(removeNote(line.getRemark()));
        } else if (StringUtils.hasText(removeNote(line.getProductName()))) {
            line.setProductName(removeNote(line.getProductName()));
        }
    }

    private static String removeNote(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        Matcher matcher = ADDRESS_RECEIVER_NOTE.matcher(text);
        if (!matcher.find()) {
            return text.trim();
        }
        return (text.substring(0, matcher.start()) + " " + text.substring(matcher.end()))
                .replaceAll("\\s+", " ").trim();
    }

    static String receiverNote(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        Matcher matcher = ADDRESS_RECEIVER_NOTE.matcher(text);
        if (!matcher.find()) {
            return "";
        }
        return matcher.group(1).replaceAll("\\s+", "").replace(":", "：");
    }

    private static String stripProductQty(String address, String product) {
        if (!StringUtils.hasText(address) || !StringUtils.hasText(product)) {
            return address == null ? "" : address.trim();
        }
        String name = product.trim();
        int at = address.lastIndexOf(name);
        if (at <= 0) {
            return address.trim();
        }
        String tail = address.substring(at + name.length()).trim();
        if (!tail.isEmpty() && !tail.matches("(?:\\d+(?:\\.\\d+)?\\s*){1,6}(?:件|个)?")) {
            return address.trim();
        }
        return address.substring(0, at).replaceAll("[\\s,，;；]+$", "").trim();
    }

    /** 营业员、积分到、会员写在整单末尾。收集列表按行读取，必须抄到每一行。 */
    private static void stampIdentity(OrderBatch batch) {
        if (batch == null || batch.getLines() == null) {
            return;
        }
        String memberName = batch.getMemberName() == null ? "" : batch.getMemberName().trim();
        String memberMobile = batch.getMemberMobile() == null ? "" : batch.getMemberMobile().trim();
        String sales = batch.getSalesperson() == null ? "" : batch.getSalesperson().trim();
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            if (!StringUtils.hasText(line.getMemberName()) && StringUtils.hasText(memberName)) {
                line.setMemberName(memberName);
            }
            if (!StringUtils.hasText(line.getBuyerNick()) && StringUtils.hasText(memberMobile)) {
                line.setBuyerNick(memberMobile);
            }
            if (!StringUtils.hasText(line.getSalesperson()) && StringUtils.hasText(sales)) {
                line.setSalesperson(sales);
            }
            fillSenderAsMember(line);
        }
    }

    /** 没识别到会员姓名时，用发货人姓名。已有会员号时不改会员号。 */
    static void fillSenderAsMember(OrderLine line) {
        if (line == null) {
            return;
        }
        fillMemberNameFromSender(line);
        if (StringUtils.hasText(line.getBuyerNick())) {
            return;
        }
        String senderName = line.getSenderName() == null ? "" : line.getSenderName().trim();
        String senderMobile = line.getSenderMobile() == null ? "" : line.getSenderMobile().trim();
        String[] glued = OrderAddressEngine.splitNameMobile(senderName + senderMobile);
        String mobile = StringUtils.hasText(senderMobile) ? senderMobile : glued[1];
        if (StringUtils.hasText(mobile)) {
            line.setBuyerNick(mobile.trim());
        }
    }

    /** 会员名称空着、这一行又有发货人时，ERP 会员名称用发货人。 */
    static void fillMemberNameFromSender(OrderLine line) {
        if (line == null || StringUtils.hasText(line.getMemberName())) {
            return;
        }
        String senderName = line.getSenderName() == null ? "" : line.getSenderName().trim();
        String senderMobile = line.getSenderMobile() == null ? "" : line.getSenderMobile().trim();
        String[] glued = OrderAddressEngine.splitNameMobile(senderName + senderMobile);
        String name = StringUtils.hasText(senderName) ? senderName : glued[0];
        String mobile = StringUtils.hasText(senderMobile) ? senderMobile : glued[1];
        if (StringUtils.hasText(mobile) && name.contains(mobile)) {
            name = OrderAddressEngine.splitNameMobile(name)[0];
        }
        name = name.trim();
        if (StringUtils.hasText(name) && !name.equals(mobile)) {
            line.setMemberName(name);
        }
    }

    private static OrderLine baseLine(int seq, ReceiverDraft d) {
        OrderLine line = new OrderLine();
        line.setSeq(seq);
        line.setSenderName(d.senderName);
        line.setSenderMobile(d.senderMobile);
        line.setReceiverName(d.receiverName);
        line.setReceiverMobile(d.receiverMobile);
        line.setRawAddress(d.address);
        line.setRemark(d.remark);
        return line;
    }

    private static void flush(List<ReceiverDraft> drafts, ReceiverDraft draft) {
        if (draft != null) {
            drafts.add(draft);
        }
    }

    private static final class ReceiverDraft {
        String senderName = "";
        String senderMobile = "";
        String receiverName = "";
        String receiverMobile = "";
        String address = "";
        String remark = "";
        List<ProductDraft> products = new ArrayList<>();
    }

    private record ProductDraft(String name, BigDecimal qty, boolean stated) {
    }
}
