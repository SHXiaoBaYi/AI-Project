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
import java.util.List;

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
                vo.setFileType(attributes.path("entry_type").asText(""));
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
        String id = requireId(entryId, "知识节点 ID");
        JsonNode detail = getJson("/cgi-bin/v1/kb/entries/" + encode(id));
        JsonNode data = detail.path("data");
        JsonNode attributes = data.path("attributes");
        String type = attributes.path("entry_type").asText("");
        LexiangKbContentVO vo = new LexiangKbContentVO();
        vo.setId(data.path("id").asText(id));
        vo.setName(attributes.path("name").asText(""));
        vo.setEntryType(type);
        vo.setOpenUrl(openUrl(id));
        vo.setDownloadUrl(firstLink(detail, "download"));
        vo.setImage(imageName(vo.getName()));
        if ("folder".equals(type) || "root".equals(type)) {
            return vo;
        }
        String parseStatus = attributes.path("parse_status").asText("");
        String text = "";
        String kind = "";
        if ("page".equals(type) || "smartsheet".equals(type)) {
            text = pageText(id);
            if (StringUtils.hasText(text)) {
                kind = "page";
            }
        }
        if (!StringUtils.hasText(text) && !"page".equals(type)) {
            text = parsedText(id);
            if (StringUtils.hasText(text)) {
                kind = Boolean.TRUE.equals(vo.getImage()) || "image".equals(type) ? "ocr" : "parsed";
            }
        }
        if (!StringUtils.hasText(text) && ("video".equals(type) || "audio".equals(type))) {
            text = asrText(id);
            if (StringUtils.hasText(text)) {
                kind = "asr";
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

    private String pageText(String id) {
        JsonNode root = getJsonQuiet("/cgi-bin/v1/kb/entries/" + encode(id) + "/content?content_type=html");
        if (root == null) {
            return "";
        }
        return htmlToText(root.path("data").path("attributes").path("html_content").asText(""));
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
        return text.toString();
    }

    public LexiangKbSummaryVO summarize(List<LexiangKbSummarizeItemDTO> items) {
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
            String body = readableText(item);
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
                        + "图片和视频只采用乐享解析或转写出来的文字。"
                        + "先写结论，再列要点，每条要点能在材料里对上。",
                material.toString(),
                "deepseek",
                0.1);
        LexiangKbSummaryVO vo = new LexiangKbSummaryVO();
        vo.setSummary(summary);
        vo.setDocumentNames(names);
        return vo;
    }

    private String readableText(LexiangKbSummarizeItemDTO item) {
        if (StringUtils.hasText(item.getEntryId())) {
            try {
                LexiangKbContentVO doc = content(item.getEntryId());
                if ("pending".equals(doc.getTextKind())) {
                    return "【乐享还在解析这篇知识，接口尚未返回正文。不要编造。】";
                }
                if ("failed".equals(doc.getTextKind())) {
                    return "【乐享解析未成功，接口没有返回正文。不要编造。】";
                }
                if (StringUtils.hasText(doc.getText())) {
                    String body = doc.getText().trim();
                    if ("ocr".equals(doc.getTextKind())) {
                        body = "【以下是乐享接口返回的图片知识内容。只根据这些文字汇总】\n" + body;
                    } else if ("asr".equals(doc.getTextKind())) {
                        body = "【以下是乐享接口返回的音视频转写。只根据这些文字汇总】\n" + body;
                    } else if ("parsed".equals(doc.getTextKind())) {
                        body = "【以下是乐享接口返回的文件知识内容】\n" + body;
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
        if (root == null) {
            return "";
        }
        String[] keys = {"content", "markdown", "markdown_content", "parsed_content", "text", "html_content"};
        for (JsonNode node : List.of(root, root.path("data"), root.path("data").path("attributes"))) {
            for (String key : keys) {
                String value = node.path(key).asText("");
                if (!StringUtils.hasText(value)) {
                    continue;
                }
                return value.contains("<") && value.contains(">") ? htmlToText(value) : value.trim();
            }
            JsonNode blocks = node.path(key);
            if (blocks.isArray()) {
                String joined = joinBlocks(blocks);
                if (StringUtils.hasText(joined)) {
                    return joined;
                }
            }
        }
        if (root.path("data").isArray()) {
            String joined = joinBlocks(root.path("data"));
            if (StringUtils.hasText(joined)) {
                return joined;
            }
        }
        return "";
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
        if (!StringUtils.hasText(url) || !url.startsWith("https://")) {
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
