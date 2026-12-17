package com.base.admin.service;

import com.base.admin.config.AiProperties;
import com.base.admin.robot.order.OrderSheetVision;
import com.base.admin.domain.entity.SysAiProvider;
import com.base.admin.domain.vo.GeoAiProviderOptionVO;
import com.base.admin.domain.vo.SysAiProviderTestVO;
import com.base.admin.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.util.Base64;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiChatService {

    /** 通义突发限流：服务端排队（对 Burst 有效；RPM 超限仍会 429） */
    private static final String DASHSCOPE_WAIT_TIMEOUT = "30";
    /** 某厂商全部候选模型都 429 后的短冷却，避免连点 */
    private static final long RATE_LIMIT_COOLDOWN_MS = 45_000L;

    /** 通义按模型独立限流：某模型异常时换其他模型，换 Key 往往无效 */
    private static final List<String> TONGYI_MODEL_FALLBACKS = List.of(
            "qwen-plus",
            "qwen-flash",
            "qwen-turbo",
            "qwen-turbo-latest"
    );

    /**
     * 火山方舟：模型按账号逐个开通、且带日期的 ID 会下线，404 时依次试当前在售模型。
     * doubao-seed-1-6-* 已于 2026-09 停止服务；用户也可在配置里填 ep- 开头的推理接入点 ID。
     */
    private static final List<String> DOUBAO_MODEL_FALLBACKS = List.of(
            "doubao-seed-2-1-lite-260915",
            "doubao-seed-2-1-turbo-260628",
            "doubao-seed-2-1-pro-260915",
            "doubao-seed-2-0-lite-260428"
    );

    private final AiProperties aiProperties;
    private final SysAiProviderService aiProviderService;
    private final ObjectMapper objectMapper;

    /** provider -> 冷却到期时间戳 */
    private final ConcurrentHashMap<String, Long> rateLimitedUntil = new ConcurrentHashMap<>();

    public boolean isEnabled() {
        if (aiProviderService.listReadyOptions().stream()
                .anyMatch(o -> o.isAvailable() && !AiProperties.PROVIDER_LOCAL.equals(o.getProvider()))) {
            return true;
        }
        if (aiProperties.isEnabled() && StringUtils.hasText(aiProperties.resolveApiKey(aiProperties.resolveDefaultProvider()))) {
            return true;
        }
        return aiProperties.listProviderOptions().stream()
                .anyMatch(o -> o.isAvailable() && !AiProperties.PROVIDER_LOCAL.equals(o.getProvider()));
    }

    public boolean isProviderConfigured(String provider) {
        String p = aiProperties.normalizeProvider(provider);
        if (aiProperties.isLocalProvider(p)) {
            return true;
        }
        if (aiProviderService.findReady(p).isPresent()) {
            return true;
        }
        return aiProperties.isProviderConfigured(p);
    }

    public List<AiProperties.ProviderOption> listProviderOptions() {
        return aiProperties.listProviderOptions();
    }

    public String chat(String systemPrompt, String userPrompt) {
        return chat(systemPrompt, userPrompt, null, null);
    }

    public String chat(String systemPrompt, String userPrompt, String provider) {
        return chat(systemPrompt, userPrompt, provider, null);
    }

    /**
     * 调用指定厂商的 OpenAI 兼容 chat/completions。
     * 通义在单模型 429 时会自动换同 Key 下的其他千问模型（限流按模型独立）。
     */
    public String chat(String systemPrompt, String userPrompt, String provider, Double temperature) {
        return chat(systemPrompt, userPrompt, provider, temperature, false);
    }

    /**
     * @param deepThink 成文等重任务开启深度思考（通义 enable_thinking；超时加长；不求快求稳）
     */
    public String chat(String systemPrompt, String userPrompt, String provider, Double temperature, boolean deepThink) {
        return chat(systemPrompt, userPrompt, provider, temperature, deepThink, null);
    }

    /**
     * @param topP 核采样上限；null 表示不传（沿用厂商默认）。成文建议约 0.85 与低温搭配压杜撰。
     */
    public String chat(String systemPrompt, String userPrompt, String provider, Double temperature,
                       boolean deepThink, Double topP) {
        boolean explicit = StringUtils.hasText(provider);
        List<String> candidates = explicit
                ? List.of(aiProperties.normalizeProvider(provider))
                : buildFallbackChain(aiProperties.resolveDefaultProvider());

        BusinessException lastBiz = null;
        for (int i = 0; i < candidates.size(); i++) {
            String p = candidates.get(i);
            if (aiProperties.isLocalProvider(p)) {
                throw new BusinessException("本地模板不走云端调用");
            }
            if (isInRateLimitCooldown(p)) {
                log.warn("跳过厂商 [{}]：仍在限流冷却中", aiProperties.resolveDisplayName(p));
                lastBiz = new BusinessException(cooldownMessage(p));
                if (explicit) {
                    throw lastBiz;
                }
                continue;
            }
            try {
                return chatOnce(systemPrompt, userPrompt, p, temperature, deepThink, topP);
            } catch (BusinessException e) {
                lastBiz = e;
                if (!explicit && isRateLimitedMessage(e.getMessage()) && i < candidates.size() - 1) {
                    String next = candidates.get(i + 1);
                    log.warn("厂商 [{}] 限流，自动改用 [{}]",
                            aiProperties.resolveDisplayName(p), aiProperties.resolveDisplayName(next));
                    continue;
                }
                throw e;
            }
        }
        throw lastBiz != null ? lastBiz : new BusinessException("没有可用的 AI 厂商");
    }

    /**
     * 图像识别：主旨、风格、内容、光线氛围、环境，以及看得见的文字。
     * 只用 DeepSeek 视觉模型或通义视觉模型。visionProvider 为 tongyi 时优先通义，否则优先 DeepSeek。
     */
    public String describeImage(byte[] image, String mimeType, String visionProvider) {
        return describeImage(image, mimeType, visionProvider, null, 5_000_000);
    }

    /**
     * 识别截图中的订单文字，按原文逐行返回，不补充图里没有的内容。
     */
    public String transcribeOrderImage(byte[] image, String mimeType) {
        List<OrderSheetVision.Piece> pieces = OrderSheetVision.pieces(image);
        if (pieces.size() == 1 && "FULL".equals(pieces.get(0).role())) {
            return describeImage(image, mimeType, "tongyi", orderImagePrompt(false), 8_000_000, 16384, 0.0);
        }
        String header = "";
        List<String> bodies = new ArrayList<>();
        for (OrderSheetVision.Piece piece : pieces) {
            boolean title = "HEADER".equals(piece.role());
            String text = describeImage(piece.png(), "image/png", "tongyi",
                    title ? orderHeaderPrompt() : orderImagePrompt(true),
                    8_000_000, title ? 2048 : 8192, 0.0);
            if (!StringUtils.hasText(text)) {
                continue;
            }
            if (title) {
                header = text.trim();
            } else {
                bodies.add(text.trim());
            }
        }
        String merged = OrderSheetVision.merge(header, bodies);
        if (!StringUtils.hasText(merged) || (!merged.contains("地址") && !merged.contains("收货人") && !merged.contains("收件人"))) {
            log.info("order image slices merged empty, fallback to full sheet");
            return describeImage(image, mimeType, "tongyi", orderImagePrompt(false), 8_000_000, 16384, 0.0);
        }
        log.info("order image transcribed in slices header={} bodies={}", StringUtils.hasText(header), bodies.size());
        return merged;
    }

    private static String orderHeaderPrompt() {
        return "这是发货单最上方的标题。只抄看得见的标题和表头，不要解释。"
                + "汉字按笔画逐字照抄，不要把形近字换成另一个字。"
                + "标题里「发货单-线下客服」或「营业员」后面的姓名单独写一行：营业员：姓名。"
                + "如果这一截里有表头，再输出一行表头，列与列之间用制表符。不要编造表里的订单。";
    }

    private static String orderImagePrompt(boolean slice) {
        String scope = slice
                ? "这是发货单表格的一段，不是整张。只转写这一段里能看全的数据行，被裁切的半行不要输出。"
                : "这是下单群里的发货单或订单截图。";
        return scope + "只输出图中看得见的文字，不要解释，不要编造，没有文字就输出空。"
                + "汉字、姓名、路名、小区名按笔画逐字照抄，不要把形近字换成另一个字。"
                + "拍照拍到的 Excel 发货单也按表格转写。表头可能是序号、发件人、电话、收货人、电话、收货地址、产品名称、单价、数量、金额、备注，两列都叫电话。"
                + "如果图上有表头，必须按表格逐行转写：第一行是表头，之后每一行货品单独一行，列与列之间只能用制表符，空单元格也要留出制表符。"
                + "有多少行货品就写多少行，不要合并，不要省略靠下的行，不要写成发件人/收件人段落，不要输出 markdown，不要输出共计、应付、总件数。"
                + "地址格末尾如果写了「收件人：某某」，原样留在地址末尾。备注列原样保留。"
                + "标题里的客服或营业员单独写一行：营业员：姓名。底部的积分到或会员号单独一行：积分到：数字。"
                + "如果没有表头，而是发件人、收件人、地址、产品都写在正文里，每一行货品单独成段，段与段之间空一行，格式固定为："
                + "发件人：姓名电话\\n收件人：姓名电话\\n地址：完整地址\\n产品：\\n商品名 数量件。"
                + "如果图里没有这些表头，而是很多行姓名、电话、地址、商品、数量，不要改写成发件人/收件人，一行一个人，用制表符：姓名\\t电话\\t地址\\t商品\\t数量。";
    }

    private String describeImage(byte[] image, String mimeType, String visionProvider, String prompt, int maxBytes) {
        return describeImage(image, mimeType, visionProvider, prompt, maxBytes, null);
    }

    private String describeImage(byte[] image, String mimeType, String visionProvider, String prompt, int maxBytes,
                                 Integer maxTokens) {
        return describeImage(image, mimeType, visionProvider, prompt, maxBytes, maxTokens, null);
    }

    private String describeImage(byte[] image, String mimeType, String visionProvider, String prompt, int maxBytes,
                                 Integer maxTokens, Double temperature) {
        if (image == null || image.length < 32 || image.length > maxBytes) {
            return "";
        }
        String mime = StringUtils.hasText(mimeType) ? mimeType : "image/jpeg";
        String dataUrl = "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(image);
        boolean tongyiFirst = "tongyi".equals(visionProvider);
        List<String[]> targets = tongyiFirst
                ? List.of(
                new String[]{AiProperties.PROVIDER_TONGYI, "qwen-vl-max"},
                new String[]{AiProperties.PROVIDER_TONGYI, "qwen-vl-plus"},
                new String[]{AiProperties.PROVIDER_TONGYI, "qwen3-vl-plus"},
                new String[]{AiProperties.PROVIDER_DEEPSEEK, "deepseek-flash"})
                : List.of(
                new String[]{AiProperties.PROVIDER_DEEPSEEK, "deepseek-flash"},
                new String[]{AiProperties.PROVIDER_TONGYI, "qwen-vl-max"},
                new String[]{AiProperties.PROVIDER_TONGYI, "qwen-vl-plus"},
                new String[]{AiProperties.PROVIDER_TONGYI, "qwen3-vl-plus"});
        for (String[] target : targets) {
            if (!isProviderConfigured(target[0]) || isInRateLimitCooldown(target[0])) {
                continue;
            }
            try {
                ResolvedEndpoint ep = resolveEndpoint(target[0]);
                String text = visionOnce(ep, target[1], dataUrl, prompt, maxTokens, temperature);
                if (StringUtils.hasText(text) && !text.contains("没有可转写的文字")) {
                    return text.trim();
                }
            } catch (Exception ex) {
                log.info("图像识别跳过 provider={} model={} msg={}", target[0], target[1], ex.getMessage());
            }
        }
        return "";
    }

    private String visionOnce(ResolvedEndpoint ep, String model, String dataUrl) {
        return visionOnce(ep, model, dataUrl, null);
    }

    private String visionOnce(ResolvedEndpoint ep, String model, String dataUrl, String prompt) {
        return visionOnce(ep, model, dataUrl, prompt, null);
    }

    private String visionOnce(ResolvedEndpoint ep, String model, String dataUrl, String prompt, Integer maxTokens) {
        return visionOnce(ep, model, dataUrl, prompt, maxTokens, null);
    }

    private String visionOnce(ResolvedEndpoint ep, String model, String dataUrl, String prompt, Integer maxTokens,
                              Double temperature) {
        int timeoutSec = Math.max(30, aiProperties.getTimeoutSeconds());
        Duration timeout = Duration.ofSeconds(timeoutSec);
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        RestClient.Builder clientBuilder = RestClient.builder()
                .baseUrl(ep.baseUrl())
                .requestFactory(requestFactory)
                .defaultHeader("Authorization", "Bearer " + ep.apiKey());
        if (AiProperties.PROVIDER_TONGYI.equals(ep.provider())) {
            clientBuilder.defaultHeader("X-DashScope-Wait-Timeout", DASHSCOPE_WAIT_TIMEOUT);
        }
        RestClient client = clientBuilder.build();

        Map<String, Object> textPart = new LinkedHashMap<>();
        textPart.put("type", "text");
        textPart.put("text", StringUtils.hasText(prompt) ? prompt
                : "请做图像识别，用中文按下面六段写，每段都要有："
                + "主旨：这张图在讲什么；"
                + "风格：画面风格、版式或表现形式；"
                + "内容：画面里的对象、场景、步骤和它们的关系；"
                + "光线氛围：明暗、色调、气氛；"
                + "环境：地点、背景和周围条件；"
                + "图中文字：把看得见的文字、数字、表格照实列出，没有文字就写「图中没有文字」。"
                + "不要因为图里没有文字就停止分析。不要编造图里没有的数字和条款。");
        Map<String, Object> imagePart = new LinkedHashMap<>();
        imagePart.put("type", "image_url");
        imagePart.put("image_url", Map.of("url", dataUrl));
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", List.of(textPart, imagePart));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", temperature == null ? 0.3 : temperature);
        if (maxTokens != null && maxTokens > 0) {
            body.put("max_tokens", maxTokens);
        }
        body.put("messages", List.of(user));
        String raw;
        try {
            raw = client.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            throw new CallFailedException(e.getStatusCode().value(), e.getResponseBodyAsString(), isRateLimited(e));
        }
        try {
            JsonNode message = objectMapper.readTree(raw == null ? "{}" : raw).path("choices").path(0).path("message");
            JsonNode content = message.path("content");
            if (content.isArray()) {
                StringBuilder text = new StringBuilder();
                for (JsonNode part : content) {
                    String piece = part.isTextual() ? part.asText("") : part.path("text").asText("");
                    if (StringUtils.hasText(piece)) {
                        if (text.length() > 0) {
                            text.append('\n');
                        }
                        text.append(piece.trim());
                    }
                }
                return text.toString();
            }
            return content.asText("");
        } catch (Exception ex) {
            throw new BusinessException("看图结果解析失败");
        }
    }

    /**
     * 流式 chat：边收边回调 delta（OpenAI 兼容 SSE）。
     * 失败时抛 BusinessException，由调用方决定是否回退非流式。
     */
    public String chatStream(String systemPrompt, String userPrompt, String provider, Double temperature,
                             boolean deepThink, Consumer<String> onDelta) {
        return chatStream(systemPrompt, userPrompt, provider, temperature, deepThink, null, onDelta);
    }

    public String chatStream(String systemPrompt, String userPrompt, String provider, Double temperature,
                             boolean deepThink, Double topP, Consumer<String> onDelta) {
        return chatStream(systemPrompt, userPrompt, provider, temperature, deepThink, topP, onDelta, null);
    }

    /**
     * @param onReasoning 深度思考增量（不入正文）；用于前端提示「思考中」
     */
    public String chatStream(String systemPrompt, String userPrompt, String provider, Double temperature,
                             boolean deepThink, Double topP, Consumer<String> onDelta,
                             Consumer<String> onReasoning) {
        boolean explicit = StringUtils.hasText(provider);
        List<String> candidates = explicit
                ? List.of(aiProperties.normalizeProvider(provider))
                : buildFallbackChain(aiProperties.resolveDefaultProvider());

        BusinessException lastBiz = null;
        for (int i = 0; i < candidates.size(); i++) {
            String p = candidates.get(i);
            if (aiProperties.isLocalProvider(p)) {
                throw new BusinessException("本地模板不走云端调用");
            }
            if (isInRateLimitCooldown(p)) {
                lastBiz = new BusinessException(cooldownMessage(p));
                if (explicit) {
                    throw lastBiz;
                }
                continue;
            }
            try {
                String full = chatOnceStream(systemPrompt, userPrompt, p, temperature, deepThink, topP,
                        onDelta, onReasoning);
                clearRateLimit(p);
                return full;
            } catch (BusinessException e) {
                lastBiz = e;
                if (!explicit && isRateLimitedMessage(e.getMessage()) && i < candidates.size() - 1) {
                    continue;
                }
                throw e;
            }
        }
        throw lastBiz != null ? lastBiz : new BusinessException("没有可用的 AI 厂商");
    }

    /** 探测指定厂商：用极短 prompt 试当前模型及通义备用模型 */
    public SysAiProviderTestVO testProvider(String provider) {
        String p = aiProperties.normalizeProvider(provider);
        if (aiProperties.isLocalProvider(p)) {
            return SysAiProviderTestVO.builder()
                    .success(true)
                    .provider(p)
                    .model("local-template")
                    .httpStatus(200)
                    .message("本地模板无需探测")
                    .build();
        }
        ResolvedEndpoint ep = resolveEndpoint(p);
        List<String> models = modelCandidates(p, ep.model());
        List<String> attempts = new ArrayList<>();
        CallFailedException lastModelError = null;
        clearRateLimit(p);
        for (String model : models) {
            try {
                String raw = invokeChatCompletions(ep, model, "你是连通性探测。", "只回复：ok", 0.1, false, null);
                attempts.add(model + " => OK");
                clearRateLimit(p);
                String hint = model.equals(ep.model())
                        ? "" : "（这不是当前配置的模型，建议到「AI模型配置」把模型名改成 " + model + "，避免每次多一次失败请求）";
                return SysAiProviderTestVO.builder()
                        .success(true)
                        .provider(p)
                        .model(model)
                        .httpStatus(200)
                        .message("连通成功，可用模型：" + model + hint)
                        .attempts(attempts)
                        .build();
            } catch (CallFailedException e) {
                attempts.add(model + " => HTTP " + e.httpStatus() + " " + truncate(e.body(), 120));
                if (e.rateLimited()) {
                    continue;
                }
                // 模型未开通 / ID 已下线：换下一个在售模型再试，别把英文 404 JSON 直接甩给用户
                if (models.size() > 1 && isModelUnavailable(e)) {
                    lastModelError = e;
                    continue;
                }
                return SysAiProviderTestVO.builder()
                        .success(false)
                        .provider(p)
                        .model(model)
                        .httpStatus(e.httpStatus())
                        .message(friendlyProbeError(ep.displayName(), e))
                        .attempts(attempts)
                        .build();
            } catch (Exception e) {
                attempts.add(model + " => EX " + truncate(e.getMessage(), 120));
                return SysAiProviderTestVO.builder()
                        .success(false)
                        .provider(p)
                        .model(model)
                        .message("调用异常：" + truncate(e.getMessage(), 200))
                        .attempts(attempts)
                        .build();
            }
        }
        if (lastModelError != null) {
            return SysAiProviderTestVO.builder()
                    .success(false)
                    .provider(p)
                    .model(models.isEmpty() ? ep.model() : models.getLast())
                    .httpStatus(404)
                    .message(modelUnavailableMessage(ep.displayName(), lastModelError, models))
                    .attempts(attempts)
                    .build();
        }
        markRateLimited(p);
        return SysAiProviderTestVO.builder()
                .success(false)
                .provider(p)
                .model(models.isEmpty() ? ep.model() : models.getLast())
                .httpStatus(429)
                .message("所有候选模型均返回 429 限流。通义是阿里云按「主账号 + 模型」限流："
                        + "换同账号新 Key 通常无效；请到百炼控制台看 qwen-plus / qwen-flash 是否可调，"
                        + "或把模型改成控制台里可用的名称，或先用智谱/DeepSeek。")
                .attempts(attempts)
                .build();
    }

    private List<String> buildFallbackChain(String preferred) {
        List<String> chain = new ArrayList<>();
        String first = aiProperties.normalizeProvider(preferred);
        if (!aiProperties.isLocalProvider(first) && isProviderConfigured(first)) {
            chain.add(first);
        }
        for (GeoAiProviderOptionVO opt : aiProviderService.listReadyOptions()) {
            String p = aiProperties.normalizeProvider(opt.getProvider());
            if (aiProperties.isLocalProvider(p) || !opt.isAvailable()) {
                continue;
            }
            if (!chain.contains(p)) {
                chain.add(p);
            }
        }
        for (String p : List.of(
                AiProperties.PROVIDER_ZHIPU,
                AiProperties.PROVIDER_DEEPSEEK,
                AiProperties.PROVIDER_MOONSHOT,
                AiProperties.PROVIDER_TONGYI)) {
            if (isProviderConfigured(p) && !chain.contains(p)) {
                chain.add(p);
            }
        }
        if (chain.isEmpty()) {
            chain.add(first);
        }
        return chain;
    }

    private String chatOnce(String systemPrompt, String userPrompt, String p, Double temperature,
                            boolean deepThink, Double topP) {
        ResolvedEndpoint ep = resolveEndpoint(p);
        List<String> models = modelCandidates(p, ep.model());
        CallFailedException lastRate = null;
        CallFailedException lastModelError = null;
        for (String model : models) {
            try {
                log.info("调用 AI [{}] model={} deepThink={} topP={} baseUrl={}",
                        ep.displayName(), model, deepThink, topP, ep.baseUrl());
                String raw = invokeChatCompletions(ep, model, systemPrompt, userPrompt, temperature, deepThink, topP);
                JsonNode root = objectMapper.readTree(raw);
                JsonNode message = root.path("choices").path(0).path("message");
                JsonNode content = message.path("content");
                String text = content.isMissingNode() ? "" : content.asText("");
                // 部分思考模型把正文放 reasoning 旁；content 为空时兜底
                if (!StringUtils.hasText(text) && message.has("reasoning_content")) {
                    text = message.path("reasoning_content").asText("");
                }
                if (!StringUtils.hasText(text)) {
                    throw new BusinessException("AI 返回内容为空（" + ep.displayName() + "）");
                }
                clearRateLimit(p);
                if (!model.equals(ep.model())) {
                    log.warn("厂商 [{}] 配置模型 {} 不可用/限流，已改用 {}", ep.displayName(), ep.model(), model);
                }
                return text.trim();
            } catch (BusinessException e) {
                throw e;
            } catch (CallFailedException e) {
                if (e.rateLimited()) {
                    log.warn("AI 限流 [{}] model={} HTTP {} body={}",
                            ep.displayName(), model, e.httpStatus(), truncate(e.body(), 240));
                    lastRate = e;
                    continue;
                }
                if (models.size() > 1 && isModelUnavailable(e)) {
                    log.warn("AI 模型不可用 [{}] model={} HTTP {}，尝试下一个候选模型",
                            ep.displayName(), model, e.httpStatus());
                    lastModelError = e;
                    continue;
                }
                // 深度思考参数不被旧模型接受时，自动降级再试一次
                if (deepThink && e.httpStatus() >= 400 && e.httpStatus() < 500) {
                    log.warn("深度思考调用失败，降级普通模式重试 [{}] model={} HTTP {}",
                            ep.displayName(), model, e.httpStatus());
                    try {
                        String raw = invokeChatCompletions(ep, model, systemPrompt, userPrompt, temperature, false, topP);
                        JsonNode root = objectMapper.readTree(raw);
                        JsonNode content = root.path("choices").path(0).path("message").path("content");
                        if (content.isMissingNode() || !StringUtils.hasText(content.asText())) {
                            throw new BusinessException("AI 返回内容为空（" + ep.displayName() + "）");
                        }
                        clearRateLimit(p);
                        return content.asText().trim();
                    } catch (BusinessException be) {
                        throw be;
                    } catch (Exception ignored) {
                        // fall through to original error handling
                    }
                }
                log.error("调用 AI 失败 [{}] model={} HTTP {} body={}",
                        ep.displayName(), model, e.httpStatus(), truncate(e.body(), 500));
                throw new BusinessException(friendlyAiError(ep.displayName(), e));
            } catch (Exception e) {
                log.error("调用 AI 大模型失败 provider={} model={}", p, model, e);
                if (isRateLimitedMessage(e.getMessage())) {
                    lastRate = new CallFailedException(429, e.getMessage(), true);
                    continue;
                }
                throw new BusinessException(friendlyAiError(ep.displayName(), e));
            }
        }
        if (lastRate != null) {
            markRateLimited(p);
            throw new BusinessException(friendlyRateLimit(ep.displayName(), lastRate.body(), models));
        }
        if (lastModelError != null) {
            throw new BusinessException(modelUnavailableMessage(ep.displayName(), lastModelError, models));
        }
        throw new BusinessException("调用 AI 失败（" + ep.displayName() + "）");
    }

    private String chatOnceStream(String systemPrompt, String userPrompt, String p, Double temperature,
                                  boolean deepThink, Double topP, Consumer<String> onDelta,
                                  Consumer<String> onReasoning) {
        ResolvedEndpoint ep = resolveEndpoint(p);
        List<String> models = modelCandidates(p, ep.model());
        CallFailedException lastRate = null;
        CallFailedException lastModelError = null;
        for (String model : models) {
            try {
                log.info("流式调用 AI [{}] model={} deepThink={} topP={}", ep.displayName(), model, deepThink, topP);
                return invokeChatCompletionsStream(ep, model, systemPrompt, userPrompt, temperature, deepThink, topP,
                        onDelta, onReasoning);
            } catch (CallFailedException e) {
                if (e.rateLimited()) {
                    lastRate = e;
                    continue;
                }
                if (models.size() > 1 && isModelUnavailable(e)) {
                    lastModelError = e;
                    continue;
                }
                // 通义深度思考流式不稳定时降级非思考流式
                if (deepThink && e.httpStatus() >= 400 && e.httpStatus() < 500) {
                    try {
                        return invokeChatCompletionsStream(ep, model, systemPrompt, userPrompt, temperature, false, topP,
                                onDelta, onReasoning);
                    } catch (Exception ignored) {
                        // fall through
                    }
                }
                throw new BusinessException(friendlyAiError(ep.displayName(), e));
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                if (isRateLimitedMessage(e.getMessage())) {
                    lastRate = new CallFailedException(429, e.getMessage(), true);
                    continue;
                }
                throw new BusinessException("流式调用失败（" + ep.displayName() + "）：" + truncate(e.getMessage(), 200));
            }
        }
        if (lastRate != null) {
            markRateLimited(p);
            throw new BusinessException(friendlyRateLimit(ep.displayName(), lastRate.body(), models));
        }
        if (lastModelError != null) {
            throw new BusinessException(modelUnavailableMessage(ep.displayName(), lastModelError, models));
        }
        throw new BusinessException("流式调用 AI 失败（" + ep.displayName() + "）");
    }

    private String invokeChatCompletionsStream(ResolvedEndpoint ep, String model,
                                               String systemPrompt, String userPrompt, Double temperature,
                                               boolean deepThink, Double topP, Consumer<String> onDelta,
                                               Consumer<String> onReasoning) throws Exception {
        int timeoutSec = Math.max(10, aiProperties.getTimeoutSeconds());
        if (AiProperties.PROVIDER_TONGYI.equals(ep.provider())) {
            timeoutSec = Math.max(timeoutSec, deepThink ? 300 : 120);
        } else if (deepThink) {
            timeoutSec = Math.max(timeoutSec, 240);
        }
        Duration timeout = Duration.ofSeconds(timeoutSec);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", temperature != null ? temperature : 0.8);
        putTopP(body, topP);
        body.put("stream", true);
        List<Map<String, String>> messages = new ArrayList<>();
        if (StringUtils.hasText(systemPrompt)) {
            messages.add(Map.of("role", "system", "content", systemPrompt));
        }
        messages.add(Map.of("role", "user", "content", userPrompt));
        body.put("messages", messages);
        if (deepThink && AiProperties.PROVIDER_TONGYI.equals(ep.provider())) {
            body.put("enable_thinking", true);
        }
        String json = objectMapper.writeValueAsString(body);

        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(trimSlash(ep.baseUrl()) + "/chat/completions"))
                .timeout(timeout)
                .header("Authorization", "Bearer " + ep.apiKey())
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (AiProperties.PROVIDER_TONGYI.equals(ep.provider())) {
            req.header("X-DashScope-Wait-Timeout", deepThink ? "120" : DASHSCOPE_WAIT_TIMEOUT);
        }

        HttpClient client = HttpClient.newBuilder().connectTimeout(timeout).build();
        HttpResponse<InputStream> resp = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
        int status = resp.statusCode();
        if (status == 429) {
            String err = new String(resp.body().readAllBytes(), StandardCharsets.UTF_8);
            throw new CallFailedException(429, err, true);
        }
        if (status < 200 || status >= 300) {
            String err = new String(resp.body().readAllBytes(), StandardCharsets.UTF_8);
            throw new CallFailedException(status, err, isRateLimitedMessage(err));
        }

        StringBuilder full = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equalsIgnoreCase(data)) {
                    continue;
                }
                try {
                    JsonNode root = objectMapper.readTree(data);
                    JsonNode delta = root.path("choices").path(0).path("delta");
                    String reasoning = delta.path("reasoning_content").asText("");
                    if (StringUtils.hasText(reasoning) && onReasoning != null) {
                        onReasoning.accept(reasoning);
                    }
                    String piece = delta.path("content").asText("");
                    if (StringUtils.hasText(piece)) {
                        full.append(piece);
                        if (onDelta != null) {
                            onDelta.accept(piece);
                        }
                    }
                } catch (Exception parseEx) {
                    log.debug("跳过无法解析的 SSE 行: {}", truncate(data, 80));
                }
            }
        }
        String text = full.toString().trim();
        if (!StringUtils.hasText(text)) {
            throw new BusinessException("AI 流式返回内容为空（" + ep.displayName() + "）");
        }
        return text;
    }

    private String invokeChatCompletions(ResolvedEndpoint ep, String model,
                                         String systemPrompt, String userPrompt, Double temperature,
                                         boolean deepThink, Double topP) {
        int timeoutSec = Math.max(10, aiProperties.getTimeoutSeconds());
        if (AiProperties.PROVIDER_TONGYI.equals(ep.provider())) {
            timeoutSec = Math.max(timeoutSec, deepThink ? 300 : 90);
        } else if (deepThink) {
            timeoutSec = Math.max(timeoutSec, 240);
        }
        Duration timeout = Duration.ofSeconds(timeoutSec);
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);

        RestClient.Builder clientBuilder = RestClient.builder()
                .baseUrl(ep.baseUrl())
                .requestFactory(requestFactory)
                .defaultHeader("Authorization", "Bearer " + ep.apiKey());
        if (AiProperties.PROVIDER_TONGYI.equals(ep.provider())) {
            // 深度思考可能排队更久
            clientBuilder.defaultHeader("X-DashScope-Wait-Timeout", deepThink ? "120" : DASHSCOPE_WAIT_TIMEOUT);
        }
        RestClient client = clientBuilder.build();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", temperature != null ? temperature : 0.8);
        putTopP(body, topP);
        List<Map<String, String>> messages = new ArrayList<>();
        if (StringUtils.hasText(systemPrompt)) {
            messages.add(Map.of("role", "system", "content", systemPrompt));
        }
        messages.add(Map.of("role", "user", "content", userPrompt));
        body.put("messages", messages);
        if (deepThink && AiProperties.PROVIDER_TONGYI.equals(ep.provider())) {
            body.put("enable_thinking", true);
        }

        try {
            String raw = client.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return raw == null ? "" : raw;
        } catch (RestClientResponseException e) {
            String respBody = e.getResponseBodyAsString();
            throw new CallFailedException(e.getStatusCode().value(), respBody, isRateLimited(e));
        }
    }

    private ResolvedEndpoint resolveEndpoint(String p) {
        Optional<SysAiProvider> dbOpt = aiProviderService.findReady(p);
        if (dbOpt.isPresent()) {
            SysAiProvider row = dbOpt.get();
            String displayName = StringUtils.hasText(row.getProviderName())
                    ? row.getProviderName() : aiProperties.resolveDisplayName(p);
            String apiKey = row.getApiKey().trim();
            String model = StringUtils.hasText(row.getModel()) ? row.getModel().trim() : aiProperties.resolveModel(p);
            String baseUrl = StringUtils.hasText(row.getBaseUrl())
                    ? trimSlash(row.getBaseUrl()) : aiProperties.resolveBaseUrl(p);
            return new ResolvedEndpoint(p, displayName, apiKey, model, baseUrl);
        }
        if (aiProperties.isProviderConfigured(p)) {
            return new ResolvedEndpoint(
                    p,
                    aiProperties.resolveDisplayName(p),
                    aiProperties.resolveApiKey(p),
                    aiProperties.resolveModel(p),
                    aiProperties.resolveBaseUrl(p));
        }
        throw new BusinessException("未配置「" + aiProperties.resolveDisplayName(p) + "」的 API Key，请到「系统管理 → AI模型配置」中填写");
    }

    private List<String> modelCandidates(String provider, String preferred) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (StringUtils.hasText(preferred)) {
            set.add(preferred.trim());
        }
        if (AiProperties.PROVIDER_TONGYI.equals(provider)) {
            set.addAll(TONGYI_MODEL_FALLBACKS);
        }
        if (AiProperties.PROVIDER_DOUBAO.equals(provider)) {
            set.addAll(DOUBAO_MODEL_FALLBACKS);
        }
        return new ArrayList<>(set);
    }

    private boolean isInRateLimitCooldown(String provider) {
        Long until = rateLimitedUntil.get(provider);
        if (until == null) {
            return false;
        }
        if (until <= System.currentTimeMillis()) {
            rateLimitedUntil.remove(provider, until);
            return false;
        }
        return true;
    }

    private void markRateLimited(String provider) {
        rateLimitedUntil.put(provider, System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS);
    }

    private void clearRateLimit(String provider) {
        rateLimitedUntil.remove(provider);
    }

    private String cooldownMessage(String provider) {
        return "「" + aiProperties.resolveDisplayName(provider)
                + "」刚触发限流冷却。换同账号新 Key 通常无效（按主账号+模型计量）；"
                + "请到「AI模型配置」把通义模型改成 qwen-plus / qwen-flash，或先用智谱/DeepSeek，约 1 分钟后再试。";
    }

    private static boolean isRateLimited(RestClientResponseException e) {
        if (e.getStatusCode().value() == 429) {
            return true;
        }
        return isRateLimitedMessage(e.getResponseBodyAsString())
                || isRateLimitedMessage(e.getMessage());
    }

    private static boolean isRateLimitedMessage(String msg) {
        if (!StringUtils.hasText(msg)) {
            return false;
        }
        String m = msg.toLowerCase(Locale.ROOT);
        return m.contains("429")
                || m.contains("too many requests")
                || m.contains("limit_requests")
                || m.contains("rate limit")
                || m.contains("rate_limit")
                || m.contains("throttling")
                || m.contains("exceeded your current request limit");
    }

    private static String friendlyRateLimit(String displayName, String respBody, List<String> triedModels) {
        String requestId = extractRequestId(respBody);
        String models = triedModels == null || triedModels.isEmpty() ? "-" : String.join("/", triedModels);
        String tip = "「" + displayName + "」候选模型均被阿里云返回 429（已试：" + models + "）。"
                + "限流按主账号+模型独立计算，换同账号新 Key 往往无效；"
                + "请到百炼控制台核对该模型调用量/是否开通，或改用 qwen-plus、qwen-flash，或先用智谱/DeepSeek。";
        if (StringUtils.hasText(requestId)) {
            tip += " request_id=" + requestId;
        }
        return tip;
    }

    private static String friendlyProbeError(String displayName, CallFailedException e) {
        if (e.rateLimited()) {
            return friendlyRateLimit(displayName, e.body(), List.of());
        }
        if (isModelUnavailable(e)) {
            return modelUnavailableMessage(displayName, e, List.of());
        }
        return "探测失败（" + displayName + "）HTTP " + e.httpStatus() + ": " + truncate(e.body(), 280);
    }

    /**
     * 模型不可用（可切换候选）判定：火山方舟用 404 + ModelNotOpen 表示「账号未开通模型」，
     * 用 404 + InvalidEndpointOrModel.NotFound 表示「模型 ID 不存在或已下线」。
     * 401/403 属于 Key/权限问题，必须原样报错，不能盲目换模型。
     */
    private static boolean isModelUnavailable(CallFailedException e) {
        if (e.httpStatus() != 404) {
            return false;
        }
        String body = nz(e.body());
        return body.contains("ModelNotOpen")
                || body.contains("InvalidEndpointOrModel.NotFound")
                || body.contains("ModelNotFound");
    }

    /** 把厂商的英文 404 翻译成可执行的中文操作指引 */
    private static String modelUnavailableMessage(String displayName, CallFailedException e, List<String> models) {
        String body = nz(e.body());
        String prefix = "探测/调用失败（" + displayName + "）HTTP 404：";
        String reason;
        if (body.contains("ModelNotOpen")) {
            reason = "账号未开通该模型。火山方舟需要在控制台「方舟 → 开通管理」逐个开通模型后才能调用，仅申请 API Key 不够；"
                    + "已尝试的候选模型均返回 ModelNotOpen。";
        } else if (body.contains("InvalidEndpointOrModel.NotFound")) {
            reason = "模型 ID 不存在或已下线（doubao-seed-1-6-* 系列已于 2026-09 停止服务）。";
        } else {
            return prefix + "模型名不存在或未开通，请核对厂商控制台里的 Model ID。" + truncate(body, 200);
        }
        return prefix + reason
                + " 处理：①在火山方舟控制台开通 doubao-seed-2-1-lite-260915（或其它在售模型）；"
                + "②或创建「推理接入点」，把 ep- 开头的接入点 ID 填入「系统管理 → AI模型配置 → 模型名」；"
                + "③确认 API Key 与模型属于同一个项目空间。"
                + (models.isEmpty() ? "" : " 已尝试：" + String.join(" / ", models) + "。");
    }

    private static String extractRequestId(String body) {
        if (!StringUtils.hasText(body)) {
            return "";
        }
        int idx = body.indexOf("request_id");
        if (idx < 0) {
            return "";
        }
        int colon = body.indexOf(':', idx);
        int q1 = body.indexOf('"', colon + 1);
        int q2 = q1 >= 0 ? body.indexOf('"', q1 + 1) : -1;
        if (q1 >= 0 && q2 > q1) {
            return body.substring(q1 + 1, q2);
        }
        return "";
    }

    private static String friendlyAiError(String displayName, Exception e) {
        String detail = e == null ? "" : e.getMessage();
        if (e instanceof CallFailedException cfe) {
            if (isModelUnavailable(cfe)) {
                return modelUnavailableMessage(displayName, cfe, List.of());
            }
            detail = cfe.httpStatus() + ": " + truncate(cfe.body(), 280);
        } else if (e instanceof RestClientResponseException re) {
            detail = re.getStatusCode().value() + " " + re.getStatusText()
                    + (StringUtils.hasText(re.getResponseBodyAsString())
                    ? ": " + truncate(re.getResponseBodyAsString(), 280) : "");
        }
        return "调用 AI 失败（" + displayName + "）: " + truncate(nz(detail), 400);
    }

    /** null 或越界时不传，避免部分厂商校验失败 */
    private static void putTopP(Map<String, Object> body, Double topP) {
        if (topP == null || topP <= 0 || topP > 1) {
            return;
        }
        body.put("top_p", topP);
    }

    private static String truncate(String s, int max) {
        if (!StringUtils.hasText(s)) {
            return "";
        }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String trimSlash(String url) {
        String u = url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    private record ResolvedEndpoint(String provider, String displayName, String apiKey, String model, String baseUrl) {
    }

    private static final class CallFailedException extends RuntimeException {
        private final int httpStatus;
        private final String body;
        private final boolean rateLimited;

        CallFailedException(int httpStatus, String body, boolean rateLimited) {
            super("HTTP " + httpStatus);
            this.httpStatus = httpStatus;
            this.body = body == null ? "" : body;
            this.rateLimited = rateLimited;
        }

        int httpStatus() {
            return httpStatus;
        }

        String body() {
            return body;
        }

        boolean rateLimited() {
            return rateLimited;
        }
    }
}
