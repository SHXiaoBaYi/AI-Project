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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 用企得宝 {@code foonsu.erp.sysGoods.list} 按品名回填商品编码（及规格/标准售价）。
 * 接口不支持按品名检索：整张启用商品表分页拉一次，再按本批品名在这张表里找候选。
 * 只有企得宝里查出的商品才交给 AI 选编码。AI 不生成品名；写回的名称是选中商品的全称。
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
     * 发货单单聊：全称对上就用主数据名称。对不上不叫 AI，直接把候选列出来追问，避免回复卡住。
     */
    public void enrichForShipCopy(OrderBatch batch) {
        enrich(batch, true, false);
    }

    private void enrich(OrderBatch batch, boolean rewriteProductName) {
        enrich(batch, rewriteProductName, true);
    }

    private void enrich(OrderBatch batch, boolean rewriteProductName, boolean allowAi) {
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
        Map<OrderLine, MatchResult> pending = new LinkedHashMap<>();
        List<String> aiNames = new ArrayList<>();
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
            List<DebaoPopClient.SysGoods> hits = searchHits(name, catalog);
            if (hits.isEmpty()) {
                // 发货单里已经写了具体品名就照原文收下。只有「羊」「牛」这种一个字才追问。
                if (!allowAi && normalize(name).length() > 1) {
                    line.setGoodsMatchNote("原文保留");
                    continue;
                }
                line.setGoodsMatchNote("待确认：" + name.trim() + "在商品库里没有，请发具体商品名称");
                missing++;
                continue;
            }
            DebaoPopClient.SysGoods exact = singleExact(name, hits);
            if (exact != null) {
                pending.put(line, matchedGoods(exact, "已匹配"));
                continue;
            }
            if (hits.size() == 1) {
                pending.put(line, matchedGoods(hits.get(0), "已匹配"));
                continue;
            }
            if (!allowAi) {
                // 发货单不在这里等商品 AI。一个字的「羊」「牛」才追问；羊肉、牛羊肉是大客户整单共用的品名，先收下。
                if (normalize(name).length() <= 1) {
                    line.setGoodsMatchNote(confirmNote(name.trim(), hits));
                    missing++;
                } else {
                    line.setGoodsMatchNote("简称保留");
                }
                continue;
            }
            if (normalize(name).length() <= 2) {
                line.setGoodsMatchNote(confirmNote(name.trim(), hits));
                missing++;
                continue;
            }
            pending.put(line, new MatchResult(null, "", false, 0));
            aiNames.add(name.trim());
        }
        Map<String, String> aiCodes = matchManyByAi(aiNames, catalog);
        for (Map.Entry<OrderLine, MatchResult> entry : pending.entrySet()) {
            OrderLine line = entry.getKey();
            String name = line.getProductName().trim();
            MatchResult mr = entry.getValue();
            if (mr.goods() == null) {
                List<DebaoPopClient.SysGoods> hits = searchHits(name, catalog);
                String code = aiCodes.get(normalize(name));
                DebaoPopClient.SysGoods chosen = findHit(hits, code);
                if (chosen != null) {
                    mr = matchedGoods(chosen, "AI匹配");
                } else if (hits.size() == 1) {
                    mr = matchedGoods(hits.get(0), "已匹配");
                } else {
                    line.setGoodsMatchNote(confirmNote(name, hits));
                    missing++;
                    continue;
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

    private static final int GOODS_AI_BATCH = 25;

    private static final String GOODS_SYSTEM = "你是商品匹配助手。每个客户商品名都已经在企得宝查过，结果列在该名称下面。"
            + "只能从该名称自己的结果里选一个编码，不要选别的名称下面的编码，不要编造编码。"
            + "不要生成、改写或新造商品名称。对不上就 goodsCode 返回空字符串。"
            + "只输出 JSON：{\"items\":[{\"name\":\"客户商品名\",\"goodsCode\":\"\"}]}";

    /** 对不上全称的品名一次问完。键是归一化品名，值是候选里真实存在的编码。 */
    private Map<String, String> matchManyByAi(List<String> productNames, List<DebaoPopClient.SysGoods> catalog) {
        Map<String, String> found = new LinkedHashMap<>();
        if (aiChatService == null || productNames == null || productNames.isEmpty()
                || catalog == null || catalog.isEmpty()) {
            return found;
        }
        try {
            if (!aiChatService.isEnabled()) {
                return found;
            }
        } catch (Exception ex) {
            return found;
        }
        List<String> unique = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        Map<String, List<DebaoPopClient.SysGoods>> hitsByName = new LinkedHashMap<>();
        for (String name : productNames) {
            if (!StringUtils.hasText(name)) {
                continue;
            }
            String key = normalize(name);
            if (seen.contains(key)) {
                continue;
            }
            List<DebaoPopClient.SysGoods> hits = searchHits(name, catalog);
            if (hits.isEmpty()) {
                continue;
            }
            seen.add(key);
            unique.add(name.trim());
            hitsByName.put(name.trim(), hits);
        }
        for (int from = 0; from < unique.size(); from += GOODS_AI_BATCH) {
            List<String> chunk = unique.subList(from, Math.min(unique.size(), from + GOODS_AI_BATCH));
            try {
                String content = aiChatService.chat(GOODS_SYSTEM, goodsUser(chunk, hitsByName), null, 0.1);
                Map<String, String> parsed = parseGoodsCodes(content);
                for (String name : chunk) {
                    String code = lookupCode(parsed, name);
                    if (findHit(hitsByName.get(name), code) != null) {
                        found.put(normalize(name), code);
                    }
                }
                log.info("goods AI batch done, names={}", chunk.size());
            } catch (Exception ex) {
                log.warn("AI goods batch match failed: {}", ex.getMessage());
            }
        }
        return found;
    }

    private static String goodsUser(List<String> names, Map<String, List<DebaoPopClient.SysGoods>> hitsByName) {
        StringBuilder sb = new StringBuilder();
        sb.append("每个客户商品名下面是企得宝已经查到的商品。只许从该名称自己的结果里选编码。\n");
        for (String name : names) {
            sb.append("客户商品名：").append(name).append('\n');
            List<DebaoPopClient.SysGoods> hits = hitsByName.get(name);
            if (hits == null) {
                continue;
            }
            for (DebaoPopClient.SysGoods g : hits) {
                sb.append(nullToEmpty(g.goodsCode())).append(" | ")
                        .append(nullToEmpty(g.goodsName())).append(" | ")
                        .append(nullToEmpty(g.shortGoodsName())).append(" | ")
                        .append(nullToEmpty(g.specs())).append('\n');
            }
        }
        return sb.toString();
    }

    private static String lookupCode(Map<String, String> parsed, String name) {
        if (parsed.containsKey(name)) {
            return parsed.get(name);
        }
        String key = normalize(name);
        for (Map.Entry<String, String> entry : parsed.entrySet()) {
            if (key.equals(normalize(entry.getKey()))) {
                return entry.getValue();
            }
        }
        return "";
    }

    /** 在已拉下的企得宝商品里按品名找包含或全称命中。没有这种命中就不交给 AI。 */
    static List<DebaoPopClient.SysGoods> searchHits(String productName, List<DebaoPopClient.SysGoods> catalog) {
        String needle = normalize(productName);
        if (!StringUtils.hasText(needle) || catalog == null || catalog.isEmpty()) {
            return List.of();
        }
        List<Scored> scored = new ArrayList<>();
        for (DebaoPopClient.SysGoods g : catalog) {
            if (g == null || !StringUtils.hasText(g.goodsCode())) {
                continue;
            }
            int score = score(needle, normalize(g.goodsName()), normalize(g.shortGoodsName()), normalize(g.specs()));
            if (score < 500 && (orderedHit(needle, normalize(g.goodsName()))
                    || orderedHit(needle, normalize(g.shortGoodsName())))) {
                score = 500;
            }
            if (score >= 500) {
                scored.add(new Scored(g, score));
            }
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed());
        List<DebaoPopClient.SysGoods> out = new ArrayList<>();
        for (Scored item : scored) {
            out.add(item.goods());
            if (out.size() >= 12) {
                break;
            }
        }
        return out;
    }

    /** 简称按顺序出现在企得宝品名里，例如「冰碴全羊」对上「冰碴驹俐全羊」。 */
    private static boolean orderedHit(String needle, String hay) {
        if (!StringUtils.hasText(needle) || !StringUtils.hasText(hay) || needle.length() < 2) {
            return false;
        }
        int index = 0;
        for (int i = 0; i < hay.length() && index < needle.length(); i++) {
            if (hay.charAt(i) == needle.charAt(index)) {
                index++;
            }
        }
        return index == needle.length();
    }

    private static DebaoPopClient.SysGoods findHit(List<DebaoPopClient.SysGoods> hits, String code) {
        if (!StringUtils.hasText(code) || hits == null) {
            return null;
        }
        for (DebaoPopClient.SysGoods g : hits) {
            if (g != null && code.equals(g.goodsCode())) {
                return g;
            }
        }
        return null;
    }

    private static DebaoPopClient.SysGoods singleExact(String name, List<DebaoPopClient.SysGoods> hits) {
        DebaoPopClient.SysGoods found = null;
        for (DebaoPopClient.SysGoods goods : hits) {
            if (!exactName(name, goods)) {
                continue;
            }
            if (found != null && !found.goodsCode().equals(goods.goodsCode())) {
                return null;
            }
            found = goods;
        }
        return found;
    }

    /** 查到多种商品、又不能唯一对应时，留给发货单追问。名称都来自企得宝，不由 AI 现编。 */
    static String confirmNote(String name, List<DebaoPopClient.SysGoods> hits) {
        StringBuilder options = new StringBuilder();
        int count = 0;
        for (DebaoPopClient.SysGoods goods : hits) {
            if (goods == null || !StringUtils.hasText(goods.goodsName())) {
                continue;
            }
            if (count >= 8) {
                break;
            }
            if (count > 0) {
                options.append('、');
            }
            options.append(goods.goodsName().trim());
            count++;
        }
        if (options.isEmpty()) {
            return "待确认：" + name + "具体是哪种商品";
        }
        return "待确认：" + name + "具体是哪种商品（" + options + "）";
    }

    private static MatchResult matchedGoods(DebaoPopClient.SysGoods goods, String prefix) {
        return new MatchResult(goods,
                prefix + "：" + nullToEmpty(goods.goodsName()) + "/" + nullToEmpty(goods.goodsCode()),
                false, 1000);
    }

    static Map<String, String> parseGoodsCodes(String content) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!StringUtils.hasText(content)) {
            return out;
        }
        String s = content.trim();
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start < 0 || end <= start) {
            start = s.indexOf('[');
            end = s.lastIndexOf(']');
        }
        if (start < 0 || end <= start) {
            return out;
        }
        try {
            JsonNode root = new ObjectMapper().readTree(s.substring(start, end + 1));
            JsonNode items = root.isArray() ? root : root.path("items");
            if (!items.isArray()) {
                return out;
            }
            for (JsonNode item : items) {
                String name = item.path("name").asText("").trim();
                if (!StringUtils.hasText(name)) {
                    continue;
                }
                out.put(name, item.path("goodsCode").asText("").trim());
            }
        } catch (Exception ex) {
            return out;
        }
        return out;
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

    List<DebaoPopClient.SysGoods> loadCatalog() {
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
