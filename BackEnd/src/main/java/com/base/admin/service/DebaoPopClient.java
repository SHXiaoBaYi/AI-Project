package com.base.admin.service;

import com.base.admin.domain.dto.OnlineKfDebaoTestDTO;
import com.base.admin.domain.dto.OnlineKfDebaoTraceDTO;
import com.base.admin.domain.vo.OnlineKfDebaoTestVO;
import com.base.admin.domain.vo.OnlineKfDebaoTraceVO;
import com.base.admin.service.DebaoAppService.Stored;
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
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 企业得宝(7debao) POP 网关客户端。
 *
 * <p>按开放平台「公共参数」说明实现：
 * <ul>
 *   <li>网关：正式 {@code https://api.7debao.com/router/api}，测试 {@code https://apitest.7debao.com/router/api}</li>
 *   <li>公共参数：client_id / method / partner_id / timestamp / v / format，全部按字母序排列</li>
 *   <li>签名：secret + 按序拼接(参数名+参数值) + secret，MD5 小写 32 位（secret 首尾各拼一次）</li>
 *   <li>请求：公共参数拼在 URL 上，业务参数放 body，POST，Content-Type=application/json</li>
 * </ul>
 * 凭证只在本方法内使用，不落库、不打日志。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DebaoPopClient {

    public static final String GATEWAY_PROD = "https://api.7debao.com/router/api";
    public static final String GATEWAY_TEST = "https://apitest.7debao.com/router/api";
    public static final String DEFAULT_PARTNER_ID = "foonsu-sdk-java-httpdns-20191113";
    public static final String DEFAULT_METHOD = "foonsu.erp.warehouse.list";
    public static final String METHOD_ORDERS_LIST = "foonsu.erp.orders.list";
    /** 按订单编号确认是否存在。文档 https://open.7debao.com/7?page_id=1853 */
    public static final String METHOD_ORDER_STATUS = "foonsu.erp.orders.listOrderStatus";
    public static final String METHOD_ROUTE_LIST = "foonsu.erp.routeRecord.list";
    /** 系统商品查询（商品信息/组合商品）；文档 pageSize 最大 50，无品名检索条件 */
    public static final String METHOD_SYS_GOODS_LIST = "foonsu.erp.sysGoods.list";
    public static final String METHOD_ORDERS_SAVE = "foonsu.erp.orders.save";
    public static final String METHOD_SHOP_INFO = "foonsu.erp.shop.shopInfo";

    private static final DateTimeFormatter GATEWAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 订单查询单页大小（文档上限 500） */
    private static final int ORDER_PAGE_SIZE = 200;
    /** 订单查询最多翻页数，防止拉全量（5 × 200 = 1000） */
    private static final int MAX_ORDER_PAGES = 5;
    /** 文档单页上限。一天超过这个数就继续翻页，直到当天读完再匹配 */
    public static final int ORDER_NO_DAY_PAGE_SIZE = 500;
    /** 按订单号最多往前查 3 段，每段 30 天，合计近一个季度 */
    public static final int ORDER_NO_QUARTER_WINDOWS = 3;
    /** 近一个季度仍未命中时，助手和导单配置原样返回这句话 */
    public static final String ORDER_BEYOND_QUARTER =
            "近一个季度查不到该订单信息，超过1个季度的订单暂不支持工具查询，请联系客服";
    /** 单日翻页保护（500 × 40 = 20000），避免 total 异常时不停请求 */
    private static final int ORDER_NO_DAY_MAX_PAGES = 40;
    /** 最多查询轨迹的运单号数量 */
    private static final int MAX_WAYBILLS = 20;
    /** 系统商品单页（文档上限 50） */
    private static final int SYS_GOODS_PAGE_SIZE = 50;
    /** 系统商品最多翻页（50 × 100 = 5000） */
    private static final int MAX_SYS_GOODS_PAGES = 100;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    /** 一次网关调用的原始结果 */
    private record CallResult(int httpStatus, String body, JsonNode json, String sign,
                              String requestUrl, String requestBody, long elapsedMs, String error) {
    }

    public OnlineKfDebaoTestVO testConnection(OnlineKfDebaoTestDTO dto) {
        boolean prod = "prod".equalsIgnoreCase(StringUtils.hasText(dto.getEnv()) ? dto.getEnv() : "test");
        String gateway = prod ? GATEWAY_PROD : GATEWAY_TEST;
        String clientId = StringUtils.hasText(dto.getClientId()) ? dto.getClientId().trim() : "";
        String secret = StringUtils.hasText(dto.getClientSecret()) ? dto.getClientSecret().trim() : "";
        if (clientId.isEmpty() || secret.isEmpty()) {
            throw new IllegalArgumentException("缺少 client_id 或 client_secret，且没有已保存的企得宝配置");
        }
        String partnerId = StringUtils.hasText(dto.getPartnerId()) ? dto.getPartnerId().trim() : DEFAULT_PARTNER_ID;
        String method = StringUtils.hasText(dto.getMethod()) ? dto.getMethod().trim() : DEFAULT_METHOD;

        OnlineKfDebaoTestVO vo = new OnlineKfDebaoTestVO();
        vo.setGateway(gateway);
        vo.setMethod(method);

        String bodyJson;
        try {
            bodyJson = objectMapper.writeValueAsString(dto.getBizParams() == null ? Map.of() : dto.getBizParams());
        } catch (Exception e) {
            vo.setSuccess(false);
            vo.setError("业务参数不是合法的 JSON 对象：" + e.getMessage());
            return vo;
        }

        CallResult call = call(gateway, clientId, secret, partnerId, method, dto.getBizParams());
        vo.setSign(call.sign());
        vo.setRequestUrl(call.requestUrl());
        vo.setRequestBody(bodyJson);
        vo.setElapsedMs(call.elapsedMs());
        vo.setHttpStatus(call.httpStatus());
        vo.setResponseBody(call.body());
        if (call.error() != null) {
            vo.setSuccess(false);
            vo.setError(call.error());
            return vo;
        }
        boolean ok = call.httpStatus() >= 200 && call.httpStatus() < 300;
        vo.setSuccess(ok);
        if (!ok) {
            vo.setError("网关返回 HTTP " + call.httpStatus() + "，请检查凭证与签名参数");
        }
        return vo;
    }

    /**
     * 按手机号查订单物流轨迹：
     * 1. foonsu.erp.orders.list 在时间窗内分页拉订单（上限 1000 条）；
     * 2. 按 receiverMobile / receiverPhone 匹配手机号（网关回脱敏号时按通配匹配）；
     * 3. 对命中订单的运单号（上限 20）调 foonsu.erp.routeRecord.list 拿轨迹。
     */
    public OnlineKfDebaoTraceVO traceByMobile(OnlineKfDebaoTraceDTO dto, Stored stored) {
        return traceByKeys(stored,
                dto == null ? "" : dto.getMobile(),
                "",
                "",
                dto == null ? null : dto.getBeginDate(),
                dto == null ? null : dto.getEndDate(),
                dto == null ? null : dto.getTimeType(),
                dto == null ? null : dto.getShopId(),
                dto == null || dto.getOnlyDelivered() == null || Boolean.TRUE.equals(dto.getOnlyDelivered()));
    }

    /**
     * 按手机号 / 订单号 / 交易单号查物流（机器人跟单话术用）。
     * 有订单编号时，助手和导单配置走 {@link #tryWebOrderNo}：状态确认后只按订单号、每 30 天一段往前查，最多一个季度。
     * 没有单号时按修改时间查近 14 天手机号。
     */
    public OnlineKfDebaoTraceVO traceByKeys(Stored stored, String mobile, String orderNo, String tradeNo) {
        return traceByKeys(stored, mobile, orderNo, tradeNo, null, null, "1", null, false);
    }

    private OnlineKfDebaoTraceVO traceByKeys(Stored stored, String mobileRaw, String orderNoRaw, String tradeNoRaw,
                                             String beginDateRaw, String endDateRaw, String timeTypeRaw,
                                             Long shopId, boolean onlyDelivered) {
        OnlineKfDebaoTraceVO vo = new OnlineKfDebaoTraceVO();
        long start = System.currentTimeMillis();
        String mobile = mobileRaw == null ? "" : mobileRaw.trim();
        String orderNo = orderNoRaw == null ? "" : orderNoRaw.trim();
        String tradeNo = tradeNoRaw == null ? "" : tradeNoRaw.trim();
        vo.setMobile(mobile);

        String timeType = StringUtils.hasText(timeTypeRaw) ? timeTypeRaw.trim() : "1";
        vo.setTimeType(timeType);
        String endDate = StringUtils.hasText(endDateRaw) ? endDateRaw.trim()
                : LocalDateTime.now().format(GATEWAY_TIME);
        String beginDate = StringUtils.hasText(beginDateRaw) ? beginDateRaw.trim()
                : LocalDateTime.now().minusDays(14).format(GATEWAY_TIME);
        vo.setEndDate(endDate);
        vo.setBeginDate(beginDate);

        if (stored == null || !StringUtils.hasText(stored.clientId()) || !StringUtils.hasText(stored.clientSecret())) {
            vo.setError("企得宝凭证缺失");
            vo.setElapsedMs(System.currentTimeMillis() - start);
            return vo;
        }
        if (!StringUtils.hasText(mobile) && !StringUtils.hasText(orderNo) && !StringUtils.hasText(tradeNo)) {
            vo.setError("请提供手机号或订单号");
            vo.setElapsedMs(System.currentTimeMillis() - start);
            return vo;
        }

        String clientId = stored.clientId().trim();
        String secret = stored.clientSecret().trim();
        String partnerId = DEFAULT_PARTNER_ID;
        String gateway = "prod".equalsIgnoreCase(stored.gatewayEnv()) ? GATEWAY_PROD : GATEWAY_TEST;

        try {
            LocalDateTime b = LocalDateTime.parse(beginDate, GATEWAY_TIME);
            LocalDateTime e = LocalDateTime.parse(endDate, GATEWAY_TIME);
            if (!b.isBefore(e)) {
                vo.setError("起始时间必须早于结束时间");
                vo.setElapsedMs(System.currentTimeMillis() - start);
                return vo;
            }
            if (java.time.Duration.between(b, e).toDays() > 31) {
                vo.setError("时间间隔不能超过 31 天（订单接口限制）");
                vo.setElapsedMs(System.currentTimeMillis() - start);
                return vo;
            }
        } catch (Exception e) {
            vo.setError("时间格式应为 yyyy-MM-dd HH:mm:ss：" + e.getMessage());
            vo.setElapsedMs(System.currentTimeMillis() - start);
            return vo;
        }

        boolean byNo = StringUtils.hasText(orderNo) || StringUtils.hasText(tradeNo);
        if (StringUtils.hasText(orderNo)) {
            OrderPresence presence = confirmOrderPresence(gateway, clientId, secret, partnerId, orderNo);
            if (presence.error() != null) {
                vo.setError(presence.error());
                vo.setElapsedMs(System.currentTimeMillis() - start);
                return vo;
            }
            if (!presence.present()) {
                vo.setScannedOrders(0);
                vo.setMatchedOrders(0);
                vo.setElapsedMs(System.currentTimeMillis() - start);
                return vo;
            }
        }
        ScanOrders found = byNo
                ? scanByOrderNo(gateway, clientId, secret, partnerId, shopId, mobile, orderNo, tradeNo)
                : scanOrders(gateway, clientId, secret, partnerId,
                beginDate, endDate, timeType, shopId, mobile, orderNo, tradeNo, false);
        if (found.error() != null) {
            vo.setError(found.error());
            vo.setElapsedMs(System.currentTimeMillis() - start);
            return vo;
        }
        java.util.List<JsonNode> matched = found.matched();
        int scanned = found.scanned();
        vo.setScannedOrders(scanned);
        vo.setMatchedOrders(matched.size());
        fillWaybills(vo, matched, orderNo, onlyDelivered, gateway, clientId, secret, partnerId);
        vo.setElapsedMs(System.currentTimeMillis() - start);
        return vo;
    }

    /**
     * 订单号查询：状态接口没有该单就结束。有的话只带订单号，起止时间每 30 天一段往前移，最多 3 段。
     */
    public WebOrderNoAttempt tryWebOrderNo(Stored stored, String orderNoRaw) {
        long start = System.currentTimeMillis();
        String orderNo = orderNoRaw == null ? "" : orderNoRaw.trim();
        if (stored == null || !StringUtils.hasText(stored.clientId()) || !StringUtils.hasText(stored.clientSecret())) {
            return new WebOrderNoAttempt(emptyTrace(start, "企得宝凭证缺失"), 0, 0, false, true,
                    "订单号条件未发送：企得宝凭证缺失");
        }
        if (!StringUtils.hasText(orderNo)) {
            return new WebOrderNoAttempt(emptyTrace(start, "请提供订单号"), 0, 0, false, true, "未填写订单号");
        }
        String clientId = stored.clientId().trim();
        String secret = stored.clientSecret().trim();
        String partnerId = DEFAULT_PARTNER_ID;
        String gateway = "prod".equalsIgnoreCase(stored.gatewayEnv()) ? GATEWAY_PROD : GATEWAY_TEST;
        OrderPresence presence = confirmOrderPresence(gateway, clientId, secret, partnerId, orderNo);
        if (presence.error() != null) {
            return new WebOrderNoAttempt(emptyTrace(start, presence.error()), 0, 0, false, true, presence.error());
        }
        if (!presence.present()) {
            OnlineKfDebaoTraceVO miss = emptyTrace(start, null);
            return new WebOrderNoAttempt(miss, 0, 0, false, true, "状态接口未返回该订单，未再按订单号条件查列表");
        }
        LocalDateTime windowEnd = LocalDateTime.now();
        String summary = "";
        for (int window = 0; window < ORDER_NO_QUARTER_WINDOWS; window++) {
            if (Thread.currentThread().isInterrupted()) {
                return new WebOrderNoAttempt(emptyTrace(start, "订单号查询被中断"), 0, 0, false, true,
                        "订单号查询被中断");
            }
            LocalDateTime windowBegin = windowEnd.minusDays(30);
            String beginDate = windowBegin.format(GATEWAY_TIME);
            String endDate = windowEnd.format(GATEWAY_TIME);
            Map<String, Object> biz = orderNoWebFilterQuery(beginDate, endDate, orderNo);
            CallResult call = call(gateway, clientId, secret, partnerId, METHOD_ORDERS_LIST, biz);
            if (call.error() != null) {
                String message = "订单号条件查询失败：" + call.error();
                return new WebOrderNoAttempt(emptyTrace(start, message), 0, 0, false, true, message);
            }
            JsonNode root = call.json();
            if (root == null || !root.path("success").asBoolean(false)) {
                String msg = root == null ? "空响应"
                        : root.path("msg").asText(root.path("errorCode").asText("未知错误"));
                String message = "订单号条件被网关拒绝：" + msg;
                return new WebOrderNoAttempt(emptyTrace(start, message), 0, 0, false, true, message);
            }
            JsonNode list = orderListOf(root);
            List<JsonNode> matched = new ArrayList<>();
            int returned = 0;
            if (list.isArray()) {
                returned = list.size();
                for (JsonNode order : list) {
                    if (orderIdHit(order, orderNo, "")) {
                        matched.add(order);
                    }
                }
            }
            int total = root.path("data").has("total") ? root.path("data").path("total").asInt(returned) : returned;
            summary = "只按订单号查询 " + beginDate + " ~ " + endDate
                    + "，total=" + total + "，本页 " + returned + " 条，命中 " + matched.size() + " 条";
            if (!matched.isEmpty()) {
                OnlineKfDebaoTraceVO vo = new OnlineKfDebaoTraceVO();
                vo.setBeginDate(beginDate);
                vo.setEndDate(endDate);
                vo.setScannedOrders(returned);
                vo.setMatchedOrders(matched.size());
                fillWaybills(vo, matched, orderNo, false, gateway, clientId, secret, partnerId);
                vo.setElapsedMs(System.currentTimeMillis() - start);
                return new WebOrderNoAttempt(vo, total, returned, true, true, summary);
            }
            // 网关时间是开区间，下一段终点叠 1 秒，避免卡在整点上的订单两边都对不上
            windowEnd = windowBegin.plusSeconds(1);
        }
        return new WebOrderNoAttempt(emptyTrace(start, ORDER_BEYOND_QUARTER), 0, 0, false, true, summary);
    }

    /**
     * 只带订单号。起止时间是网关必填，一段最多 30 天，不传时间类型、店铺、状态等其他条件。
     * orderNoSelectType=0 表示按订单号。
     */
    public static Map<String, Object> orderNoWebFilterQuery(String beginDate, String endDate, String orderNo) {
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("pageIndex", 1);
        biz.put("pageSize", 20);
        biz.put("beginDate", beginDate);
        biz.put("endDate", endDate);
        String no = orderNo == null ? "" : orderNo.trim();
        biz.put("orderNo", no);
        biz.put("orderNoNew", no);
        biz.put("orderNoSelectType", 0);
        return biz;
    }

    public record WebOrderNoAttempt(OnlineKfDebaoTraceVO trace, int total, int returned, boolean hit,
                                    boolean stop, String summary) {
    }

    private OnlineKfDebaoTraceVO emptyTrace(long start, String error) {
        OnlineKfDebaoTraceVO vo = new OnlineKfDebaoTraceVO();
        vo.setError(error);
        vo.setElapsedMs(System.currentTimeMillis() - start);
        return vo;
    }

    private void fillWaybills(OnlineKfDebaoTraceVO vo, java.util.List<JsonNode> matched, String orderNo,
                              boolean onlyDelivered, String gateway, String clientId, String secret, String partnerId) {
        int traced = 0;
        for (JsonNode order : matched) {
            if (traced >= MAX_WAYBILLS) {
                break;
            }
            String[] waybill = waybillOf(order);
            String logisticsNo = waybill[0];
            String companyCode = waybill[1];
            if (!StringUtils.hasText(logisticsNo)) {
                if (!onlyDelivered) {
                    vo.getOrders().add(toOrderTrace(order, null, null));
                }
                continue;
            }
            traced++;
            Map<String, Object> biz = new LinkedHashMap<>();
            biz.put("logisticsNo", logisticsNo);
            biz.put("systemLogisticsCompanyCode", companyCode);
            CallResult call = call(gateway, clientId, secret, partnerId, METHOD_ROUTE_LIST, biz);
            OnlineKfDebaoTraceVO.OrderTrace trace = toOrderTrace(order, logisticsNo, companyCode);
            if (StringUtils.hasText(orderNo) && !StringUtils.hasText(trace.getOrderNo())) {
                trace.setOrderNo(orderNo);
            }
            if (!StringUtils.hasText(trace.getGoodsSummary())
                    && !StringUtils.hasText(trace.getSalesperson())
                    && !StringUtils.hasText(trace.getSenderName())
                    && !StringUtils.hasText(trace.getBuyerContact())) {
                log.info("debao order {} hit without sales/goods/sender/buyer, keys={}",
                        trace.getOrderNo(), topLevelKeys(order));
            }
            if (call.error() != null) {
                trace.setError("路由查询失败：" + call.error());
            } else {
                JsonNode root = call.json();
                if (root == null || !root.path("success").asBoolean(false)) {
                    trace.setError("路由查询被网关拒绝：" + root.path("msg").asText(root.path("errorCode").asText("未知错误")));
                } else {
                    JsonNode routes = root.path("data").path("data");
                    if (routes.isArray()) {
                        for (JsonNode node : routes) {
                            OnlineKfDebaoTraceVO.RouteNode route = new OnlineKfDebaoTraceVO.RouteNode();
                            route.setAcceptTime(node.path("acceptTime").asText(""));
                            route.setAcceptAddress(node.path("acceptAddress").asText(""));
                            route.setRemark(node.path("remark").asText(""));
                            route.setParcelType(node.path("parcelType").asText(""));
                            trace.getTraces().add(route);
                        }
                        trace.setParcelType(routes.isEmpty() ? "" : routes.get(0).path("parcelType").asText(""));
                        trace.setExceptionType(routes.isEmpty() ? "" : routes.get(0).path("exceptionType").asText(""));
                    }
                }
            }
            vo.getOrders().add(trace);
        }
        vo.setTracedWaybills(traced);
    }

    private record ScanOrders(java.util.List<JsonNode> matched, int scanned, String error, boolean filterIgnored) {
    }

    private record OrderPresence(boolean present, String error) {
    }

    /**
     * 查单第一步：用订单编号问 listOrderStatus。返回 data 里有该单号才算存在。
     * 单号最多 50 个，这里一次只传当前这一单。
     */
    private OrderPresence confirmOrderPresence(String gateway, String clientId, String secret, String partnerId,
                                               String orderNo) {
        CallResult call = call(gateway, clientId, secret, partnerId, METHOD_ORDER_STATUS, orderStatusQuery(orderNo));
        if (call.error() != null) {
            return new OrderPresence(false, "订单状态查询失败：" + call.error());
        }
        JsonNode root = call.json();
        if (root == null || !root.path("success").asBoolean(false)) {
            String msg = root == null ? "空响应"
                    : root.path("msg").asText(root.path("errorCode").asText("未知错误"));
            return new OrderPresence(false, "订单状态查询被网关拒绝：" + msg);
        }
        return new OrderPresence(orderStatusContains(root, orderNo), null);
    }

    /** listOrderStatus 请求体。orderNoList 必填，文档上限 50。 */
    public static Map<String, Object> orderStatusQuery(String orderNo) {
        Map<String, Object> biz = new LinkedHashMap<>();
        List<String> orderNoList = new ArrayList<>();
        if (StringUtils.hasText(orderNo)) {
            orderNoList.add(orderNo.trim());
        }
        biz.put("orderNoList", orderNoList);
        return biz;
    }

    /** 返回列表里的 orderNo 与查询单号一致（忽略大小写）才算这笔订单在。 */
    public static boolean orderStatusContains(JsonNode root, String orderNo) {
        if (root == null || !StringUtils.hasText(orderNo)) {
            return false;
        }
        String want = orderNo.trim();
        JsonNode list = root.path("data").path("data");
        if (!list.isArray()) {
            return false;
        }
        for (JsonNode node : list) {
            if (want.equalsIgnoreCase(node.path("orderNo").asText("").trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 状态接口已确认订单存在后，从今天起逐天往前查。
     * 一天先取第 1 页；超过 500 条时其余页并行拉回，聚合后再匹配。匹配到就停，不设回溯天数。
     */
    private ScanOrders scanByOrderNo(String gateway, String clientId, String secret, String partnerId,
                                     Long shopId, String mobile, String orderNo, String tradeNo) {
        int scanned = 0;
        LocalDateTime now = LocalDateTime.now();
        ExecutorService extraPages = Executors.newFixedThreadPool(4);
        try {
            for (int daysAgo = 0; ; daysAgo++) {
                if (Thread.currentThread().isInterrupted()) {
                    return new ScanOrders(java.util.List.of(), scanned, "订单查询失败：请求被中断", false);
                }
                String[] range = orderNoDayRange(now, daysAgo);
                ScanOrders one = fetchDayAndMatch(gateway, clientId, secret, partnerId,
                        range[0], range[1], shopId, mobile, orderNo, tradeNo, extraPages);
                if (one.error() != null) {
                    one = fetchDayAndMatch(gateway, clientId, secret, partnerId,
                            range[0], range[1], shopId, mobile, orderNo, tradeNo, extraPages);
                }
                if (one.error() != null) {
                    return new ScanOrders(java.util.List.of(), scanned, one.error(), false);
                }
                scanned += one.scanned();
                if (!one.matched().isEmpty()) {
                    return new ScanOrders(one.matched(), scanned, null, false);
                }
            }
        } finally {
            extraPages.shutdownNow();
        }
    }

    /**
     * 一天一个请求。第 1 页带回 total 后，超出 500 的页并行补齐，再在这一天的订单里匹配。
     */
    private ScanOrders fetchDayAndMatch(String gateway, String clientId, String secret, String partnerId,
                                        String beginDate, String endDate, Long shopId,
                                        String mobile, String orderNo, String tradeNo,
                                        ExecutorService extraPages) {
        OrderPage first = fetchOrderPage(gateway, clientId, secret, partnerId,
                beginDate, endDate, shopId, 1, ORDER_NO_DAY_PAGE_SIZE);
        if (first.error() != null) {
            return new ScanOrders(java.util.List.of(), 0, first.error(), false);
        }
        List<JsonNode> all = new ArrayList<>(first.orders());
        int pages = orderNoPageCount(first.total(), ORDER_NO_DAY_PAGE_SIZE);
        if (pages > 1) {
            List<Future<OrderPage>> rest = new ArrayList<>();
            for (int page = 2; page <= pages; page++) {
                int pageNo = page;
                rest.add(extraPages.submit(() -> fetchOrderPage(gateway, clientId, secret, partnerId,
                        beginDate, endDate, shopId, pageNo, ORDER_NO_DAY_PAGE_SIZE)));
            }
            for (Future<OrderPage> task : rest) {
                OrderPage more;
                try {
                    more = task.get(20, TimeUnit.SECONDS);
                } catch (TimeoutException ex) {
                    return new ScanOrders(java.util.List.of(), all.size(), "订单查询失败：当天翻页超时", false);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return new ScanOrders(java.util.List.of(), all.size(), "订单查询失败：请求被中断", false);
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    return new ScanOrders(java.util.List.of(), all.size(),
                            "订单查询失败：" + cause.getMessage(), false);
                }
                if (more.error() != null) {
                    return new ScanOrders(java.util.List.of(), all.size(), more.error(), false);
                }
                all.addAll(more.orders());
            }
        }
        List<JsonNode> matched = new ArrayList<>();
        for (JsonNode order : all) {
            if (orderMatches(order, mobile, orderNo, tradeNo)) {
                matched.add(order);
            }
        }
        return new ScanOrders(matched, all.size(), null, false);
    }

    /** 600 条、每页 500，就是 2 页。不足一页按 1 页算。 */
    public static int orderNoPageCount(int total, int pageSize) {
        int size = pageSize > 0 ? pageSize : ORDER_NO_DAY_PAGE_SIZE;
        if (total <= size) {
            return 1;
        }
        int pages = (total + size - 1) / size;
        return Math.min(Math.max(pages, 1), ORDER_NO_DAY_MAX_PAGES);
    }

    private record OrderPage(List<JsonNode> orders, int total, String error) {
    }

    private OrderPage fetchOrderPage(String gateway, String clientId, String secret, String partnerId,
                                     String beginDate, String endDate, Long shopId, int page, int pageSize) {
        Map<String, Object> biz = orderListQuery(page, beginDate, endDate, "0", shopId,
                "", "", false, pageSize);
        CallResult call = call(gateway, clientId, secret, partnerId, METHOD_ORDERS_LIST, biz);
        if (call.error() != null) {
            return new OrderPage(java.util.List.of(), 0, "订单查询失败：" + call.error());
        }
        JsonNode root = call.json();
        if (root == null || !root.path("success").asBoolean(false)) {
            String msg = root == null ? "空响应"
                    : root.path("msg").asText(root.path("errorCode").asText("未知错误"));
            return new OrderPage(java.util.List.of(), 0, "订单查询被网关拒绝：" + msg);
        }
        JsonNode list = orderListOf(root);
        List<JsonNode> orders = new ArrayList<>();
        if (list.isArray()) {
            list.forEach(orders::add);
        }
        int total = root.path("data").has("total") ? root.path("data").path("total").asInt(orders.size()) : orders.size();
        return new OrderPage(orders, total, null);
    }

    /** 第 0 天是今天 0 点到当前时刻，更早的每一天是当天 0 点到 23:59:59。 */
    public static String[] orderNoDayRange(LocalDateTime now, int daysAgo) {
        LocalDateTime clock = now == null ? LocalDateTime.now() : now;
        LocalDate day = clock.toLocalDate().minusDays(Math.max(0, daysAgo));
        LocalDateTime begin = day.atStartOfDay();
        LocalDateTime end = daysAgo <= 0 ? clock : day.atTime(23, 59, 59);
        return new String[]{begin.format(GATEWAY_TIME), end.format(GATEWAY_TIME)};
    }

    /** 按单号查某一天的第一页。单日超过 500 时由扫描循环继续翻页。不传订单编号。 */
    public static Map<String, Object> orderNoDayQuery(String beginDate, String endDate) {
        return orderListQuery(1, beginDate, endDate, "0", null, "", "", false, ORDER_NO_DAY_PAGE_SIZE);
    }

    /**
     * 订单列表查询体。orders.list 不支持按 orderNo 查询，请求里不放订单编号，也不放平台单号。
     */
    public static Map<String, Object> orderListQuery(int page, String beginDate, String endDate, String timeType,
                                                     Long shopId, String orderNo, String tradeNo,
                                                     boolean sendNoFilter) {
        return orderListQuery(page, beginDate, endDate, timeType, shopId, orderNo, tradeNo,
                sendNoFilter, ORDER_PAGE_SIZE);
    }

    public static Map<String, Object> orderListQuery(int page, String beginDate, String endDate, String timeType,
                                                     Long shopId, String orderNo, String tradeNo,
                                                     boolean sendNoFilter, int pageSize) {
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("pageIndex", page);
        biz.put("pageSize", pageSize > 0 ? pageSize : ORDER_PAGE_SIZE);
        biz.put("beginDate", beginDate);
        biz.put("endDate", endDate);
        biz.put("timeType", timeType);
        if (shopId != null) {
            biz.put("shopId", shopId);
        }
        if (sendNoFilter && StringUtils.hasText(tradeNo)) {
            biz.put("tradeNo", tradeNo.trim());
        }
        return biz;
    }

    private ScanOrders scanOrders(String gateway, String clientId, String secret, String partnerId,
                                  String beginDate, String endDate, String timeType, Long shopId,
                                  String mobile, String orderNo, String tradeNo, boolean sendNoFilter) {
        return scanOrders(gateway, clientId, secret, partnerId, beginDate, endDate, timeType, shopId,
                mobile, orderNo, tradeNo, sendNoFilter, MAX_ORDER_PAGES);
    }

    private ScanOrders scanOrders(String gateway, String clientId, String secret, String partnerId,
                                  String beginDate, String endDate, String timeType, Long shopId,
                                  String mobile, String orderNo, String tradeNo, boolean sendNoFilter,
                                  int maxPages) {
        return scanOrders(gateway, clientId, secret, partnerId, beginDate, endDate, timeType, shopId,
                mobile, orderNo, tradeNo, sendNoFilter, maxPages, ORDER_PAGE_SIZE);
    }

    private ScanOrders scanOrders(String gateway, String clientId, String secret, String partnerId,
                                  String beginDate, String endDate, String timeType, Long shopId,
                                  String mobile, String orderNo, String tradeNo, boolean sendNoFilter,
                                  int maxPages, int pageSize) {
        int scanned = 0;
        java.util.List<JsonNode> matched = new java.util.ArrayList<>();
        int pageCap = Math.max(1, maxPages);
        int size = pageSize > 0 ? pageSize : ORDER_PAGE_SIZE;
        for (int page = 1; page <= pageCap; page++) {
            Map<String, Object> biz = orderListQuery(page, beginDate, endDate, timeType, shopId,
                    orderNo, tradeNo, sendNoFilter, size);
            CallResult call = call(gateway, clientId, secret, partnerId, METHOD_ORDERS_LIST, biz);
            if (call.error() != null) {
                return new ScanOrders(matched, scanned, "订单查询失败：" + call.error(), false);
            }
            JsonNode root = call.json();
            if (root == null || !root.path("success").asBoolean(false)) {
                String msg = root == null ? "空响应"
                        : root.path("msg").asText(root.path("errorCode").asText("未知错误"));
                return new ScanOrders(matched, scanned, "订单查询被网关拒绝：" + msg, false);
            }
            JsonNode list = orderListOf(root);
            if (!list.isArray() || list.isEmpty()) {
                break;
            }
            for (JsonNode order : list) {
                scanned++;
                if (orderMatches(order, mobile, orderNo, tradeNo)) {
                    matched.add(order);
                }
            }
            if (!matched.isEmpty()) {
                break;
            }
            int total = root.path("data").has("total")
                    ? root.path("data").path("total").asInt(0) : -1;
            if (!orderPageHasMore(scanned, list.size(), size, total)) {
                break;
            }
        }
        return new ScanOrders(matched, scanned, null, false);
    }

    /**
     * 本页没凑满 pageSize 时，只要 total 还没读完就要继续翻。
     * total 缺失时，才把「本页条数小于 pageSize」当成最后一页。
     */
    public static boolean orderPageHasMore(int scanned, int pageRows, int pageSize, int total) {
        if (pageRows <= 0) {
            return false;
        }
        if (total > 0) {
            return scanned < total;
        }
        return pageRows >= pageSize;
    }

    /** 列表节点兼容 data.data / data.list / data 本身是数组。 */
    private static JsonNode orderListOf(JsonNode root) {
        JsonNode list = root.path("data").path("data");
        if (list.isArray()) {
            return list;
        }
        JsonNode alt = root.path("data").path("list");
        if (alt.isArray()) {
            return alt;
        }
        JsonNode data = root.path("data");
        return data.isArray() ? data : list;
    }

    /**
     * 物流轨迹用订单头上的运单号和系统物流公司编码，对应 foonsu.erp.routeRecord.list。
     * 没有运单号就不查轨迹。
     */
    static String[] waybillOf(JsonNode order) {
        JsonNode head = unwrapOrder(order);
        String no = firstOrderText(head, "logisticsNo", "waybillNo", "expressNo", "mailNo");
        String code = firstOrderText(head, "systemLogisticsCompanyCode", "logisticsCompanyCode", "cpCode");
        return new String[]{no, code};
    }

    private static String topLevelKeys(JsonNode order) {
        if (order == null || !order.isObject()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        var fields = order.fields();
        while (fields.hasNext()) {
            if (!sb.isEmpty()) {
                sb.append(',');
            }
            sb.append(fields.next().getKey());
        }
        return sb.toString();
    }

    public static boolean orderMatches(JsonNode order, String mobile, String orderNo, String tradeNo) {
        boolean byNo = StringUtils.hasText(orderNo) || StringUtils.hasText(tradeNo);
        // 已经给了单号时只认这一单，不用手机号把同一收件人的其他订单带出来
        if (byNo) {
            return orderIdHit(order, orderNo, tradeNo);
        }
        if (StringUtils.hasText(mobile)) {
            return phoneMatches(mobile,
                    order.path("receiverMobile").asText(""), order.path("receiverPhone").asText(""));
        }
        return false;
    }

    /**
     * 订单编号只和列表项的 orderNo 全匹配。有订单编号时不再用交易号、平台单号凑命中。
     */
    public static boolean orderIdHit(JsonNode order, String orderNo, String tradeNo) {
        if (order == null || !order.isObject()) {
            return false;
        }
        if (StringUtils.hasText(orderNo)) {
            JsonNode head = unwrapOrder(order);
            return exactIgnoreCase(head.path("orderNo").asText(""), orderNo);
        }
        if (StringUtils.hasText(tradeNo)) {
            return exact(order.path("tradeNo").asText(""), tradeNo);
        }
        return false;
    }

    private static boolean exact(String value, String want) {
        return StringUtils.hasText(value) && StringUtils.hasText(want) && value.trim().equals(want.trim());
    }

    private static boolean exactIgnoreCase(String value, String want) {
        return StringUtils.hasText(value) && StringUtils.hasText(want) && value.trim().equalsIgnoreCase(want.trim());
    }

    /**
     * 订单上传（仅自建商城店铺）。成功后仍需店铺自动下单或 ERP 审核页拉单。
     */
    public OrderSaveResult saveOrder(Stored stored, Map<String, Object> orderBody) {
        if (stored == null || !StringUtils.hasText(stored.clientId()) || !StringUtils.hasText(stored.clientSecret())) {
            throw new IllegalArgumentException("企得宝凭证缺失");
        }
        if (orderBody == null || orderBody.isEmpty()) {
            throw new IllegalArgumentException("订单参数为空");
        }
        String gateway = "prod".equalsIgnoreCase(stored.gatewayEnv()) ? GATEWAY_PROD : GATEWAY_TEST;
        CallResult call = call(gateway, stored.clientId().trim(), stored.clientSecret().trim(),
                DEFAULT_PARTNER_ID, METHOD_ORDERS_SAVE, orderBody);
        if (call.error() != null) {
            return OrderSaveResult.fail(call.error(), call.body());
        }
        JsonNode root = call.json();
        if (root == null) {
            return OrderSaveResult.fail("空响应", call.body());
        }
        boolean ok;
        if (root.has("success")) {
            ok = root.path("success").asBoolean(false);
        } else {
            ok = call.httpStatus() >= 200 && call.httpStatus() < 300 && !root.has("errorCode");
        }
        String msg = root.path("msg").asText(root.path("message").asText(""));
        if (ok && StringUtils.hasText(msg) && (msg.contains("已存在") || msg.contains("重复"))) {
            ok = false;
        }
        if (!ok) {
            if (!StringUtils.hasText(msg)) {
                msg = root.path("errorCode").asText("网关拒绝");
            }
            return OrderSaveResult.fail(msg, call.body());
        }
        String tradeNo = orderBody.get("tradeNo") == null ? "" : String.valueOf(orderBody.get("tradeNo"));
        String orderNo = root.path("data").path("orderNo").asText(
                root.path("orderNo").asText(""));
        return OrderSaveResult.ok(tradeNo, orderNo, msg, call.body());
    }

    public record OrderSaveResult(boolean success, String tradeNo, String orderNo, String message, String raw) {
        static OrderSaveResult ok(String tradeNo, String orderNo, String message, String raw) {
            return new OrderSaveResult(true, tradeNo, orderNo, message, raw);
        }

        static OrderSaveResult fail(String message, String raw) {
            return new OrderSaveResult(false, "", "", message, raw);
        }
    }

    /**
     * 店铺查询 {@code foonsu.erp.shop.shopInfo}。不传 shopId 时分页返回店铺列表。
     */
    public List<ShopInfo> listShops(Stored stored) {
        if (stored == null || !StringUtils.hasText(stored.clientId()) || !StringUtils.hasText(stored.clientSecret())) {
            throw new IllegalArgumentException("企得宝凭证缺失");
        }
        String gateway = "prod".equalsIgnoreCase(stored.gatewayEnv()) ? GATEWAY_PROD : GATEWAY_TEST;
        String clientId = stored.clientId().trim();
        String secret = stored.clientSecret().trim();
        List<ShopInfo> all = new ArrayList<>();
        for (int page = 1; page <= 20; page++) {
            Map<String, Object> biz = new LinkedHashMap<>();
            biz.put("pageIndex", page);
            biz.put("pageSize", 50);
            CallResult call = call(gateway, clientId, secret, DEFAULT_PARTNER_ID, METHOD_SHOP_INFO, biz);
            if (call.error() != null) {
                throw new IllegalStateException("店铺查询失败：" + call.error());
            }
            JsonNode root = call.json();
            if (root == null || !root.path("success").asBoolean(false)) {
                String msg = root == null ? "空响应"
                        : root.path("msg").asText(root.path("errorCode").asText("未知错误"));
                throw new IllegalStateException("店铺查询被网关拒绝：" + msg);
            }
            JsonNode list = root.path("data").path("data");
            if (!list.isArray() || list.isEmpty()) {
                break;
            }
            for (JsonNode node : list) {
                long id = node.path("shopId").asLong(0);
                if (id <= 0) {
                    continue;
                }
                all.add(new ShopInfo(id, node.path("shopName").asText(""), node.path("status").asText(""),
                        node.path("shopPlatformCode").asText("")));
            }
            int total = root.path("data").path("total").asInt(all.size());
            if (all.size() >= total || list.size() < 50) {
                break;
            }
        }
        return all;
    }

    public record ShopInfo(long shopId, String shopName, String status, String shopPlatformCode) {
        public boolean enabled() {
            return !StringUtils.hasText(status) || "1".equals(status.trim());
        }
    }

    /**
     * 分页拉取启用中的系统商品（含编码、名称、规格、标准售价）。
     * 接口不支持按自由品名搜索，调用方需本地做品名匹配。
     */
    public List<SysGoods> listEnabledSysGoods(Stored stored) {
        if (stored == null || !StringUtils.hasText(stored.clientId()) || !StringUtils.hasText(stored.clientSecret())) {
            throw new IllegalArgumentException("企得宝凭证缺失");
        }
        String gateway = "prod".equalsIgnoreCase(stored.gatewayEnv()) ? GATEWAY_PROD : GATEWAY_TEST;
        String clientId = stored.clientId().trim();
        String secret = stored.clientSecret().trim();
        List<SysGoods> all = new ArrayList<>();
        for (int page = 1; page <= MAX_SYS_GOODS_PAGES; page++) {
            Map<String, Object> biz = new LinkedHashMap<>();
            biz.put("pageIndex", page);
            biz.put("pageSize", SYS_GOODS_PAGE_SIZE);
            biz.put("status", 1);
            CallResult call = call(gateway, clientId, secret, DEFAULT_PARTNER_ID, METHOD_SYS_GOODS_LIST, biz);
            if (call.error() != null) {
                throw new IllegalStateException("系统商品查询失败：" + call.error());
            }
            JsonNode root = call.json();
            if (root == null || !root.path("success").asBoolean(false)) {
                String msg = root == null ? "空响应"
                        : root.path("msg").asText(root.path("errorCode").asText("未知错误"));
                throw new IllegalStateException("系统商品查询被网关拒绝：" + msg);
            }
            JsonNode list = root.path("data").path("data");
            if (!list.isArray() || list.isEmpty()) {
                break;
            }
            for (JsonNode node : list) {
                all.add(SysGoods.from(node));
            }
            int total = root.path("data").path("total").asInt(all.size());
            if (all.size() >= total || list.size() < SYS_GOODS_PAGE_SIZE) {
                break;
            }
        }
        return all;
    }

    /** 系统商品摘要（导单匹配用）。 */
    public record SysGoods(
            Long goodsId,
            String goodsCode,
            String goodsName,
            String shortGoodsName,
            String specs,
            java.math.BigDecimal salePrice
    ) {
        static SysGoods from(JsonNode node) {
            java.math.BigDecimal price = null;
            if (node.has("salePrice") && !node.path("salePrice").isNull()) {
                try {
                    price = new java.math.BigDecimal(node.path("salePrice").asText());
                } catch (Exception ignored) {
                    price = null;
                }
            }
            return new SysGoods(
                    node.path("goodsId").isMissingNode() || node.path("goodsId").isNull()
                            ? null : node.path("goodsId").asLong(),
                    node.path("goodsCode").asText(""),
                    node.path("goodsName").asText(""),
                    node.path("shortGoodsName").asText(""),
                    node.path("specs").asText(""),
                    price);
        }
    }

    /**
     * orders.list 订单头到助手展示项：
     * 订单号 orderNo；发货人 sendName；下单人 buyerNick；下单时间 sourceCreateDate / createDate；
     * 店铺 shopName；产品 ordersGoodsList.platformGoodsName + quantity；商品数量 goodsNum 或数量合计；
     * 订单类别 orderKind；第三方让利 platformAgioAmount；订单重量 goodsWeight；
     * 卖家备注 sellerMessage；买家留言 buyerMessage；运单号 logisticsNo；系统备注 remark。
     * 销售、客服跟进人、包裹重量、平台备注、订单来源名称这几项，这份列表里没有对应字段。
     */
    static OnlineKfDebaoTraceVO.OrderTrace toOrderTrace(JsonNode order, String logisticsNo, String companyCode) {
        order = unwrapOrder(order);
        OnlineKfDebaoTraceVO.OrderTrace trace = new OnlineKfDebaoTraceVO.OrderTrace();
        trace.setOrderNo(order.path("orderNo").asText(""));
        trace.setTradeNo(order.path("tradeNo").asText(""));
        trace.setOrderStatus(order.path("orderStatus").asText(""));
        trace.setDeliveryDate(order.path("deliveryDate").asText(""));
        trace.setReceiverName(order.path("receiverName").asText(""));
        trace.setReceiverMobile(order.path("receiverMobile").asText(
                order.path("receiverPhone").asText("")));
        String region = String.join(" ",
                order.path("receiverProvince").asText(""),
                order.path("receiverCity").asText(""),
                order.path("receiverDistrict").asText("")).trim();
        trace.setReceiverRegion(region);
        trace.setReceiverAddress(order.path("receiverAddress").asText(""));
        trace.setShopName(order.path("shopName").asText(
                order.path("shopNick").asText("")));
        trace.setSellerMessage(order.path("sellerMessage").asText(
                order.path("sellerMemo").asText("")));
        String remark = trace.getSellerMessage();
        trace.setSalesperson(firstOrderText(order, "salesManName", "salesmanName", "salesMan", "salesName",
                "employeeName", "belongSalesman", "sellerName"));
        if (!StringUtils.hasText(trace.getSalesperson())) {
            trace.setSalesperson(labeled(remark, "营业员", "销售"));
        }
        trace.setSenderName(firstOrderText(order, "sendName", "senderName"));
        if (!StringUtils.hasText(trace.getSenderName())) {
            trace.setSenderName(labeled(remark, "发货人", "发件人"));
        }
        // 线上订单里的买家昵称就是下单人
        String buyerNick = firstOrderText(order, "buyerNick", "buyerNickname");
        trace.setBuyerName(buyerNick);
        if (!StringUtils.hasText(trace.getBuyerName())) {
            trace.setBuyerName(firstOrderText(order, "vipName", "buyerName", "memberName"));
        }
        if (!StringUtils.hasText(trace.getBuyerName())) {
            trace.setBuyerName(labeled(remark, "下单人"));
        }
        trace.setBuyerContact(firstOrderText(order, "vipMobile", "buyerMobile", "buyerPhone",
                "memberMobile", "memberPhone", "ordererMobile", "vipPhone"));
        if (!StringUtils.hasText(trace.getBuyerContact()) && looksLikeMobile(buyerNick)) {
            trace.setBuyerContact(buyerNick);
        }
        if (!StringUtils.hasText(trace.getBuyerContact())) {
            trace.setBuyerContact(labeled(remark, "下单人联系方式", "下单人电话", "下单手机"));
        }
        if (!StringUtils.hasText(trace.getBuyerContact())) {
            String vipNo = firstOrderText(order, "vipNo", "memberNo");
            if (looksLikeMobile(vipNo)) {
                trace.setBuyerContact(vipNo);
            }
        }
        // 多数订单没有单独的下单人，发件人就是下单人
        if (!StringUtils.hasText(trace.getBuyerName())) {
            trace.setBuyerName(trace.getSenderName());
        }
        if (!StringUtils.hasText(trace.getBuyerContact())) {
            trace.setBuyerContact(firstOrderText(order, "sendMobile", "sendPhone", "senderMobile", "senderPhone"));
        }
        trace.setFollowerName(firstOrderText(order, "serviceStaffName", "followStaffName", "followName",
                "customerServiceName", "csName", "afterSaleName", "serviceName"));
        if (!StringUtils.hasText(trace.getFollowerName())) {
            trace.setFollowerName(labeled(remark, "客服跟进人", "跟进人", "跟单客服", "客服"));
        }
        trace.setOrderTime(firstOrderText(order, "sourceCreateDate", "createDate", "orderTime", "sourceCreateTime",
                "orderDate"));
        trace.setGoodsSummary(extractGoodsSummary(order));
        trace.setGoodsCount(goodsCountOf(order));
        trace.setOrderCategory(orderCategoryOf(order));
        trace.setThirdDiscountAmount(firstOrderText(order, "platformAgioAmount", "thirdDiscountAmount",
                "thirdPartyDiscountAmount", "platformDiscountAmount"));
        trace.setOrderWeight(firstOrderText(order, "goodsWeight", "orderWeight", "weight"));
        trace.setOrderSource(firstOrderText(order, "orderSourceName", "sourceName", "orderFromName",
                "tradeSource", "orderSource", "orderFrom", "platformName"));
        trace.setPackageWeight(firstOrderText(order, "packageWeight", "parcelWeight", "packWeight",
                "logisticsWeight"));
        trace.setBuyerMessage(firstOrderText(order, "buyerMessage", "buyerMemo", "buyerRemark", "leaveMessage"));
        trace.setPlatformRemark(firstOrderText(order, "platformRemark", "platformMemo", "platformMessage"));
        trace.setSystemRemark(firstOrderText(order, "remark", "systemRemark", "systemMemo", "sysRemark", "systemMessage"));
        if (!StringUtils.hasText(trace.getShopName())) {
            trace.setShopName(firstOrderText(order, "shopName", "shopNick"));
        }
        if (!StringUtils.hasText(trace.getSellerMessage())) {
            trace.setSellerMessage(firstOrderText(order, "sellerMessage", "sellerMemo", "sellerRemark"));
        }
        trace.setWarehouseName(order.path("warehouseName").asText(""));
        trace.setLogisticsNo(StringUtils.hasText(logisticsNo) ? logisticsNo : order.path("logisticsNo").asText(""));
        trace.setSystemLogisticsCompanyCode(StringUtils.hasText(companyCode)
                ? companyCode : order.path("systemLogisticsCompanyCode").asText(""));
        return trace;
    }

    private static boolean looksLikeMobile(String value) {
        return value != null && value.trim().matches("1\\d{10}");
    }

    /** 顶层字段，以及对象字段里的 name / mobile。大小写不敏感，避免漏掉企得宝实际键名。 */
    private static String firstOrderText(JsonNode order, String... keys) {
        if (order == null || keys == null) {
            return "";
        }
        for (String key : keys) {
            String value = textish(findField(order, key));
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return "";
    }

    private static JsonNode findField(JsonNode node, String key) {
        if (node == null || !node.isObject() || !StringUtils.hasText(key)) {
            return null;
        }
        JsonNode direct = node.get(key);
        if (direct != null && !direct.isNull()) {
            return direct;
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** 列表有时把订单头包在 order / orderInfo 里。商品行上的同名字段不能当成订单头。 */
    private static JsonNode unwrapOrder(JsonNode order) {
        if (order == null || !order.isObject()) {
            return order;
        }
        if (order.has("orderNo") || order.has("ordersGoods") || order.has("receiverName")
                || order.has("buyerNick") || order.has("shopName")) {
            return order;
        }
        for (String wrap : new String[]{"order", "orderInfo"}) {
            JsonNode child = order.get(wrap);
            if (child != null && child.isObject()) {
                return child;
            }
        }
        return order;
    }

    private static String directText(JsonNode order, String... keys) {
        if (order == null || keys == null) {
            return "";
        }
        for (String key : keys) {
            String value = textish(order.get(key));
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return "";
    }

    private static String textish(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "";
        }
        if (node.isValueNode()) {
            String value = node.asText("").trim();
            return "null".equalsIgnoreCase(value) ? "" : value;
        }
        if (node.isObject()) {
            for (String key : new String[]{"name", "userName", "realName", "staffName", "nick", "mobile", "phone"}) {
                String value = textish(node.get(key));
                if (StringUtils.hasText(value)) {
                    return value;
                }
            }
        }
        return "";
    }

    private static String labeled(String message, String... labels) {
        if (!StringUtils.hasText(message) || labels == null) {
            return "";
        }
        for (String label : labels) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile(label + "\\s*[:：]\\s*([^；;，,\\n]+)")
                    .matcher(message);
            if (m.find()) {
                return m.group(1).trim();
            }
        }
        return "";
    }

    private static JsonNode firstArray(JsonNode order, String... keys) {
        if (order == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode node = findField(order, key);
            if (node != null && node.isArray() && !node.isEmpty()) {
                return node;
            }
            if (node != null && node.isTextual() && node.asText("").trim().startsWith("[")) {
                try {
                    JsonNode parsed = new com.fasterxml.jackson.databind.ObjectMapper().readTree(node.asText());
                    if (parsed.isArray() && !parsed.isEmpty()) {
                        return parsed;
                    }
                } catch (Exception ignored) {
                    // 不是 JSON 数组
                }
            }
        }
        return null;
    }

    /**
     * 产品及数量只认订单商品：平台商品名称 + 数量。
     * orders.list 的商品行在 ordersGoodsList；旧数据也可能是 ordersGoods 数组或单个对象。
     */
    private static String extractGoodsSummary(JsonNode order) {
        StringBuilder sb = new StringBuilder();
        appendGoods(sb, firstGoodsNode(order));
        return sb.toString();
    }

    private static String goodsCountOf(JsonNode order) {
        String direct = directText(order, "goodsCount", "goodsNum", "orderGoodsNum", "totalQuantity");
        if (StringUtils.hasText(direct)) {
            return piece(direct);
        }
        java.math.BigDecimal sum = java.math.BigDecimal.ZERO;
        boolean any = false;
        JsonNode goods = firstGoodsNode(order);
        if (goods != null && goods.isArray()) {
            for (JsonNode item : goods) {
                String qty = item == null ? "" : directText(item, "quantity", "goodsQuantity", "num");
                if (!StringUtils.hasText(qty)) {
                    continue;
                }
                try {
                    sum = sum.add(new java.math.BigDecimal(qty.trim()));
                    any = true;
                } catch (Exception ignored) {
                    any = true;
                }
            }
        } else if (goods != null && goods.isObject()) {
            String qty = directText(goods, "quantity", "goodsQuantity", "num");
            if (StringUtils.hasText(qty)) {
                return piece(qty);
            }
        }
        if (!any) {
            return "";
        }
        return piece(sum.stripTrailingZeros().toPlainString());
    }

    private static String piece(String qty) {
        if (!StringUtils.hasText(qty)) {
            return "";
        }
        String value = qty.trim();
        if (value.endsWith(".0")) {
            value = value.substring(0, value.length() - 2);
        }
        return value.endsWith("件") ? value : value + "件";
    }

    private static String orderCategoryOf(JsonNode order) {
        String named = firstOrderText(order, "orderKind", "orderTypeName", "orderCategoryName", "orderKindName",
                "orderCategory");
        if (StringUtils.hasText(named) && !named.matches("\\d+")) {
            return named;
        }
        String code = firstOrderText(order, "orderTypeCode", "orderType");
        if (!StringUtils.hasText(code)) {
            code = named;
        }
        return switch (code == null ? "" : code.trim()) {
            case "1" -> "代收货款";
            case "2" -> "在线交易";
            case "3" -> "线下交易";
            default -> StringUtils.hasText(named) ? named : "";
        };
    }

    private static JsonNode firstGoodsNode(JsonNode order) {
        if (order == null || !order.isObject()) {
            return null;
        }
        for (String key : new String[]{"ordersGoodsList", "ordersGoods", "orderGoods", "orderGoodsList"}) {
            JsonNode node = order.get(key);
            if (node != null && !node.isNull() && !node.isMissingNode()) {
                return node;
            }
        }
        return null;
    }

    private static void appendGoods(StringBuilder sb, JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return;
        }
        if (node.isTextual()) {
            String raw = node.asText("").trim();
            if (raw.startsWith("[") || raw.startsWith("{")) {
                try {
                    appendGoods(sb, new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw));
                } catch (Exception ignored) {
                    // 不是商品 JSON
                }
            }
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                appendGoods(sb, item);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        String name = directText(node, "platformGoodsName");
        if (!StringUtils.hasText(name)) {
            name = directText(node, "goodsName", "goodsTitle");
        }
        if (StringUtils.hasText(name)) {
            String qty = directText(node, "quantity", "goodsQuantity", "num");
            if (!StringUtils.hasText(qty)) {
                qty = "1";
            }
            if (qty.endsWith(".0")) {
                qty = qty.substring(0, qty.length() - 2);
            }
            if (!sb.isEmpty()) {
                sb.append('；');
            }
            sb.append(name).append(' ').append(qty.endsWith("件") ? qty : qty + "件");
        }
    }

    /**
     * 手机号匹配：查询值是纯数字；网关侧手机号可能是脱敏值（138****1234），
     * 把响应里的非数字字符当通配符逐位比对（长度不同直接不匹配）。
     */
    static boolean phoneMatches(String mobile, String... receivers) {
        for (String receiver : receivers) {
            if (!StringUtils.hasText(receiver)) {
                continue;
            }
            String value = receiver.trim();
            if (value.length() != mobile.length()) {
                continue;
            }
            boolean matched = true;
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (Character.isDigit(c) && c != mobile.charAt(i)) {
                    matched = false;
                    break;
                }
                // 非数字（*、-、空格等）视为通配
            }
            if (matched) {
                return true;
            }
        }
        return false;
    }

    /** 组装公共参数、签名并 POST 业务参数，返回原始结果。 */
    private CallResult call(String gateway, String clientId, String secret, String partnerId,
                            String method, Map<String, Object> bizParams) {
        // 公共参数按字母序排列（TreeMap 天然有序），与签名用的顺序保持一致
        Map<String, String> common = new TreeMap<>();
        common.put("client_id", clientId);
        common.put("format", "json");
        common.put("method", method);
        common.put("partner_id", partnerId);
        common.put("timestamp", String.valueOf(Instant.now().getEpochSecond()));
        common.put("v", "1.0");

        String sign = sign(common, secret);
        StringBuilder url = new StringBuilder(gateway).append('?');
        for (Map.Entry<String, String> entry : common.entrySet()) {
            url.append(entry.getKey()).append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                    .append('&');
        }
        url.append("sign=").append(sign);

        String body;
        try {
            body = objectMapper.writeValueAsString(bizParams == null ? Map.of() : bizParams);
        } catch (Exception e) {
            return new CallResult(0, "", null, sign, url.toString(), "", 0, "业务参数序列化失败：" + e.getMessage());
        }

        long start = System.currentTimeMillis();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url.toString()))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            long elapsed = System.currentTimeMillis() - start;
            JsonNode json;
            try {
                json = objectMapper.readTree(response.body());
            } catch (Exception e) {
                json = null;
            }
            return new CallResult(response.statusCode(), response.body(), json, sign, url.toString(), body, elapsed, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CallResult(0, "", null, sign, url.toString(), body,
                    System.currentTimeMillis() - start, "请求被中断");
        } catch (Exception e) {
            return new CallResult(0, "", null, sign, url.toString(), body,
                    System.currentTimeMillis() - start, "无法连接网关：" + e.getMessage());
        }
    }

    /**
     * POP MD5 签名：secret + 按字母序拼接的(参数名+参数值) + secret，MD5 小写 32 位。
     */
    public static String sign(Map<String, String> sortedCommonParams, String clientSecret) {
        StringBuilder plain = new StringBuilder(clientSecret);
        for (Map.Entry<String, String> entry : sortedCommonParams.entrySet()) {
            plain.append(entry.getKey()).append(entry.getValue());
        }
        plain.append(clientSecret);
        return md5Hex(plain.toString());
    }

    private static String md5Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 摘要不可用", e);
        }
    }
}
