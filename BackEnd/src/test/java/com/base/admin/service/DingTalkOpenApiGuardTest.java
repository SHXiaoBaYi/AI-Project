package com.base.admin.service;

import com.base.admin.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DingTalkOpenApiGuardTest {

    @Test
    void fileDownloadLoopTripsBeforeQuotaBurnsOut() {
        String key = DingTalkOpenApiGuard.normalize(
                "https://api.dingtalk.com/v1.0/storage/spaces/abc/dentries/xyz/downloadInfos/query?unionId=u1");
        assertEquals("/v1.0/storage/spaces/*/dentries/xyz/downloadInfos/query", key);
        assertTrue(DingTalkOpenApiGuard.downloadApi(key));
        assertEquals(DingTalkOpenApiGuard.DOWNLOAD_LIMIT, DingTalkOpenApiGuard.limitOf(key));
        assertNull(DingTalkOpenApiGuard.tripReason(key, DingTalkOpenApiGuard.DOWNLOAD_LIMIT, 10));
        assertTrue(DingTalkOpenApiGuard.tripReason(key, DingTalkOpenApiGuard.DOWNLOAD_LIMIT + 1, 11)
                .contains("downloadInfos"));
    }

    @Test
    void sessionWebhookIsNotCountedAsOpenApi() {
        assertFalse(DingTalkOpenApiGuard.openApi("https://oapi.dingtalk.com/robot/sendBySession?session=abc"));
        assertTrue(DingTalkOpenApiGuard.openApi("https://api.dingtalk.com/v1.0/robot/groupMessages/send"));
        assertTrue(DingTalkOpenApiGuard.openApi("https://oapi.dingtalk.com/media/upload?access_token=x"));
        assertFalse(DingTalkOpenApiGuard.openApi("https://example.oss-cn-hangzhou.aliyuncs.com/file"));
    }

    @Test
    void globalBurstAlsoTrips() {
        assertNull(DingTalkOpenApiGuard.tripReason("/v1.0/calendar/users/x", 3, DingTalkOpenApiGuard.GLOBAL_LIMIT));
        assertTrue(DingTalkOpenApiGuard.tripReason("/v1.0/calendar/users/x", 3, DingTalkOpenApiGuard.GLOBAL_LIMIT + 1)
                .contains("合计调用"));
    }

    @Test
    void directorySyncDoesNotUseTheTightFileLimit() {
        String key = DingTalkOpenApiGuard.normalize(
                "https://oapi.dingtalk.com/topapi/v2/user/list?access_token=x");
        assertTrue(DingTalkOpenApiGuard.directoryApi(key));
        assertEquals(DingTalkOpenApiGuard.DIRECTORY_LIMIT, DingTalkOpenApiGuard.limitOf(key));
        assertNull(DingTalkOpenApiGuard.tripReason(key, 120, 120));
        String listKey = DingTalkOpenApiGuard.normalize(
                "https://api.dingtalk.com/v1.0/storage/spaces/abc/dentries/listAll?unionId=u1");
        assertTrue(DingTalkOpenApiGuard.fileApi(listKey));
        assertEquals(DingTalkOpenApiGuard.FILE_LIMIT, DingTalkOpenApiGuard.limitOf(listKey));
        assertNull(DingTalkOpenApiGuard.tripReason(listKey, 80, 80));
    }

    @Test
    void fileLoopStopsAndNotifiesOnce() {
        @SuppressWarnings("unchecked")
        ObjectProvider<DingTalkCalendarClient> provider = mock(ObjectProvider.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DingTalkCalendarClient client = mock(DingTalkCalendarClient.class);
        when(provider.getIfAvailable()).thenReturn(client);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<String>>any(),
                anyString(), anyString())).thenReturn(List.of("staff-1"));
        when(client.sendRobotPrivateText(anyString(), anyString()))
                .thenReturn(DingTalkCalendarClient.NoticeCall.ok(false));

        DingTalkOpenApiGuard guard = new DingTalkOpenApiGuard(provider, jdbc);
        String url = "https://api.dingtalk.com/v1.0/storage/spaces/abc/dentries/x/downloadInfos/query";
        for (int i = 0; i < DingTalkOpenApiGuard.DOWNLOAD_LIMIT; i++) {
            guard.beforeCall(url);
        }
        assertThrows(BusinessException.class, () -> guard.beforeCall(url));
        assertThrows(BusinessException.class, () -> guard.beforeCall(url));
        assertTrue(guard.tripped());
        verify(client, times(1)).sendRobotPrivateText(anyString(), anyString());
    }
}
