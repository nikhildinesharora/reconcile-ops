package com.reconcileops;

import java.util.List;

public class ApiException extends RuntimeException {
    public final int status;
    public final List<Models.ImportIssue> issues;
    public ApiException(int status, String message) { this(status, message, List.of()); }
    public ApiException(int status, String message, List<Models.ImportIssue> issues) {
        super(message);
        this.status = status;
        this.issues = List.copyOf(issues);
    }
}
