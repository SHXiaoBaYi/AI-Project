package com.base.admin.robot.order;

import com.base.admin.service.AiChatService;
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
    private final AiChatService aiChatService;

    public record IngestResult(int blocks, String error, List<String> texts, byte[] spreadsheet, String rawText) {
        public IngestResult(int blocks, String error) {
            this(blocks, error, List.of(), null, "");
        }

        public IngestResult(int blocks, String error, List<String> texts) {
            this(blocks, error, texts, null, "");
        }

        public IngestResult(int blocks, String error, List<String> texts, byte[] spreadsheet) {
            this(blocks, error, texts, spreadsheet, "");
        }
    }

    public IngestResult ingest(String conversationId, String msgId, String staffId, String senderNick,
                               String downloadCode, String fileName, String robotCode, Long createAt) {
        return ingest(conversationId, msgId, staffId, senderNick, downloadCode, fileName, robotCode, createAt, true);
    }

    /**
     * @param storeParsed 发货单单聊改为补全后再入库，这里只解析不落原文
     */
    public IngestResult ingest(String conversationId, String msgId, String staffId, String senderNick,
                               String downloadCode, String fileName, String robotCode, Long createAt,
                               boolean storeParsed) {
        OrderDingTalkFileClient.Download downloaded = fileClient.download(downloadCode, robotCode);
        if (!downloaded.ok()) {
            return new IngestResult(0, downloaded.error());
        }
        List<String> texts;
        String raw;
        if (OrderFileContentParser.looksLikeImage(fileName, downloaded.bytes())) {
            raw = aiChatService.transcribeOrderImage(
                    downloaded.bytes(), OrderFileContentParser.imageMime(fileName, downloaded.bytes()));
            texts = fileParser.parseRecognizedText(raw);
            if (texts.isEmpty() && StringUtils.hasText(raw)
                    && (raw.contains("收件人") || raw.contains("收货人")) && raw.contains("地址")) {
                texts = List.of(raw.trim());
            }
        } else {
            raw = fileParser.extractPlain(fileName, downloaded.bytes());
            texts = fileParser.parseToOrderTexts(fileName, downloaded.bytes());
        }
        if (StringUtils.hasText(fileName) && StringUtils.hasText(raw) && !raw.startsWith("文件名：")) {
            raw = "文件名：" + fileName.trim() + "\n" + raw;
        }
        byte[] sheet = isSpreadsheet(fileName) ? downloaded.bytes() : null;
        if (texts.isEmpty() && !StringUtils.hasText(raw)) {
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
            if (storeParsed) {
                groupMessageStore.remember(conversationId, id, staffId, nick, senderType, text, createAt);
                // 文件里解析出的块一律入库，供上一段 A/B 出表（不要求正文再命中话术规则）
                orderInboxService.collectParsed(conversationId, staffId, text);
            }
            n++;
        }
        log.info("ingested order file cid={} name={} blocks={}", conversationId, fileName, n);
        return new IngestResult(n, "", texts, sheet, raw == null ? "" : raw);
    }

    private static boolean isSpreadsheet(String fileName) {
        String name = fileName == null ? "" : fileName.toLowerCase();
        return name.endsWith(".xlsx") || name.endsWith(".xls") || name.endsWith(".xlsm") || name.endsWith(".et");
    }
}
