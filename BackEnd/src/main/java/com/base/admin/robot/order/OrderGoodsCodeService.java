package com.base.admin.robot.order;

import com.base.admin.service.DebaoAppService;
import com.base.admin.service.DebaoPopClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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

    private final AtomicReference<CachedGoods> cache = new AtomicReference<>();

    private record CachedGoods(long loadedAtMs, List<DebaoPopClient.SysGoods> goods) {
    }

    /**
     * 为批次行补齐商品编码；凭证缺失或接口失败时写说明，不抛错阻断出表。
     */
    public void enrich(OrderBatch batch) {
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
            if (mr.goods() != null) {
                line.setGoodsCode(nullToEmpty(mr.goods().goodsCode()));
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

    private List<DebaoPopClient.SysGoods> loadCatalog() {
        CachedGoods cached = cache.get();
        long now = System.currentTimeMillis();
        if (cached != null && now - cached.loadedAtMs() < 10 * 60_000L && cached.goods() != null) {
            return cached.goods();
        }
        DebaoAppService.Stored stored = debaoAppService.requireStored();
        List<DebaoPopClient.SysGoods> goods = debaoPopClient.listEnabledSysGoods(stored);
        List<DebaoPopClient.SysGoods> copy = goods == null ? List.of() : List.copyOf(goods);
        cache.set(new CachedGoods(now, copy));
        return copy;
    }

    record MatchResult(DebaoPopClient.SysGoods goods, String note, boolean ambiguous) {
    }

    static MatchResult match(String productName, List<DebaoPopClient.SysGoods> catalog) {
        String needle = normalize(productName);
        if (!StringUtils.hasText(needle) || catalog == null || catalog.isEmpty()) {
            return new MatchResult(null, "未匹配", false);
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
            return new MatchResult(null, "未匹配：" + productName, false);
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed());
        Scored best = scored.get(0);
        boolean ambiguous = scored.size() > 1 && scored.get(1).score() == best.score();
        if (ambiguous) {
            return new MatchResult(best.goods(),
                    "多候选取最高分：" + best.goods().goodsName() + "/" + best.goods().goodsCode(),
                    true);
        }
        return new MatchResult(best.goods(),
                "已匹配：" + best.goods().goodsName() + "/" + best.goods().goodsCode(),
                false);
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
