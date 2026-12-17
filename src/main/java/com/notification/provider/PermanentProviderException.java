package com.notification.provider;

public class PermanentProviderException extends RuntimeException {

    private final String errorCode;
    private final String safeDetail;

    public PermanentProviderException(String errorCode, String safeDetail) {
        super(safeDetail);
        this.errorCode = errorCode;
        this.safeDetail = safeDetail;
    }

    public String getErrorCode() { return errorCode; }
    public String getSafeDetail() { return safeDetail; }
}
