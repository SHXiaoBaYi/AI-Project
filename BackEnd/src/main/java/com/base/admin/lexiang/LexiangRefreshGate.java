package com.base.admin.lexiang;

import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * 换票与修改凭证共用一把锁，避免换票写回覆盖刚清空的 token。
 */
@Component
public class LexiangRefreshGate {

    private final Object lock = new Object();

    public void run(Runnable action) {
        synchronized (lock) {
            action.run();
        }
    }

    public <T> T call(Supplier<T> action) {
        synchronized (lock) {
            return action.get();
        }
    }
}
