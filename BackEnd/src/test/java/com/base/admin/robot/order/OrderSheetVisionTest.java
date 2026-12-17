package com.base.admin.robot.order;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderSheetVisionTest {

    @Test
    void tallSheetIsSplitSoTheTitleIsReadApartFromTheRows() throws Exception {
        BufferedImage image = new BufferedImage(800, 2400, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        List<OrderSheetVision.Piece> pieces = OrderSheetVision.pieces(out.toByteArray());
        assertTrue(pieces.size() >= 3, String.valueOf(pieces.size()));
        assertEquals("HEADER", pieces.get(0).role());
        assertTrue(pieces.stream().filter(piece -> "BODY".equals(piece.role())).count() >= 2);
    }

    @Test
    void headerNameReplacesAMisreadSalesNameAndOverlapRowsStayOnce() {
        String header = """
                发货单-线下客服颖儿
                序号\t发件人\t电话\t收货人\t电话\t收货地址\t产品名称\t单价\t数量\t金额\t备注
                """;
        String upper = """
                营业员：丽儿
                序号\t发件人\t电话\t收货人\t电话\t收货地址\t产品名称\t单价\t数量\t金额\t备注
                1\t小巴依\t4000005181\t郭兴元\t15991856206\t陕西省西安市雁塔区兰亭南街9号楼10904室 收件人：王丽彩\t草饲牛精选\t899\t1\t899
                2\t小巴依\t4000005181\t邹敏\t15873356997\t湖南省株洲市荷塘区\t乳羔羊全羊\t899\t3\t2697
                """;
        String lower = """
                2\t小巴依\t4000005181\t邹敏\t15873356997\t湖南省株洲市荷塘区\t乳羔羊全羊\t899\t3\t2697
                3\t小巴依\t4000005181\t王志岐\t15769457887\t新疆喀什\t草饲牛精选\t899\t1\t899\t哈泥提
                积分到：3999989429
                """;
        String merged = OrderSheetVision.merge(header, List.of(upper, lower));
        assertTrue(merged.startsWith("营业员：颖儿"), merged);
        assertFalse(merged.contains("丽儿"), merged);
        assertEquals(1, count(merged, "邹敏"));
        assertTrue(merged.contains("王志岐"));
        assertTrue(merged.contains("收件人：王丽彩"));
        assertTrue(merged.contains("积分到：3999989429"));

        OrderFileContentParser parser = new OrderFileContentParser(new OrderShipSheetParser(), new OrderTextParser());
        OrderBatch batch = OrderWindowMerger.merge(parser.parseRecognizedText(merged), new OrderTextParser()::parse);
        assertEquals("颖儿", batch.getSalesperson());
        assertEquals("3999989429", batch.getMemberMobile());
        assertEquals(3, batch.getLines().size());
        assertEquals("颖儿", batch.getLines().get(0).getSalesperson());
        assertTrue(batch.getLines().get(0).getRawAddress().contains("收件人：王丽彩"));
        assertFalse(batch.getLines().get(0).getRawAddress().contains("草饲牛精选"));
    }

    private static int count(String text, String token) {
        int n = 0;
        int at = 0;
        while ((at = text.indexOf(token, at)) >= 0) {
            n++;
            at += token.length();
        }
        return n;
    }
}
