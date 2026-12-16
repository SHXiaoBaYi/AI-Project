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
    void wrappedSpreadsheetIsUnwrappedToZip() throws Exception {
        byte[] xlsx = new byte[]{'P', 'K', 3, 4, 1, 2, 3, 4, 5, 6, 7, 8};
        byte[] prefixed = new byte[xlsx.length + 16];
        prefixed[0] = 0x01;
        prefixed[6] = 'X';
        System.arraycopy(xlsx, 0, prefixed, 16, xlsx.length);
        byte[] got = OrderGroupFilePullService.unwrapStoredFile(prefixed);
        assertEquals('P', got[0]);
        assertEquals('K', got[1]);

        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream deflate = new java.util.zip.DeflaterOutputStream(
                buf, new java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true))) {
            deflate.write(xlsx);
        }
        byte[] inflated = OrderGroupFilePullService.unwrapStoredFile(buf.toByteArray());
        assertEquals('P', inflated[0]);
        assertEquals('K', inflated[1]);

        java.io.ByteArrayOutputStream framedBuf = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream deflate = new java.util.zip.DeflaterOutputStream(
                framedBuf, new java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true))) {
            deflate.write(xlsx);
        }
        byte[] compressed = framedBuf.toByteArray();
        byte[] framed = new byte[compressed.length + 8];
        framed[6] = 'X';
        framed[7] = 's';
        System.arraycopy(compressed, 0, framed, 8, compressed.length);
        byte[] unframed = OrderGroupFilePullService.unwrapStoredFile(framed);
        assertEquals('P', unframed[0]);
        assertEquals('K', unframed[1]);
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
        assertEquals("https://bucket.oss-cn-zhangjiakou-internal.aliyuncs.com/a.xlsx",
                OrderGroupFilePullService.absoluteHttpUrl(
                        "//bucket.oss-cn-zhangjiakou-internal.aliyuncs.com/a.xlsx"));
        assertEquals("https://bucket.oss-cn-hangzhou-internal.aliyuncs.com/a.xlsx",
                OrderGroupFilePullService.absoluteHttpUrl(
                        "https://bucket.oss-cn-hangzhou-internal.aliyuncs.com/a.xlsx"));
        assertEquals(
                java.util.List.of(
                        "https://bucket.oss-cn-hangzhou-internal.aliyuncs.com/a.xlsx",
                        "https://bucket.oss-cn-hangzhou.aliyuncs.com/a.xlsx"),
                OrderGroupFilePullService.candidateUrls(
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

    @Test
    void crossHostRedirectDropsAuthorizationWhenRelayIsFirstHost() throws Exception {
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
            exchange.getResponseHeaders().add("Location", "http://localhost:" + port + "/file");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/file", exchange -> {
            boolean authed = "OSS test".equals(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = authed
                    ? new byte[]{0, 0, 0, 0, 0, 0, 'X', 's', 1, 2, 3, 4}
                    : new byte[]{'P', 'K', 3, 4, 0, 0, 0, 0, 0, 0};
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            OrderGroupFilePullService.SignedFetch stripped = OrderGroupFilePullService.fetchSigned(
                    "http://127.0.0.1:" + port + "/jump",
                    Map.of("Authorization", "OSS test"),
                    OrderGroupFilePullService.SignatureRelay.FIRST_HOST);
            assertEquals(200, stripped.status());
            assertEquals('P', stripped.body()[0]);
            assertEquals('K', stripped.body()[1]);
        } finally {
            server.stop(0);
        }
    }
}
