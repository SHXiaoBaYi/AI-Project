package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 收到文件消息后立刻下载并解析。downloadCode 会过期，不能等到生成发货单时再取。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderFileIngestService {

    private final OrderDingTalkFileClient fileClient;
    private final OrderFileContentParser fileParser;
    private final OrderGroupMessageStore groupMessageStore;
    private final OrderInboxService orderInboxService;
    private final OrderTextParser textParser;

    public record IngestResult(int blocks, String error) {
    }

    public IngestResult ingest(String conversationId, String msgId, String staffId, String senderNick,
                               String downloadCode, String fileName, String robotCode, Long createAt) {
        OrderDingTalkFileClient.Download downloaded = fileClient.download(downloadCode, robotCode);
        if (!downloaded.ok()) {
            return new IngestResult(0, downloaded.error());
        }
        List<String> texts = fileParser.parseToOrderTexts(fileName, downloaded.bytes());
        if (texts.isEmpty()) {
            return new IngestResult(0, "文件「" + (fileName == null ? "" : fileName) + "」未解析出订单内容");
        }
        int n = 0;
        String nick = senderNick == null ? "" : senderNick;
        String senderType = (nick.contains("小灵通") || nick.contains("机器人")) ? "bot" : "user";
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            if (!StringUtils.hasText(text)) {
                continue;
            }
            String id = (StringUtils.hasText(msgId) ? msgId.trim() : "file") + "-" + i;
            groupMessageStore.remember(conversationId, id, staffId, nick, senderType, text, createAt);
            if (textParser.looksLikeOrderText(text) || (text.contains("收件人") && text.contains("地址"))) {
                orderInboxService.collect(conversationId, staffId, text);
            }
            n++;
        }
        log.info("ingested order file cid={} name={} blocks={}", conversationId, fileName, n);
        return new IngestResult(n, "");
    }
}
