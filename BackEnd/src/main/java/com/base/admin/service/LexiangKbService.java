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
    private static final int SUMMARY_DOC_LIMIT = 6000;
    private static final int SUMMARY_TOTAL_LIMIT = 18000;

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
        ObjectNode body = mapper.createObjectNode();
        body.put("limit", 100);
        body.put("sort_by", "-edited_at");
        JsonNode root = postJson("/cgi-bin/v1/kb/entries/search", body);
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
            if ("page".equals(vo.getFileType()) && StringUtils.hasText(vo.getEntryId()) && !StringUtils.hasText(vo.getUrl())) {
                vo.setUrl("https://lexiangla.com/pages/" + vo.getEntryId());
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
        JsonNode root = getJson("/cgi-bin/v1/kb/entries/" + encode(id) + "/content?content_type=html");
        JsonNode data = root.path("data");
        JsonNode attributes = data.path("attributes");
        String html = attributes.path("html_content").asText("");
        String text = htmlToText(html);
        boolean truncated = text.length() > CONTENT_LIMIT;
        if (truncated) {
            text = text.substring(0, CONTENT_LIMIT);
        }
        LexiangKbContentVO vo = new LexiangKbContentVO();
        vo.setId(data.path("id").asText(id));
        vo.setName(attributes.path("name").asText(""));
        vo.setEntryType("page");
        vo.setText(text);
        vo.setTruncated(truncated);
        return vo;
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
                body = body.substring(0, SUMMARY_DOC_LIMIT);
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
            throw new BusinessException("选中的文档没有可读正文。目前只能总结线上文档（page）");
        }
        String summary = aiChatService.chat(
                "你是企业知识库助手。只根据用户给出的乐享文档总结，不要补充文档里没有的事实。用中文。先用三到五句话写出结论，再列关键要点。",
                material.toString(),
                "deepseek",
                0.3);
        LexiangKbSummaryVO vo = new LexiangKbSummaryVO();
        vo.setSummary(summary);
        vo.setDocumentNames(names);
        return vo;
    }

    private String readableText(LexiangKbSummarizeItemDTO item) {
        if (StringUtils.hasText(item.getEntryId())) {
            try {
                LexiangKbContentVO doc = content(item.getEntryId());
                if (StringUtils.hasText(doc.getText())) {
                    return doc.getText();
                }
            } catch (BusinessException ignored) {
                // 全文拉不到时退回该成员已经搜到的片段
            }
        }
        return item.getContent() == null ? "" : item.getContent().trim();
    }

    private JsonNode getJson(String pathAndQuery) {
        return execute("GET", pathAndQuery, null, true, false);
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
