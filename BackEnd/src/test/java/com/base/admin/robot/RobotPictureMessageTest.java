package com.base.admin.robot;

import com.dingtalk.open.app.api.models.bot.ChatbotMessage;
import com.dingtalk.open.app.api.models.bot.MessageContent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RobotPictureMessageTest {

    @Test
    void richTextAtAndPictureKeepsTheImage() {
        MessageContent at = new MessageContent();
        at.setText("@小灵通");
        MessageContent picture = new MessageContent();
        picture.setType("picture");
        picture.setDownloadCode("dl-1");
        picture.setPictureDownloadCode("pic-1");
        MessageContent content = new MessageContent();
        content.setRichText(List.of(at, picture));
        ChatbotMessage message = new ChatbotMessage();
        message.setMsgtype("richText");
        message.setContent(content);

        assertEquals(List.of("dl-1", "pic-1"), RobotIngressService.pictureDownloadCodes(message));
    }

    @Test
    void pictureMessageUsesDownloadCode() {
        MessageContent content = new MessageContent();
        content.setPictureDownloadCode("only-pic");
        ChatbotMessage message = new ChatbotMessage();
        message.setMsgtype("picture");
        message.setContent(content);

        assertEquals(List.of("only-pic"), RobotIngressService.pictureDownloadCodes(message));
    }

    @Test
    void recognizedBodyUsesParsedTextThenRawWithoutFileName() {
        assertEquals("收件人：李巧玉\n地址：杭州",
                RobotIngressService.recognizedOrderBody(List.of("收件人：李巧玉\n地址：杭州"),
                        List.of("文件名：screenshot.png\n不要用这段")));
        assertEquals("收件人：李巧玉\n地址：杭州",
                RobotIngressService.recognizedOrderBody(List.of(),
                        List.of("文件名：screenshot.png\n收件人：李巧玉\n地址：杭州")));
        assertTrue(RobotIngressService.recognizedOrderBody(List.of("文件名：screenshot.png"), List.of()).isEmpty());
    }
}
