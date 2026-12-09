package com.base.admin.robot.order;

import com.base.admin.service.DebaoAppService;
import com.base.admin.service.DebaoPopClient;
import com.base.admin.service.DebaoPopClient.SysGoods;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 原文缺商品编码/单价时，用企得宝 {@code foonsu.erp.sysGoods.list} 拉启用商品做本地品名匹配回填。
 * 接口本身不支持按品名检索，故分页缓存主数据后匹配。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderDebaoGoodsResolver {

    private static final long CACHE_TTL_MS = 30 * 60 * 1000L;

    private final DebaoAppService debaoAppService;
    private final DebaoPopClient debaoPopClient;

    private final AtomicReference<CacheEntry> cache = new AtomicReference<>();

    private record CacheEntry(long loadedAt, List<SysGoods> goods) {
    }

    public record NameMatch(SysGoods goods, String note, boolean ambiguous) {
    }

    public void enrich(OrderBatch batch) {
        if (batch == null || batch.getLines().isEmpty()) {
            return;
        }
        boolean needLookup = false;
        for (OrderLine line : batch.getLines()) {
            if (!StringUtils.hasText(line.getProductName())) {
                continue;
            }
            if (!StringUtils.hasText(line.getGoodsCode()) || line.getUnitPrice() == null) {
                needLookup = true;
                break;
            }
        }
        if (!needLookup) {
            batch.setGoodsLookupNote("原文已含编码与单价，未请求企得宝商品接口");
            return;
        }

        List<SysGoods> catalog;
        try {
            catalog = loadCatalog();
        } catch (Exception ex) {
            log.warn("导单拉取企得宝商品失败: {}", ex.getMessage());
            batch.setGoodsLookupNote("企得宝商品查询失败：" + ex.getMessage() + "；编码/单价未回填");
            for (OrderLine line : batch.getLines()) {
                if (!StringUtils.hasText(line.getGoodsCode()) || line.getUnitPrice() == null) {
                    line.setGoodsMatchNote("企得宝查询失败，未回填");
                }
            }
            return;
        }
        if (catalog.isEmpty()) {
            batch.setGoodsLookupNote("企得宝启用商品为空，无法回填编码/单价");
            return;
        }

        int matched = 0;
        int missed = 0;
        int ambiguous = 0;
        for (OrderLine line : batch.getLines()) {
            if (!StringUtils.hasText(line.getProductName())) {
                continue;
            }
            boolean needCode = !StringUtils.hasText(line.getGoodsCode());
            boolean needPrice = line.getUnitPrice() == null;
            if (!needCode && !needPrice) {
                continue;
            }
            NameMatch hit = matchByName(line.getProductName(), catalog);
            if (hit == null) {
                missed++;
                line.setGoodsMatchNote("企得宝未匹配到商品：" + line.getProductName());
                continue;
            }
            if (hit.ambiguous()) {
                ambiguous++;
                line.setGoodsMatchNote(hit.note());
                continue;
            }
            SysGoods g = hit.goods();
            if (needCode && StringUtils.hasText(g.goodsCode())) {
                line.setGoodsCode(g.goodsCode());
            }
            if (needPrice && g.salePrice() != null) {
                line.setUnitPrice(g.salePrice());
                if (line.getAmount() == null && line.getQuantity() != null) {
                    line.setAmount(g.salePrice().multiply(line.getQuantity()));
                }
            }
            if (StringUtils.hasText(g.specs())) {
                line.setGoodsSpec(g.specs());
            }
            // 品名以企得宝标准名为准（便于核对），原文保留在匹配说明里
            String stdName = StringUtils.hasText(g.goodsName()) ? g.goodsName() : line.getProductName();
            if (!stdName.equals(line.getProductName())) {
                line.setGoodsMatchNote("已匹配企得宝「" + stdName + "」/" + g.goodsCode()
                        + "（原文：" + line.getProductName() + "）");
            } else {
                line.setGoodsMatchNote("已匹配企得宝 " + g.goodsCode()
                        + (g.salePrice() != null ? (" 售价" + g.salePrice()) : ""));
            }
            matched++;
        }
        batch.setGoodsLookupNote("企得宝商品主数据 " + catalog.size() + " 条；匹配成功 "
                + matched + "，未匹配 " + missed + "，多候选 " + ambiguous);
    }

    private List<SysGoods> loadCatalog() {
        CacheEntry existing = cache.get();
        long now = System.currentTimeMillis();
        if (existing != null && now - existing.loadedAt() < CACHE_TTL_MS) {
            return existing.goods();
        }
        DebaoAppService.Stored stored = debaoAppService.requireStored();
        if (stored.enabled() != null && stored.enabled() == 0) {
            throw new IllegalStateException("企得宝配置未启用");
        }
        List<SysGoods> goods = debaoPopClient.listEnabledSysGoods(stored);
        cache.set(new CacheEntry(now, List.copyOf(goods)));
        return goods;
    }

    /** 纯函数：按品名匹配系统商品（供单测）。 */
    public static NameMatch matchByName(String productName, List<SysGoods> catalog) {
        if (!StringUtils.hasText(productName) || catalog == null || catalog.isEmpty()) {
            return null;
        }
        String raw = productName.trim();
        String q = normalize(raw);

        List<SysGoods> exact = new ArrayList<>();
        for (SysGoods g : catalog) {
            if (raw.equals(g.goodsName()) || raw.equals(g.shortGoodsName())) {
                exact.add(g);
            }
        }
        if (exact.size() == 1) {
            return new NameMatch(exact.get(0), "exact", false);
        }
        if (exact.size() > 1) {
            return ambiguous(exact);
        }

        List<SysGoods> normExact = new ArrayList<>();
        for (SysGoods g : catalog) {
            if (q.equals(normalize(g.goodsName())) || q.equals(normalize(g.shortGoodsName()))) {
                normExact.add(g);
            }
        }
        if (normExact.size() == 1) {
            return new NameMatch(normExact.get(0), "normalized", false);
        }
        if (normExact.size() > 1) {
            return ambiguous(normExact);
        }

        List<Scored> scored = new ArrayList<>();
        for (SysGoods g : catalog) {
            String n = normalize(g.goodsName());
            String s = normalize(g.shortGoodsName());
            int score = 0;
            if (StringUtils.hasText(n) && (n.contains(q) || q.contains(n)) && Math.min(n.length(), q.length()) >= 2) {
                score = Math.max(score, overlapScore(q, n));
            }
            if (StringUtils.hasText(s) && (s.contains(q) || q.contains(s)) && Math.min(s.length(), q.length()) >= 2) {
                score = Math.max(score, overlapScore(q, s));
            }
            if (score > 0) {
                scored.add(new Scored(g, score));
            }
        }
        if (scored.isEmpty()) {
            return null;
        }
        scored.sort((a, b) -> Integer.compare(b.score, a.score));
        int best = scored.get(0).score;
        List<SysGoods> top = new ArrayList<>();
        for (Scored s : scored) {
            if (s.score == best) {
                top.add(s.goods);
            }
        }
        if (top.size() == 1) {
            return new NameMatch(top.get(0), "fuzzy:" + best, false);
        }
        return ambiguous(top);
    }

    private static NameMatch ambiguous(List<SysGoods> list) {
        StringBuilder sb = new StringBuilder("企得宝匹配到多个商品，请人工指定编码：");
        int n = 0;
        for (SysGoods g : list) {
            if (n++ > 0) {
                sb.append("；");
            }
            sb.append(g.goodsCode()).append('/').append(g.goodsName());
            if (n >= 5) {
                sb.append("…");
                break;
            }
        }
        return new NameMatch(null, sb.toString(), true);
    }

    private static int overlapScore(String a, String b) {
        // 越接近等长、包含关系越完整分越高
        int shorter = Math.min(a.length(), b.length());
        int longer = Math.max(a.length(), b.length());
        if (shorter == 0) {
            return 0;
        }
        return shorter * 100 / longer + shorter;
    }

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\s　\\-—_·•/\\\\（）()【】\\[\\]{}]", "")
                .toLowerCase();
    }

    private record Scored(SysGoods goods, int score) {
    }
}
