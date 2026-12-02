package com.base.admin.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LexiangKbServiceHtmlTest {

    @Test
    void stripsPageHtmlToReadableText() {
        String html = """
                <div class="page">
                <p class="p">退货需凭小票</p>
                <p class="p">云闪付&amp;现金均可</p>
                </div>
                """;
        assertEquals("退货需凭小票\n\n云闪付&现金均可", LexiangKbService.htmlToText(html));
    }
}
