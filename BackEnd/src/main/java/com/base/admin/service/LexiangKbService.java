package com.base.admin.service;

import com.base.admin.domain.dto.LexiangKbSummarizeItemDTO;
import com.base.admin.domain.vo.LexiangKbContentVO;
import com.base.admin.domain.vo.LexiangKbHitVO;
import com.base.admin.domain.vo.LexiangKbNodeVO;
import com.base.admin.domain.vo.LexiangKbSummaryVO;
import com.base.admin.exception.BusinessException;
import com.base.admin.lexiang.LexiangAccess;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 读取乐享知识库真实内容，并用已配置的 DeepSeek 总结选中的线上文档。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LexiangKbService {

    private static final String API_ROOT = "https://lxapi.lexiangla.com";
    private static final int LIST_LIMIT = 50;
    private static final int CONTENT_LIMIT = 20000;
    private static final int PICTURE_LIMIT = 5;
    private static final int PICTURE_TEXT_LIMIT = 4000;
    private static final Pattern KB_FILE_ID = Pattern.compile("/kb_files/([A-Za-z0-9]{16,64})");
    private static final Pattern ASSET_ID = Pattern.compile("/assets/([A-Za-z0-9]{16,64})");
    private static final Pattern FILE_ID_ATTR = Pattern.compile("data-file-id=[\"']([A-Za-z0-9]{16,64})[\"']");
    private static final Pattern ASSET_ID_ATTR = Pattern.compile("data-asset-id=[\"']([A-Za-z0-9]{16,64})[\"']");
    private static final int SUMMARY_DOC_LIMIT = 15000;
    private static final int SUMMARY_TOTAL_LIMIT = 45000;

    private final LexiangTokenService tokenService;
    private final LexiangUserService userService;
    private final AiChatService aiChatService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    /** 用当前登录人的乐享帐号搜索，乐享只返回这个成员有权限的知识。 */
    public List<LexiangKbHitVO> searchReadable(String query) {
        String text = query == null ? "" : query.trim();
        if (!StringUtils.hasText(text)) {
            throw new BusinessException("请填写要查找的内容");
        }
        if (text.length() > 200) {
            throw new BusinessException("查找内容不超过 200 字");
        }
        ObjectNode body = mapper.createObjectNode();
        body.put("query", text);
        body.put("top_n", 10);
        JsonNode root = postJson("/cgi-bin/v1/ai/search", body);
        JsonNode listNode = root.path("data").path("list");
        List<LexiangKbHitVO> list = new ArrayList<>();
        if (listNode.isArray()) {
            for (JsonNode item : listNode) {
                LexiangKbHitVO vo = new LexiangKbHitVO();
                vo.setTitle(item.path("title").asText(""));
                vo.setContent(item.path("content").asText(""));
                vo.setUrl(item.path("url").asText(""));
                vo.setFileType(item.path("file_type").asText(""));
                vo.setEntryId(entryIdFromUrl(vo.getUrl()));
                if (StringUtils.hasText(vo.getTitle()) || StringUtils.hasText(vo.getContent())) {
                    list.add(vo);
                }
            }
        }
        return list;
    }

    /** 不带关键词，按当前成员身份列出其可见知识。乐享按 x-staff-id 做权限过滤。 */
    public List<LexiangKbHitVO> listReadable() {
        List<LexiangKbHitVO> list = new ArrayList<>();
        String pageToken = "";
        for (int page = 0; page < 5 && list.size() < 500; page++) {
            ObjectNode body = mapper.createObjectNode();
            body.put("limit", 100);
            body.put("sort_by", "-edited_at");
            if (StringUtils.hasText(pageToken)) {
                body.put("page_token", pageToken);
            }
            JsonNode root = postJson("/cgi-bin/v1/kb/entries/search", body);
            list.addAll(readHits(root));
            pageToken = root.path("meta").path("page_token").asText("");
            if (!StringUtils.hasText(pageToken)) {
                break;
            }
        }
        return list;
    }

    private List<LexiangKbHitVO> readHits(JsonNode root) {
        JsonNode listNode = root.path("data");
        if (listNode.isObject()) {
            listNode = listNode.path("list");
        }
        List<LexiangKbHitVO> list = new ArrayList<>();
        if (!listNode.isArray()) {
            return list;
        }
        for (JsonNode item : listNode) {
            LexiangKbHitVO vo = new LexiangKbHitVO();
            JsonNode attributes = item.path("attributes");
            if (attributes.isObject()) {
                vo.setTitle(attributes.path("name").asText(""));
                String fileType = attributes.path("file_type").asText("");
                if (!StringUtils.hasText(fileType)) {
                    fileType = attributes.path("entry_type").asText("");
                }
                vo.setFileType(fileType);
                vo.setEntryId(item.path("id").asText(""));
            } else {
                vo.setTitle(item.path("title").asText(""));
                vo.setContent(item.path("content").asText(""));
                vo.setUrl(item.path("url").asText(""));
                vo.setFileType(item.path("file_type").asText(""));
                vo.setEntryId(entryIdFromUrl(vo.getUrl()));
            }
            if (StringUtils.hasText(vo.getEntryId()) && !StringUtils.hasText(vo.getUrl())) {
                vo.setUrl(openUrl(vo.getEntryId()));
            }
            if (StringUtils.hasText(vo.getTitle()) || StringUtils.hasText(vo.getEntryId())) {
                list.add(vo);
            }
        }
        return list;
    }

    /** 绑定前核对乐享员工帐号是否存在。这个接口只认应用凭证，不代表该成员的知识权限。 */
    public String lookupStaffName(String staffId) {
        String account = requireStaffAccount(staffId);
        JsonNode root = getJsonAsApp("/cgi-bin/v1/contact/user/get?staff_id=" + encode(account));
        int code = root.path("code").asInt(0);
        if (code != 0) {
            String msg = root.path("msg").asText("");
            throw new BusinessException(StringUtils.hasText(msg) ? msg : "乐享没有这个员工帐号");
        }
        String name = root.path("data").path("name").asText("");
        return StringUtils.hasText(name) ? name : account;
    }

    public List<LexiangKbNodeVO> listEntries(String spaceId, String parentId) {
        String id = requireId(spaceId, "知识库 ID");
        StringBuilder path = new StringBuilder("/cgi-bin/v1/kb/entries?space_id=")
                .append(encode(id))
                .append("&limit=")
                .append(LIST_LIMIT);
        if (StringUtils.hasText(parentId)) {
            path.append("&parent_id=").append(encode(requireId(parentId, "父节点 ID")));
        }
        JsonNode root = getJson(path.toString());
        List<LexiangKbNodeVO> list = new ArrayList<>();
        for (JsonNode item : root.path("data")) {
            LexiangKbNodeVO vo = node(item);
            if (StringUtils.hasText(vo.getId())) {
                list.add(vo);
            }
        }
        return list;
    }

    public LexiangKbContentVO content(String entryId) {
        return readContent(entryId, null);
    }

    private LexiangKbContentVO readContent(String entryId, String visionProvider) {
        String id = requireId(entryId, "知识节点 ID");
        JsonNode detail = getJson("/cgi-bin/v1/kb/entries/" + encode(id));
        JsonNode data = detail.path("data");
        JsonNode attributes = data.path("attributes");
        String type = attributes.path("entry_type").asText("");
        String fileType = attributes.path("file_type").asText("");
        LexiangKbContentVO vo = new LexiangKbContentVO();
        vo.setId(data.path("id").asText(id));
        vo.setName(attributes.path("name").asText(""));
        vo.setEntryType(StringUtils.hasText(fileType) ? fileType : type);
        vo.setOpenUrl(openUrl(id));
        vo.setDownloadUrl(firstDownload(detail));
        if (!"page".equals(type) && !"smartsheet".equals(type) && !"folder".equals(type)) {
            JsonNode file = getJsonQuiet("/cgi-bin/v1/kb/files/" + encode(id));
            if (!StringUtils.hasText(vo.getDownloadUrl())) {
                vo.setDownloadUrl(firstDownload(file));
            }
            String fileName = file == null ? "" : file.path("data").path("attributes").path("name").asText("");
            if (fileName.contains(".")) {
                vo.setName(fileName);
            }
        }
        if (!vo.getName().contains(".")) {
            String ext = extensionFromUrl(vo.getDownloadUrl());
            if (StringUtils.hasText(ext)) {
                vo.setName(vo.getName() + ext);
            }
        }
        vo.setImage(imageName(vo.getName()));
        if ("folder".equals(type) || "root".equals(type)) {
            return vo;
        }
        String parseStatus = attributes.path("parse_status").asText("");
        String text = "";
        String kind = "";
        if ("page".equals(type) || "smartsheet".equals(type)) {
            text = pageText(id, visionProvider);
            if (StringUtils.hasText(text)) {
                kind = "page";
            }
        }
        boolean media = isMedia(type, vo.getName()) || isMedia(fileType, vo.getName());
        boolean link = "flink".equals(type) || "flink".equals(fileType) || "link".equals(type);
        if (!StringUtils.hasText(text) && !"page".equals(type)) {
            text = parsedText(id);
            if (StringUtils.hasText(text)) {
                kind = Boolean.TRUE.equals(vo.getImage()) || "image".equals(type) ? "ocr" : "parsed";
            }
        }
        if (!StringUtils.hasText(text) && (media || "video".equals(type) || "audio".equals(type))) {
            text = asrText(id);
            if (StringUtils.hasText(text)) {
                kind = "asr";
            }
        }
        if (!StringUtils.hasText(text) && StringUtils.hasText(vo.getDownloadUrl()) && !media) {
            byte[] bytes = downloadBytes(vo.getDownloadUrl());
            if (LexiangFileText.isImage(bytes) || Boolean.TRUE.equals(vo.getImage())) {
                vo.setImage(true);
                text = describePicture(bytes, visionProvider);
                if (StringUtils.hasText(text)) {
                    kind = "ocr";
                }
            } else {
                text = LexiangFileText.extract(vo.getName(), bytes);
                if (StringUtils.hasText(text)) {
                    kind = "file";
                }
            }
        }
        if (!usableRecognition(text) && Boolean.TRUE.equals(vo.getImage()) && StringUtils.hasText(vo.getDownloadUrl()) && !media) {
            String analysis = clip(describePicture(downloadBytes(vo.getDownloadUrl()), visionProvider));
            if (StringUtils.hasText(analysis)) {
                text = (StringUtils.hasText(text) ? text + "\n\n" : "") + "【图片解析】\n" + analysis;
                kind = "ocr";
            }
        }
        if (!StringUtils.hasText(text) && link) {
            String page = linkPage(detail);
            if (StringUtils.hasText(page)) {
                text = page;
                kind = "flink";
            }
        }
        if (!StringUtils.hasText(text)) {
            if ("processing".equals(parseStatus) || "unprocessed".equals(parseStatus)) {
                kind = "pending";
            } else if ("failed".equals(parseStatus) || "unsupported".equals(parseStatus)) {
                kind = "failed";
            }
        }
        vo.setTextKind(kind);
        boolean truncated = text.length() > CONTENT_LIMIT;
        if (truncated) {
            text = text.substring(0, CONTENT_LIMIT);
        }
        vo.setText(text);
        vo.setTruncated(truncated);
        return vo;
    }

    private String pageText(String id, String visionProvider) {
        JsonNode root = getJsonQuiet("/cgi-bin/v1/kb/entries/" + encode(id) + "/content?content_type=html");
        if (root == null) {
            return parsedText(id);
        }
        String html = root.path("data").path("attributes").path("html_content").asText("");
        String text = htmlToText(html);
        String pictures = embeddedMediaText(html, visionProvider);
        String recognized = parsedText(id);
        if (StringUtils.hasText(recognized)) {
            String head = recognized.substring(0, Math.min(48, recognized.length()));
            if (!text.contains(head) && !pictures.contains(head)) {
                pictures = (StringUtils.hasText(pictures) ? pictures + "\n\n" : "") + "【乐享识别】\n" + recognized.trim();
            }
        }
        if (!StringUtils.hasText(pictures)) {
            return text;
        }
        if (!StringUtils.hasText(text)) {
            return pictures;
        }
        return text + "\n\n" + pictures;
    }

    /** 文档内图片先用乐享解析；乐享没有可用结果时，再用 DeepSeek 或通义做图像识别。 */
    private String embeddedMediaText(String html, String visionProvider) {
        List<EmbeddedRef> refs = embeddedRefs(html);
        if (refs.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        int count = 0;
        for (EmbeddedRef ref : refs) {
            if (count >= PICTURE_LIMIT) {
                text.append("【文档中还有更多图片或附件，本次未继续读取】\n");
                break;
            }
            count++;
            String piece = readEmbedded(ref, count, visionProvider);
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(piece);
        }
        return text.toString().trim();
    }

    private String readEmbedded(EmbeddedRef ref, int index, String visionProvider) {
        JsonNode file = ref.file() ? getEither("/cgi-bin/v1/kb/files/" + encode(ref.id())) : null;
        String name = file == null ? "" : file.path("data").path("attributes").path("name").asText("");
        boolean namedImage = imageName(name);
        if (ref.file() && !namedImage && name.contains(".")) {
            String parsed = clip(textOf(getJsonQuiet("/cgi-bin/v1/kb/files/" + encode(ref.id()) + "/parsed-content")));
            if (!StringUtils.hasText(parsed)) {
                parsed = clip(LexiangFileText.extract(name, downloadBytes(firstDownload(file))));
            }
            if (!StringUtils.hasText(parsed)) {
                return "【文中附件" + index + "】\n附件已从乐享取到，但没有抽出文字。";
            }
            return "【文中附件" + index + " " + name + "】\n" + parsed;
        }
        String parsed = ref.file()
                ? clip(textOf(getJsonQuiet("/cgi-bin/v1/kb/files/" + encode(ref.id()) + "/parsed-content")))
                : "";
        if (usableRecognition(parsed)) {
            return "【文中图片" + index + "·乐享识别】\n" + parsed;
        }
        String url = ref.file() ? firstDownload(file) : assetUrl(getEither("/cgi-bin/v1/assets/" + encode(ref.id())));
        byte[] bytes = downloadBytes(url);
        if (bytes == null) {
            if (StringUtils.hasText(parsed)) {
                return "【文中图片" + index + "·乐享识别】\n" + parsed;
            }
            return "【文中图片" + index + "】\n乐享没有返回这张图片的识别结果，也没有下载地址。";
        }
        if (!LexiangFileText.isImage(bytes)) {
            String extracted = clip(LexiangFileText.extract(name, bytes));
            if (StringUtils.hasText(parsed)) {
                return "【文中附件" + index + "】\n" + parsed;
            }
            if (!StringUtils.hasText(extracted)) {
                return "【文中附件" + index + "】\n附件已下载，但没有抽出文字。";
            }
            return "【文中附件" + index + "】\n" + extracted;
        }
        String analysis = clip(describePicture(bytes, visionProvider));
        if (!StringUtils.hasText(analysis)) {
            if (StringUtils.hasText(parsed)) {
                return "【文中图片" + index + "·乐享识别】\n" + parsed;
            }
            return "【文中图片" + index + "】\n乐享没有识别结果，DeepSeek 和通义也没有返回图像识别。";
        }
        if (StringUtils.hasText(parsed)) {
            return "【文中图片" + index + "·图像识别】\n" + analysis + "\n乐享原文：\n" + parsed;
        }
        return "【文中图片" + index + "·图像识别】\n" + analysis;
    }

    private static boolean usableRecognition(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String trimmed = text.trim();
        return trimmed.length() >= 40 && !trimmed.contains("没有可转写的文字");
    }

    private static String clip(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() > PICTURE_TEXT_LIMIT ? trimmed.substring(0, PICTURE_TEXT_LIMIT) : trimmed;
    }

    private String describePicture(byte[] bytes, String visionProvider) {
        if (!LexiangFileText.isImage(bytes)) {
            return "";
        }
        try {
            return aiChatService.describeImage(bytes, imageMime(bytes), visionProvider);
        } catch (Exception ex) {
            log.info("文档图像识别失败 msg={}", ex.getMessage());
            return "";
        }
    }

    private JsonNode getEither(String path) {
        JsonNode node = getJsonQuiet(path);
        if (node != null) {
            return node;
        }
        try {
            return getJsonAsApp(path);
        } catch (BusinessException ex) {
            log.info("乐享内容读取跳过 path={} msg={}", path, ex.getMessage());
            return null;
        }
    }

    private static String assetUrl(JsonNode root) {
        if (root == null) {
            return "";
        }
        String url = root.path("url").asText("");
        if (!StringUtils.hasText(url)) {
            url = root.path("data").path("url").asText("");
        }
        return url;
    }

    private static String imageMime(byte[] bytes) {
        if (bytes.length >= 8 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50) {
            return "image/png";
        }
        if (bytes.length >= 6 && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F') {
            return "image/gif";
        }
        if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[8] == 'W' && bytes[9] == 'E') {
            return "image/webp";
        }
        return "image/jpeg";
    }

    private static List<EmbeddedRef> embeddedRefs(String html) {
        if (!StringUtils.hasText(html)) {
            return List.of();
        }
        List<EmbeddedRef> refs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        collectRefs(html, KB_FILE_ID, true, refs, seen);
        collectRefs(html, FILE_ID_ATTR, true, refs, seen);
        collectRefs(html, ASSET_ID, false, refs, seen);
        collectRefs(html, ASSET_ID_ATTR, false, refs, seen);
        refs.sort(Comparator.comparingInt(EmbeddedRef::position));
        return refs;
    }

    private static void collectRefs(String html, Pattern pattern, boolean file, List<EmbeddedRef> refs, Set<String> seen) {
        Matcher matcher = pattern.matcher(html);
        while (matcher.find()) {
            String id = matcher.group(1);
            if (seen.add((file ? "f:" : "a:") + id)) {
                refs.add(new EmbeddedRef(file, id, matcher.start()));
            }
        }
    }

    private record EmbeddedRef(boolean file, String id, int position) {
    }

    /** 文件、图片、视频的正文以乐享解析接口为准。 */
    private String parsedText(String id) {
        String parsed = textOf(getJsonQuiet("/cgi-bin/v1/kb/entries/" + encode(id) + "/parsed-content"));
        if (StringUtils.hasText(parsed)) {
            return parsed;
        }
        parsed = textOf(getJsonQuiet("/cgi-bin/v1/kb/files/" + encode(id) + "/parsed-content"));
        if (StringUtils.hasText(parsed)) {
            return parsed;
        }
        for (String path : List.of(
                "/cgi-bin/v1/kb/entries/" + encode(id) + "/chunked-content",
                "/cgi-bin/v1/kb/files/" + encode(id) + "/chunked-content")) {
            JsonNode chunks = getJsonQuiet(path);
            String inline = textOf(chunks);
            if (StringUtils.hasText(inline)) {
                return inline;
            }
            String fileUrl = firstLink(chunks, "url");
            if (!StringUtils.hasText(fileUrl)) {
                fileUrl = firstLink(chunks, "download");
            }
            String fromFile = textFile(fileUrl);
            if (StringUtils.hasText(fromFile)) {
                return fromFile;
            }
        }
        return "";
    }

    private String asrText(String id) {
        JsonNode root = getJsonQuiet("/cgi-bin/v1/kb/entries/" + encode(id) + "/parsed-asr-content");
        if (root == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        JsonNode paragraphs = root.path("data").path("attributes").path("parsed_asr_content");
        if (!paragraphs.isArray()) {
            paragraphs = root.path("parsed_asr_content");
        }
        if (paragraphs.isArray()) {
            for (JsonNode paragraph : paragraphs) {
                JsonNode lines = paragraph.path("l");
                if (!lines.isArray()) {
                    continue;
                }
                for (JsonNode line : lines) {
                    String word = line.path("w").asText("");
                    if (StringUtils.hasText(word)) {
                        if (text.length() > 0) {
                            text.append('\n');
                        }
                        text.append(word.trim());
                    }
                }
            }
        }
        if (text.length() == 0) {
            return textOf(root);
        }
        return text.toString();
    }

    private byte[] downloadBytes(String url) {
        if (!StringUtils.hasText(url) || !url.startsWith("https://")) {
            return null;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build();
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() / 100 != 2 || response.body() == null || response.body().length == 0
                    || response.body().length > 20_000_000) {
                return null;
            }
            return response.body();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception ex) {
            log.info("乐享原文件下载失败 msg={}", ex.getMessage());
            return null;
        }
    }

    /** 外链知识（flink）读取链接字段指向的页面文字。 */
    private String linkPage(JsonNode detail) {
        for (String url : linkUrls(detail)) {
            if (url.contains("lexiangla.com") || url.contains("lexiang-asset.com")) {
                continue;
            }
            String body = textFile(url);
            if (!StringUtils.hasText(body)) {
                continue;
            }
            String text = body.contains("<") ? htmlToText(body) : body;
            if (StringUtils.hasText(text)) {
                return text;
            }
        }
        return "";
    }

    private static boolean isMedia(String type, String name) {
        if ("video".equals(type) || "audio".equals(type)) {
            return true;
        }
        String lower = name == null ? "" : name.toLowerCase();
        return lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".avi")
                || lower.endsWith(".mkv") || lower.endsWith(".webm") || lower.endsWith(".wmv")
                || lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".m4a")
                || lower.endsWith(".aac") || lower.endsWith(".flac");
    }

    private static List<String> linkUrls(JsonNode node) {
        List<String> urls = new ArrayList<>();
        collectLinkFields(node, "", urls, 0);
        return urls;
    }

    private static void collectLinkFields(JsonNode node, String key, List<String> urls, int depth) {
        if (node == null || depth > 6) {
            return;
        }
        if (node.isTextual()) {
            String value = node.asText("").trim();
            String name = key == null ? "" : key.toLowerCase();
            boolean linkKey = name.contains("url") || name.contains("link") || name.contains("href") || "target".equals(name);
            if (linkKey && (value.startsWith("https://") || value.startsWith("http://"))) {
                urls.add(value);
            }
            return;
        }
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> collectLinkFields(entry.getValue(), entry.getKey(), urls, depth + 1));
            return;
        }
        if (node.isArray()) {
            node.forEach(child -> collectLinkFields(child, key, urls, depth + 1));
        }
    }

    public LexiangKbSummaryVO summarize(List<LexiangKbSummarizeItemDTO> items, String provider) {
        if (items == null || items.isEmpty()) {
            throw new BusinessException("请先选中知识");
        }
        if (items.size() > 5) {
            throw new BusinessException("一次最多总结 5 条");
        }
        StringBuilder material = new StringBuilder();
        List<String> names = new ArrayList<>();
        int used = 0;
        for (LexiangKbSummarizeItemDTO item : items) {
            String name = item.getTitle() == null ? "" : item.getTitle().trim();
            if (!StringUtils.hasText(name)) {
                throw new BusinessException("知识标题不能为空");
            }
            names.add(name);
            String body = readableText(item, summaryProvider(provider));
            if (body.length() > SUMMARY_DOC_LIMIT) {
                body = body.substring(0, SUMMARY_DOC_LIMIT) + "\n【原文在此处被截断。没有出现的数字和条款不要补。】";
            }
            if (used >= SUMMARY_TOTAL_LIMIT) {
                break;
            }
            if (used + body.length() > SUMMARY_TOTAL_LIMIT) {
                body = body.substring(0, SUMMARY_TOTAL_LIMIT - used);
            }
            used += body.length();
            material.append("【").append(name).append("】\n").append(body).append("\n\n");
        }
        if (!StringUtils.hasText(material.toString())) {
            throw new BusinessException("选中的知识没有读到可核对的正文");
        }
        String summary = aiChatService.chat(
                "你是企业知识库助手。材料是乐享接口返回的知识内容，只根据这些内容汇总，用中文。"
                        + "数字、日期、表头以乐享返回的文字为准，不要换算，不要补没有写出的内容。"
                        + "标明乐享尚未返回正文的材料，不要编造。"
                        + "材料里的「乐享识别」和「图像识别」是图片解析结果，总结时要写出主旨、风格、内容、光线氛围、环境。"
                        + "图中文字和数字以解析结果里列出的原文为准，没有列出的不要补。"
                        + "先写结论，再列要点，每条要点能在材料里对上。",
                material.toString(),
                summaryProvider(provider),
                0.1);
        LexiangKbSummaryVO vo = new LexiangKbSummaryVO();
        vo.setSummary(summary);
        vo.setDocumentNames(names);
        return vo;
    }

    private static String summaryProvider(String provider) {
        if (!StringUtils.hasText(provider) || "deepseek".equalsIgnoreCase(provider.trim())) {
            return "deepseek";
        }
        if ("tongyi".equalsIgnoreCase(provider.trim()) || "qwen".equalsIgnoreCase(provider.trim())) {
            return "tongyi";
        }
        throw new BusinessException("总结只支持 DeepSeek 或通义");
    }

    private String readableText(LexiangKbSummarizeItemDTO item, String visionProvider) {
        if (StringUtils.hasText(item.getEntryId())) {
            try {
                LexiangKbContentVO doc = readContent(item.getEntryId(), visionProvider);
                if ("pending".equals(doc.getTextKind())) {
                    return "【乐享还在解析这篇知识，接口尚未返回正文。不要编造。】";
                }
                if ("failed".equals(doc.getTextKind())) {
                    return "【乐享解析未成功，接口没有返回正文。不要编造。】";
                }
                if (StringUtils.hasText(doc.getText())) {
                    String body = doc.getText().trim();
                    if ("ocr".equals(doc.getTextKind())) {
                        body = "【以下是图片解析结果，总结时写出主旨、风格、内容、光线氛围、环境】\n" + body;
                    } else if ("asr".equals(doc.getTextKind())) {
                        body = "【以下是乐享接口返回的音视频转写。只根据这些文字汇总】\n" + body;
                    } else if ("parsed".equals(doc.getTextKind())) {
                        body = "【以下是乐享接口返回的文件知识内容】\n" + body;
                    } else if ("file".equals(doc.getTextKind())) {
                        body = "【以下是从乐享原文件抽出的文字。数字和表头以这些文字为准】\n" + body;
                    } else if ("flink".equals(doc.getTextKind())) {
                        body = "【以下是乐享外链页面上的文字】\n" + body;
                    }
                    if (Boolean.TRUE.equals(doc.getTruncated())) {
                        body = body + "\n【乐享返回的内容在此处被截断。没有出现的数字和条款不要补。】";
                    }
                    return body;
                }
                return "【乐享接口没有返回这篇的知识正文。不要编造。】";
            } catch (BusinessException ex) {
                return "【这篇读取失败：" + ex.getMessage() + "。总结时不要为它编造内容。】";
            }
        }
        String snippet = item.getContent() == null ? "" : item.getContent().trim();
        if (!StringUtils.hasText(snippet)) {
            return "【这篇没有读到可核对的正文。总结时不要为它编造内容。】";
        }
        return "【以下只是乐享检索片段，不是解析正文。缺少的数字和条款不要补。】\n" + snippet;
    }

    private JsonNode getJson(String pathAndQuery) {
        return execute("GET", pathAndQuery, null, true, false);
    }

    private JsonNode getJsonQuiet(String pathAndQuery) {
        try {
            return getJson(pathAndQuery);
        } catch (BusinessException ex) {
            log.info("乐享内容读取跳过 path={} msg={}", pathAndQuery, ex.getMessage());
            return null;
        }
    }

    private JsonNode getJsonAsApp(String pathAndQuery) {
        return execute("GET", pathAndQuery, null, false, false);
    }

    private JsonNode postJson(String pathAndQuery, ObjectNode body) {
        String json;
        try {
            json = mapper.writeValueAsString(body);
        } catch (Exception ex) {
            throw new BusinessException("乐享请求组装失败");
        }
        return execute("POST", pathAndQuery, json, true, false);
    }

    private JsonNode execute(String method, String pathAndQuery, String json, boolean asStaff, boolean retried) {
        LexiangAccess access = retried ? tokenService.forceRefresh() : tokenService.requireAccess();
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(API_ROOT + pathAndQuery))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", access.authorizationHeader())
                .header("Accept", "application/json");
        if (asStaff) {
            builder.header("x-staff-id", userService.requireCurrentStaffId());
        }
        if ("POST".equals(method)) {
            builder.header("Content-Type", "application/json; charset=utf-8");
            builder.POST(HttpRequest.BodyPublishers.ofString(json == null ? "{}" : json, StandardCharsets.UTF_8));
        } else {
            builder.GET();
        }
        HttpRequest request = builder.build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException("乐享请求被中断");
        } catch (Exception ex) {
            log.warn("乐享请求失败 path={} msg={}", pathAndQuery, ex.getMessage());
            throw new BusinessException("乐享请求失败：" + (StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : "网络异常"));
        }
        if (response.statusCode() == 401 && !retried) {
            return execute(method, pathAndQuery, json, asStaff, true);
        }
        JsonNode root = parse(response.statusCode(), response.body(), pathAndQuery);
        int bizCode = root.path("code").asInt(0);
        if (bizCode != 0) {
            String msg = root.path("message").asText("");
            if (!StringUtils.hasText(msg)) {
                msg = root.path("msg").asText("");
            }
            throw new BusinessException("乐享接口失败：" + explain(StringUtils.hasText(msg) ? msg : "业务码 " + bizCode));
        }
        return root;
    }

    private JsonNode parse(int status, String raw, String pathAndQuery) {
        String body = raw == null ? "" : raw;
        JsonNode root;
        try {
            root = body.isBlank() ? mapper.createObjectNode() : mapper.readTree(body);
        } catch (Exception ex) {
            log.warn("乐享响应不是 JSON status={} path={}", status, pathAndQuery);
            throw new BusinessException("乐享接口失败：HTTP " + status);
        }
        if (status / 100 != 2) {
            String msg = explain(errorMessage(root));
            log.warn("乐享接口失败 status={} path={} msg={}", status, pathAndQuery, msg);
            throw new BusinessException("乐享接口失败" + (StringUtils.hasText(msg) ? "：" + msg : "：HTTP " + status));
        }
        return root;
    }

    private static LexiangKbNodeVO node(JsonNode item) {
        JsonNode attributes = item.path("attributes");
        LexiangKbNodeVO vo = new LexiangKbNodeVO();
        vo.setId(item.path("id").asText(""));
        vo.setName(attributes.path("name").asText(""));
        String entryType = attributes.path("entry_type").asText("");
        vo.setEntryType(StringUtils.hasText(entryType) ? entryType : "");
        if (attributes.has("has_children")) {
            vo.setHasChildren(attributes.path("has_children").asBoolean(false));
        }
        return vo;
    }

    /** 乐享按产品版本拦截知识库管理接口时，原文只有「版本需升级后启用」。 */
    private static String explain(String msg) {
        if (msg != null && msg.contains("版本需升级")) {
            return msg + "。搜索知识属于「AI 问答 API」，核对员工帐号属于「通讯录管理」。"
                    + "请到乐享管理后台看「版本权益」，并在「开发 → 接口凭证」勾选对应权限。";
        }
        return msg;
    }

    private static String errorMessage(JsonNode root) {
        JsonNode errors = root.path("errors");
        if (errors.isObject()) {
            String detail = errors.path("detail").asText("");
            if (StringUtils.hasText(detail) && !"null".equals(detail)) {
                return detail.trim();
            }
            var fields = errors.fields();
            if (fields.hasNext()) {
                JsonNode value = fields.next().getValue();
                if (value.isArray() && !value.isEmpty()) {
                    return value.get(0).asText("");
                }
                String text = value.asText("");
                if (StringUtils.hasText(text) && !"null".equals(text)) {
                    return text.trim();
                }
            }
        }
        for (String field : new String[]{"errmsg", "msg", "message", "error_description"}) {
            String text = root.path(field).asText("");
            if (StringUtils.hasText(text) && !"null".equals(text)) {
                return text.trim();
            }
        }
        return "";
    }

    static String htmlToText(String html) {
        if (!StringUtils.hasText(html)) {
            return "";
        }
        String text = html
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</p>", "\n")
                .replaceAll("(?i)</div>", "\n")
                .replaceAll("(?i)</h[1-6]>", "\n")
                .replaceAll("(?i)</li>", "\n")
                .replaceAll("(?i)</tr>", "\n")
                .replaceAll("<[^>]+>", "");
        text = text.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
        return text.replaceAll("[ \\t\\x0B\\f\\r]+", " ")
                .replaceAll(" *\\n *", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private static String openUrl(String entryId) {
        return "https://lexiangla.com/pages/" + entryId;
    }

    private static boolean imageName(String name) {
        String lower = name == null ? "" : name.toLowerCase();
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".bmp")
                || lower.endsWith(".tif") || lower.endsWith(".tiff");
    }

    private static String firstDownload(JsonNode root) {
        String direct = firstLink(root, "download");
        if (StringUtils.hasText(direct) || root == null) {
            return direct;
        }
        JsonNode included = root.path("included");
        if (!included.isArray()) {
            return "";
        }
        for (JsonNode item : included) {
            String url = item.path("links").path("download").asText("");
            if (StringUtils.hasText(url)) {
                return url;
            }
        }
        return "";
    }

    private static String extensionFromUrl(String url) {
        if (!StringUtils.hasText(url)) {
            return "";
        }
        try {
            String path = URI.create(url).getPath();
            int dot = path.lastIndexOf('.');
            if (dot < 0 || dot == path.length() - 1) {
                return "";
            }
            String ext = path.substring(dot).toLowerCase();
            if (ext.length() > 8 || !ext.matches("\\.[a-z0-9]+")) {
                return "";
            }
            return ext;
        } catch (Exception ex) {
            return "";
        }
    }

    private static String firstLink(JsonNode root, String name) {
        if (root == null) {
            return "";
        }
        String direct = root.path("links").path(name).asText("");
        if (StringUtils.hasText(direct)) {
            return direct;
        }
        direct = root.path("data").path("links").path(name).asText("");
        if (StringUtils.hasText(direct)) {
            return direct;
        }
        direct = root.path("data").path("attributes").path(name).asText("");
        return StringUtils.hasText(direct) ? direct : "";
    }

    private static String textOf(JsonNode root) {
        if (root == null || root.isMissingNode() || root.isNull()) {
            return "";
        }
        String best = longestText(root, 0);
        if (!StringUtils.hasText(best)) {
            return "";
        }
        return best.contains("<") && best.contains(">") ? htmlToText(best) : best.trim();
    }

    private static String longestText(JsonNode node, int depth) {
        if (node == null || node.isNull() || depth > 8) {
            return "";
        }
        String best = "";
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                JsonNode value = field.getValue();
                if (isTextKey(field.getKey())) {
                    String piece = value.isTextual() ? value.asText("").trim() : value.isArray() ? joinBlocks(value) : "";
                    if (piece.length() > best.length()) {
                        best = piece;
                    }
                }
                String nested = longestText(value, depth + 1);
                if (nested.length() > best.length()) {
                    best = nested;
                }
            }
            return best;
        }
        if (node.isArray()) {
            String joined = joinBlocks(node);
            if (joined.length() > best.length()) {
                best = joined;
            }
            for (JsonNode child : node) {
                String nested = longestText(child, depth + 1);
                if (nested.length() > best.length()) {
                    best = nested;
                }
            }
        }
        return best;
    }

    private static boolean isTextKey(String key) {
        return "content".equals(key) || "markdown".equals(key) || "markdown_content".equals(key)
                || "parsed_content".equals(key) || "text".equals(key) || "html_content".equals(key)
                || "w".equals(key);
    }

    private static String joinBlocks(JsonNode blocks) {
        StringBuilder text = new StringBuilder();
        for (JsonNode block : blocks) {
            String piece = block.isTextual() ? block.asText("") : block.path("content").asText("");
            if (!StringUtils.hasText(piece)) {
                piece = block.path("text").asText("");
            }
            if (!StringUtils.hasText(piece)) {
                piece = block.path("attributes").path("content").asText("");
            }
            if (!StringUtils.hasText(piece)) {
                piece = block.path("w").asText("");
            }
            if (!StringUtils.hasText(piece)) {
                continue;
            }
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(piece.trim());
        }
        return text.toString().trim();
    }

    private String textFile(String url) {
        if (!StringUtils.hasText(url) || !(url.startsWith("https://") || url.startsWith("http://"))) {
            return "";
        }
        try {
            HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofSeconds(20)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                return "";
            }
            String type = response.headers().firstValue("content-type").orElse("").toLowerCase();
            if (type.startsWith("image/") || type.contains("spreadsheet") || type.contains("msword")
                    || type.contains("officedocument") || type.contains("pdf") || type.contains("octet-stream")) {
                return "";
            }
            String body = response.body() == null ? "" : response.body().trim();
            if (!type.contains("text") && !type.contains("json") && !body.startsWith("{") && !body.startsWith("[")) {
                return "";
            }
            if (body.contains("\n") && body.startsWith("{")) {
                StringBuilder lines = new StringBuilder();
                for (String line : body.split("\n")) {
                    String piece = line.trim();
                    if (!piece.startsWith("{")) {
                        continue;
                    }
                    String extracted = textOf(mapper.readTree(piece));
                    if (!StringUtils.hasText(extracted)) {
                        continue;
                    }
                    if (lines.length() > 0) {
                        lines.append('\n');
                    }
                    lines.append(extracted);
                }
                if (lines.length() > 0) {
                    return lines.toString();
                }
            }
            if (body.startsWith("{") || body.startsWith("[")) {
                String extracted = textOf(mapper.readTree(body.startsWith("[") ? "{\"data\":" + body + "}" : body));
                if (StringUtils.hasText(extracted)) {
                    return extracted;
                }
            }
            return body;
        } catch (Exception ex) {
            log.info("乐享解析文件读取跳过 msg={}", ex.getMessage());
            return "";
        }
    }

    private static String entryIdFromUrl(String url) {
        if (!StringUtils.hasText(url)) {
            return "";
        }
        String path = url;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int slash = path.lastIndexOf('/');
        if (slash < 0 || slash == path.length() - 1) {
            return "";
        }
        String id = path.substring(slash + 1);
        if (!id.matches("[A-Za-z0-9_-]{8,64}")) {
            return "";
        }
        if (path.contains("/pages/") || path.contains("/docs/") || path.contains("/entries/")) {
            return id;
        }
        return "";
    }

    private static String requireStaffAccount(String raw) {
        String id = raw == null ? "" : raw.trim();
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9_\\-@.]{0,63}")) {
            throw new BusinessException("乐享员工帐号格式不正确");
        }
        return id;
    }

    private static String requireId(String raw, String label) {
        String id = raw == null ? "" : raw.trim();
        if (!id.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException(label + "不正确");
        }
        return id;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
