package com.example.order.exception;

/**
 * 下游服务返回业务错误时抛出的异常。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
public class RemoteServiceException extends RuntimeException {

    private final int remoteStatus;

    private final String responseBody;

    public RemoteServiceException(int remoteStatus, String message, String responseBody) {
        super(message);
        this.remoteStatus = remoteStatus;
        this.responseBody = responseBody;
    }

    public int getRemoteStatus() {
        return remoteStatus;
    }

    public String getResponseBody() {
        return responseBody;
    }
}