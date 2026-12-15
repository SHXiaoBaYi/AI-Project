package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderGroupFileDownloadTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void signatureHeaderArrayIsNotDropped() throws Exception {
        var headers = OrderGroupFilePullService.signatureHeaders(objectMapper.readTree("""
                {"Authorization":["OSS signed"],"x-oss-date":"Tue, 15 Dec 2026 00:00:00 GMT","Host":["nope"]}
                """));
        assertEquals("OSS signed", headers.get("Authorization"));
        assertEquals("Tue, 15 Dec 2026 00:00:00 GMT", headers.get("x-oss-date"));
        assertFalse(headers.containsKey("Host"));
    }

    @Test
    void errorPageIsRejectedAndZipIsKept() {
        byte[] xml = "<?xml version=\"1.0\"?><Error><Code>AccessDenied</Code></Error>".getBytes(StandardCharsets.UTF_8);
        assertTrue(OrderGroupFilePullService.looksLikeErrorPage(xml));
        assertFalse(OrderGroupFilePullService.acceptableDownload("发货单.xlsx", 80, xml));
        byte[] zip = new byte[]{'P', 'K', 3, 4, 0, 0, 0, 0, 0, 0, 0, 0};
        assertTrue(OrderGroupFilePullService.acceptableDownload("发货单.xlsx", zip.length, zip));
        assertFalse(OrderGroupFilePullService.acceptableDownload("发货单.xlsx", 80_000, zip));
    }

    @Test
    void gzipBodyIsUnpacked() throws Exception {
        byte[] raw = new byte[]{'P', 'K', 3, 4, 9, 9, 9, 9, 9, 9};
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(buf)) {
            gzip.write(raw);
        }
        byte[] got = OrderGroupFilePullService.ungzipIfNeeded(buf.toByteArray());
        assertEquals('P', got[0]);
        assertEquals('K', got[1]);
    }

    @Test
    void protocolRelativeDownloadUrlBecomesHttps() {
        assertEquals("https://oss.example.com/a.xlsx",
                OrderGroupFilePullService.absoluteHttpUrl("//oss.example.com/a.xlsx"));
        assertEquals("https://oss.example.com/a.xlsx",
                OrderGroupFilePullService.absoluteHttpUrl("oss.example.com/a.xlsx"));
        assertEquals("https://oss.example.com/a.xlsx",
                OrderGroupFilePullService.absoluteHttpUrl("https://oss.example.com/a.xlsx"));
        assertEquals("https://bucket.oss-cn-zhangjiakou.aliyuncs.com/a.xlsx",
                OrderGroupFilePullService.absoluteHttpUrl(
                        "//bucket.oss-cn-zhangjiakou-internal.aliyuncs.com/a.xlsx"));
        assertEquals("https://bucket.oss-cn-hangzhou.aliyuncs.com/a.xlsx",
                OrderGroupFilePullService.absoluteHttpUrl(
                        "https://bucket.oss-cn-hangzhou-internal.aliyuncs.com/a.xlsx"));
    }

    @Test
    void redirectStillSendsAuthorization() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/jump", exchange -> {
            if (!"OSS test".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                byte[] err = "<?xml noauth".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(403, err.length);
                exchange.getResponseBody().write(err);
                exchange.close();
                return;
            }
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/file");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/file", exchange -> {
            byte[] body = "OSS test".equals(exchange.getRequestHeaders().getFirst("Authorization"))
                    ? new byte[]{'P', 'K', 3, 4, 0, 0, 0, 0, 0, 0}
                    : "<?xml denied".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            OrderGroupFilePullService.SignedFetch fetched = OrderGroupFilePullService.fetchSigned(
                    "http://127.0.0.1:" + port + "/jump", Map.of("Authorization", "OSS test"));
            assertEquals(200, fetched.status());
            assertEquals('P', fetched.body()[0]);
            assertEquals('K', fetched.body()[1]);
        } finally {
            server.stop(0);
        }
    }
}
