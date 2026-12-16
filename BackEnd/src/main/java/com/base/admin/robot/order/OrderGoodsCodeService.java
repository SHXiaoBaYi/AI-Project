package com.base.admin.robot.order;

import com.base.admin.service.AiChatService;
import com.base.admin.service.DebaoAppService;
import com.base.admin.service.DebaoPopClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 用企得宝 {@code foonsu.erp.sysGoods.list} 按品名回填商品编码（及规格/标准售价）。
 * 接口不支持自由品名检索，本地做归一化匹配。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderGoodsCodeService {

    private final DebaoAppService debaoAppService;
    private final DebaoPopClient debaoPopClient;

    @Autowired(required = false)
    private AiChatService aiChatService;

    private final AtomicReference<CachedGoods> cache = new AtomicReference<>();

    private record CachedGoods(long loadedAtMs, List<DebaoPopClient.SysGoods> goods) {
    }

    /**
     * 为批次行补齐商品编码；凭证缺失或接口失败时写说明，不抛错阻断出表。
     */
    public void enrich(OrderBatch batch) {
        enrich(batch, false);
    }

    /**
     * 发货单单聊回复制文本时调用：匹配到唯一标准品名后，用主数据全称替换原文品名。
     */
    public void enrichForShipCopy(OrderBatch batch) {
        enrich(batch, true);
    }

    private void enrich(OrderBatch batch, boolean rewriteProductName) {
        if (batch == null || batch.getLines().isEmpty()) {
            return;
        }
        List<DebaoPopClient.SysGoods> catalog;
        try {
            catalog = loadCatalog();
        } catch (Exception ex) {
            String msg = "企得宝商品主数据拉取失败：" + ex.getMessage();
            batch.setGoodsLookupNote(msg);
            log.warn(msg);
            for (OrderLine line : batch.getLines()) {
                if (!StringUtils.hasText(line.getGoodsCode())) {
                    line.setGoodsMatchNote("未匹配（主数据不可用）");
                }
            }
            return;
        }
        if (catalog.isEmpty()) {
            batch.setGoodsLookupNote("企得宝系统商品列表为空，商品编码未回填");
            return;
        }

        int matched = 0;
        int missing = 0;
        int multi = 0;
        for (OrderLine line : batch.getLines()) {
            if (StringUtils.hasText(line.getGoodsCode())) {
                if (!StringUtils.hasText(line.getGoodsMatchNote())) {
                    line.setGoodsMatchNote("原文已有编码");
                }
                matched++;
                continue;
            }
            String name = line.getProductName();
            if (!StringUtils.hasText(name)) {
                line.setGoodsMatchNote("无品名");
                missing++;
                continue;
            }
            MatchResult mr = match(name, catalog);
            if (!exactName(name, mr.goods())) {
                MatchResult ai = matchByAi(name, catalog, mr);
                if (ai.goods() != null) {
                    mr = ai;
                }
            }
            if (mr.goods() != null) {
                line.setGoodsCode(nullToEmpty(mr.goods().goodsCode()));
                if (rewriteProductName && mr.useStandardName() && StringUtils.hasText(mr.goods().goodsName())) {
                    line.setProductName(mr.goods().goodsName().trim());
                }
                if (!StringUtils.hasText(line.getGoodsSpec()) && StringUtils.hasText(mr.goods().specs())) {
                    line.setGoodsSpec(mr.goods().specs());
                }
                if (line.getUnitPrice() == null && mr.goods().salePrice() != null) {
                    line.setUnitPrice(mr.goods().salePrice());
                }
                line.setGoodsMatchNote(mr.note());
                if (mr.ambiguous()) {
                    multi++;
                } else {
                    matched++;
                }
            } else {
                line.setGoodsMatchNote(mr.note());
                missing++;
            }
        }
        batch.setGoodsLookupNote("企得宝商品匹配：已匹配 " + matched
                + "，多候选取最优 " + multi
                + "，未匹配 " + missing
                + "（主数据 " + catalog.size() + " 条）");
    }

    private static boolean exactName(String productName, DebaoPopClient.SysGoods goods) {
        if (goods == null || !StringUtils.hasText(productName)) {
            return false;
        }
        String needle = normalize(productName);
        return needle.equals(normalize(goods.goodsName())) || needle.equals(normalize(goods.shortGoodsName()));
    }

    private MatchResult matchByAi(String productName, List<DebaoPopClient.SysGoods> catalog, MatchResult fallback) {
        if (aiChatService == null || catalog == null || catalog.isEmpty()) {
            return fallback == null ? new MatchResult(null, "未匹配", false, 0) : fallback;
        }
        try {
            if (!aiChatService.isEnabled()) {
                return fallback;
            }
            List<DebaoPopClient.SysGoods> candidates = candidatesForAi(productName, catalog);
            if (candidates.isEmpty()) {
                return fallback;
            }
            StringBuilder list = new StringBuilder();
            for (DebaoPopClient.SysGoods g : candidates) {
                list.append(nullToEmpty(g.goodsCode())).append(" | ")
                        .append(nullToEmpty(g.goodsName())).append(" | ")
                        .append(nullToEmpty(g.shortGoodsName())).append(" | ")
                        .append(nullToEmpty(g.specs())).append('\n');
            }
            String system = "你是商品匹配助手。客户给出的商品名可能不是全称，可能是简称、别称或省略写法。"
                    + "只能从候选列表中选出最可能的一个商品编码，不要编造编码。"
                    + "无法确定时 goodsCode 返回空字符串。只输出 JSON：{\"goodsCode\":\"\"}";
            String user = "客户商品名：" + productName + "\n候选（编码 | 全称 | 简称 | 规格）：\n" + list;
            String content = aiChatService.chat(system, user, null, 0.1);
            String code = parseGoodsCode(content);
            if (!StringUtils.hasText(code)) {
                return fallback;
            }
            for (DebaoPopClient.SysGoods g : catalog) {
                if (g != null && code.equals(g.goodsCode())) {
                    return new MatchResult(g, "AI匹配：" + nullToEmpty(g.goodsName()) + "/" + code, false, 1000);
                }
            }
        } catch (Exception ex) {
            log.warn("AI goods match failed: {}", ex.getMessage());
        }
        return fallback;
    }

    static String parseGoodsCode(String content) {
        if (!StringUtils.hasText(content)) {
            return "";
        }
        String s = content.trim();
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return "";
        }
        try {
            JsonNode root = new ObjectMapper().readTree(s.substring(start, end + 1));
            return root.path("goodsCode").asText("").trim();
        } catch (Exception ex) {
            return "";
        }
    }

    private static List<DebaoPopClient.SysGoods> candidatesForAi(String productName,
                                                                List<DebaoPopClient.SysGoods> catalog) {
        String needle = normalize(productName);
        List<Scored> scored = new ArrayList<>();
        for (DebaoPopClient.SysGoods g : catalog) {
            if (g == null || !StringUtils.hasText(g.goodsCode())) {
                continue;
            }
            int score = score(needle, normalize(g.goodsName()), normalize(g.shortGoodsName()), normalize(g.specs()));
            if (score <= 0) {
                score = partialScore(needle, normalize(g.goodsName()), normalize(g.shortGoodsName()));
            }
            if (score > 0) {
                scored.add(new Scored(g, score));
            }
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed());
        List<DebaoPopClient.SysGoods> out = new ArrayList<>();
        for (Scored item : scored) {
            out.add(item.goods());
            if (out.size() >= 40) {
                break;
            }
        }
        if (out.isEmpty()) {
            for (DebaoPopClient.SysGoods g : catalog) {
                if (g != null && StringUtils.hasText(g.goodsCode())) {
                    out.add(g);
                }
                if (out.size() >= 60) {
                    break;
                }
            }
        }
        return out;
    }

    private static int partialScore(String needle, String goodsName, String shortName) {
        if (!StringUtils.hasText(needle)) {
            return 0;
        }
        int best = 0;
        for (String hay : List.of(goodsName == null ? "" : goodsName, shortName == null ? "" : shortName)) {
            if (!StringUtils.hasText(hay)) {
                continue;
            }
            int hit = 0;
            for (int i = 0; i < needle.length(); i++) {
                if (hay.indexOf(needle.charAt(i)) >= 0) {
                    hit++;
                }
            }
            best = Math.max(best, hit);
        }
        return best;
    }

    private List<DebaoPopClient.SysGoods> loadCatalog() {
        CachedGoods cached = cache.get();
        long now = System.currentTimeMillis();
        if (cached != null && now - cached.loadedAtMs() < 10 * 60_000L && cached.goods() != null) {
            return cached.goods();
        }
        return loadFreshCatalog();
    }

    /** 报单用：每次向企得宝拉当前启用商品，不走十分钟缓存。主数据改名后，下一次报单用新名称。 */
    public List<DebaoPopClient.SysGoods> loadFreshCatalog() {
        DebaoAppService.Stored stored = debaoAppService.requireStored();
        List<DebaoPopClient.SysGoods> goods = debaoPopClient.listEnabledSysGoods(stored);
        List<DebaoPopClient.SysGoods> copy = goods == null ? List.of() : List.copyOf(goods);
        cache.set(new CachedGoods(System.currentTimeMillis(), copy));
        return copy;
    }

    /**
     * 业务给的简称：取得分够高的标准品名。多个候选时取最高分，由发货单备注说明，不拦住出单。
     */
    public String bestStandardName(String productName) {
        try {
            MatchResult mr = match(productName, loadCatalog());
            if (mr.goods() == null || mr.score() < 500 || !StringUtils.hasText(mr.goods().goodsName())) {
                return "";
            }
            return mr.goods().goodsName().trim();
        } catch (Exception ex) {
            return "";
        }
    }

    /** 命中企得宝商品时返回当前 goodsName；未命中返回空。 */
    public String standardName(String productName, List<DebaoPopClient.SysGoods> catalog) {
        MatchResult mr = match(productName, catalog);
        if (mr.goods() == null || !StringUtils.hasText(mr.goods().goodsName())) {
            return "";
        }
        return mr.goods().goodsName().trim();
    }

    record MatchResult(DebaoPopClient.SysGoods goods, String note, boolean ambiguous, int score) {
        /** 唯一且包含/精确匹配时，才用主数据全称替换客户写法。 */
        boolean useStandardName() {
            return goods != null && !ambiguous && score >= 500 && StringUtils.hasText(goods.goodsName());
        }
    }

    static MatchResult match(String productName, List<DebaoPopClient.SysGoods> catalog) {
        String needle = normalize(productName);
        if (!StringUtils.hasText(needle) || catalog == null || catalog.isEmpty()) {
            return new MatchResult(null, "未匹配", false, 0);
        }

        List<Scored> scored = new ArrayList<>();
        for (DebaoPopClient.SysGoods g : catalog) {
            if (g == null || !StringUtils.hasText(g.goodsCode())) {
                continue;
            }
            int score = score(needle, normalize(g.goodsName()), normalize(g.shortGoodsName()),
                    normalize(g.specs()));
            if (score > 0) {
                scored.add(new Scored(g, score));
            }
        }
        if (scored.isEmpty()) {
            return new MatchResult(null, "未匹配：" + productName, false, 0);
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed());
        Scored best = scored.get(0);
        boolean ambiguous = scored.size() > 1 && scored.get(1).score() == best.score();
        if (ambiguous) {
            return new MatchResult(best.goods(),
                    "多候选取最高分：" + best.goods().goodsName() + "/" + best.goods().goodsCode(),
                    true, best.score());
        }
        return new MatchResult(best.goods(),
                "已匹配：" + best.goods().goodsName() + "/" + best.goods().goodsCode(),
                false, best.score());
    }

    private record Scored(DebaoPopClient.SysGoods goods, int score) {
    }

    static int score(String needle, String goodsName, String shortName, String specs) {
        if (!StringUtils.hasText(needle)) {
            return 0;
        }
        int best = 0;
        best = Math.max(best, scoreOne(needle, goodsName));
        best = Math.max(best, scoreOne(needle, shortName));
        if (StringUtils.hasText(specs)) {
            best = Math.max(best, scoreOne(needle, goodsName + specs) / 2);
        }
        return best;
    }

    private static int scoreOne(String needle, String hay) {
        if (!StringUtils.hasText(hay)) {
            return 0;
        }
        if (needle.equals(hay)) {
            return 1000;
        }
        if (hay.contains(needle) || needle.contains(hay)) {
            int cover = Math.min(needle.length(), hay.length()) * 10;
            return 700 + cover;
        }
        // 去空格后包含
        String n2 = needle.replace(" ", "");
        String h2 = hay.replace(" ", "");
        if (h2.contains(n2) || n2.contains(h2)) {
            return 500 + Math.min(n2.length(), h2.length());
        }
        // 共同汉字数粗略分
        int common = 0;
        for (int i = 0; i < needle.length(); i++) {
            char c = needle.charAt(i);
            if (hay.indexOf(c) >= 0) {
                common++;
            }
        }
        if (common >= 2 && common * 2 >= needle.length()) {
            return 100 + common;
        }
        return 0;
    }

    static String normalize(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase(Locale.ROOT)
                .replace('\u00A0', ' ')
                .replaceAll("[\\s\\-_/．.·•（）()【】\\[\\]]+", "")
                .trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
