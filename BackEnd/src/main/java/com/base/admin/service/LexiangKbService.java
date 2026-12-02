package com.base.admin.service;

import com.base.admin.domain.vo.LexiangKbContentVO;
import com.base.admin.domain.vo.LexiangKbNodeVO;
import com.base.admin.domain.vo.LexiangKbSummaryVO;
import com.base.admin.exception.BusinessException;
import com.base.admin.lexiang.LexiangAccess;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private final AiChatService aiChatService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public List<LexiangKbNodeVO> listTeams() {
        JsonNode root = getJson("/cgi-bin/v1/kb/teams?limit=" + LIST_LIMIT);
        List<LexiangKbNodeVO> list = new ArrayList<>();
        for (JsonNode item : root.path("data")) {
            LexiangKbNodeVO vo = node(item);
            if (StringUtils.hasText(vo.getId())) {
                list.add(vo);
            }
        }
        return list;
    }

    public List<LexiangKbNodeVO> listSpaces(String teamId) {
        String id = requireId(teamId, "团队 ID");
        JsonNode root = getJson("/cgi-bin/v1/kb/spaces?team_id=" + encode(id) + "&limit=" + LIST_LIMIT);
        List<LexiangKbNodeVO> list = new ArrayList<>();
        for (JsonNode item : root.path("data")) {
            LexiangKbNodeVO vo = node(item);
            vo.setRootEntryId(item.path("relationships").path("root_entry").path("data").path("id").asText(""));
            if (StringUtils.hasText(vo.getId())) {
                list.add(vo);
            }
        }
        return list;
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

    public LexiangKbSummaryVO summarize(List<String> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) {
            throw new BusinessException("请先选中知识");
        }
        if (entryIds.size() > 5) {
            throw new BusinessException("一次最多总结 5 篇");
        }
        StringBuilder material = new StringBuilder();
        List<String> names = new ArrayList<>();
        int used = 0;
        for (String raw : entryIds) {
            String id = requireId(raw, "知识节点 ID");
            LexiangKbContentVO doc;
            try {
                doc = content(id);
            } catch (BusinessException ex) {
                throw new BusinessException("读取《" + id + "》失败：" + ex.getMessage());
            }
            String name = StringUtils.hasText(doc.getName()) ? doc.getName() : id;
            names.add(name);
            String body = doc.getText() == null ? "" : doc.getText();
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

    private JsonNode getJson(String pathAndQuery) {
        return execute(pathAndQuery, false);
    }

    private JsonNode execute(String pathAndQuery, boolean retried) {
        LexiangAccess access = retried ? tokenService.forceRefresh() : tokenService.requireAccess();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(API_ROOT + pathAndQuery))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", access.authorizationHeader())
                .header("Accept", "application/json")
                .GET()
                .build();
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
            return execute(pathAndQuery, true);
        }
        return parse(response.statusCode(), response.body(), pathAndQuery);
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
            String msg = errorMessage(root);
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
