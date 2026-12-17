package com.base.admin.robot.order;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 同一群里还有订单正在识别、解析时，报单、审单、下载 ERP 先等这批做完。
 */
@Slf4j
@Component
public class OrderCollectGate {

    /** 高图会分段看多遍，预留到整批识别结束。 */
    private static final long WAIT_MS = 360_000L;

    private final ConcurrentHashMap<String, Integer> inflight = new ConcurrentHashMap<>();

    public void begin(String conversationId) {
        String cid = key(conversationId);
        if (cid.isEmpty()) {
            return;
        }
        synchronized (inflight) {
            inflight.merge(cid, 1, Integer::sum);
        }
    }

    public void end(String conversationId) {
        String cid = key(conversationId);
        if (cid.isEmpty()) {
            return;
        }
        synchronized (inflight) {
            inflight.computeIfPresent(cid, (k, v) -> v <= 1 ? null : v - 1);
            inflight.notifyAll();
        }
    }

    public void await(String conversationId) {
        String cid = key(conversationId);
        if (cid.isEmpty()) {
            return;
        }
        long deadline = System.currentTimeMillis() + WAIT_MS;
        synchronized (inflight) {
            while (true) {
                Integer n = inflight.get(cid);
                if (n == null || n <= 0) {
                    return;
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    log.warn("order collect still running cid={} inflight={}", cid, n);
                    return;
                }
                try {
                    inflight.wait(Math.min(left, 1000L));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    public void awaitAll(Collection<String> conversationIds) {
        if (conversationIds == null) {
            return;
        }
        for (String cid : conversationIds) {
            await(cid);
        }
    }

    private static String key(String conversationId) {
        return StringUtils.hasText(conversationId) ? conversationId.trim() : "";
    }
}
