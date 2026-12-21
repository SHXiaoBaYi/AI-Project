package com.base.admin.robot.order;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderDwsAuthWatchTest {

    @Test
    void loginFailureAndStatusAskAreRecognized() {
        OrderDwsAuthService.Status failed = OrderDwsAuthService.parse("""
                {"success":true,"authenticated":false,"reason":"token_refresh_failed"}
                """);
        assertFalse(failed.authenticated());
        assertEquals("登录已失效，需要重新授权", failed.reason());

        OrderDwsAuthService.Status ok = OrderDwsAuthService.parse("{\"authenticated\":true}");
        assertTrue(ok.authenticated());

        assertTrue(OrderDwsAuthService.asksStatus("登录状态"));
        assertTrue(OrderDwsAuthService.asksStatus("生产机登录失效了吗"));
        assertTrue(OrderDwsAuthService.asksStatus("订阅状态"));
        assertFalse(OrderDwsAuthService.asksStatus("沙番下单群今天的订单"));
    }

    @Test
    void chatSearchPicksTheExactOrderGroup() {
        String raw = """
                {"items":[
                  {"title":"玛挪亚下单群","openConversationId":"cid-manuo"},
                  {"title":"沙番下单群","openConversationId":"cid-shafan"}
                ]}
                """;
        assertEquals("cid-manuo", OrderGroupProfileSync.pickConversationId(raw, "玛挪亚下单群"));
        assertEquals("cid-shafan", OrderGroupProfileSync.pickConversationId(raw, "沙番下单群"));
        assertEquals("", OrderGroupProfileSync.pickConversationId(raw, "不存在的群"));
        assertEquals(3, OrderKnownGroups.TITLES.size());
        assertTrue(OrderKnownGroups.TITLES.contains("企得宝机器人导单测试-下单"));
    }

    @Test
    void deviceLoginKeepsPhoneUrlAndCode() {
        OrderDwsDeviceLogin.Prompt prompt = OrderDwsDeviceLogin.parse("""
                请打开 https://login.dingtalk.com/oauth2/device/verify.htm?user_code=DCPR-SFGB
                user_code: DCPR-SFGB
                access_token=should-not-be-kept
                """);
        assertEquals("DCPR-SFGB", prompt.code());
        assertTrue(prompt.url().contains("login.dingtalk.com"));
        assertTrue(prompt.url().contains("user_code=DCPR-SFGB"));
    }
}
