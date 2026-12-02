package com.base.admin.lexiang;

import java.time.LocalDateTime;

/**
 * 业务调用乐享知识库时使用的访问凭证。全站共用，不要按登录用户各存一份。
 */
public record LexiangAccess(String tokenType, String accessToken, LocalDateTime expireAt) {

    public String authorizationHeader() {
        String type = tokenType == null || tokenType.isBlank() ? "Bearer" : tokenType.trim();
        return type + " " + accessToken;
    }
}
