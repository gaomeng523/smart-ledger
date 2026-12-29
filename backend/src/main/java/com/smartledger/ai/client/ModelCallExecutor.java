package com.smartledger.ai.client;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 模型调用共用的总耗时上限。慢连接即使未立即响应取消，也不能无限占用请求线程。 */
@Slf4j
@Component
public class ModelCallExecutor {

    public enum Platform { DEEPSEEK, VISION, EMBEDDING }

    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, "model-http");
                thread.setDaemon(true);
                return thread;
            });

    public <T> T execute(Platform platform, long budgetMs, int retries, Callable<T> request) {
        // 1. 连接、读取、解析和重试共用一个单调时钟截止点，繁忙时直接降级。
        long start = System.nanoTime();
        long deadline = start + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        int maxRetries = Math.min(1, Math.max(0, retries));
        for (int retry = 0; retry <= maxRetries; retry++) {
            if (deadline <= System.nanoTime() || Thread.currentThread().isInterrupted()) {
                break;
            }
            Future<T> task = null;
            try {
                task = workers.submit(request);
                return task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (TimeoutException | RejectedExecutionException e) {
                logFailure(platform, start, retry, 0, e);
                break;
            } catch (ExecutionException e) {
                // 2. 仅瞬时网络超时及 5xx 可重试，4xx、无效 JSON 和业务拒绝均直接返回。
                Throwable cause = e.getCause();
                int status = cause instanceof RestClientResponseException http ? http.getStatusCode().value() : 0;
                logFailure(platform, start, retry, status, cause);
                if (cause instanceof BizException business) {
                    throw business;
                }
                boolean retryable = status == 0 ? isTimeout(cause) : status >= 500 && status < 600;
                if (!retryable) {
                    break;
                }
            } finally {
                if (task != null && !task.isDone()) {
                    task.cancel(true);
                }
            }
        }
        throw new BizException(ErrorCode.AI_PARSE_FAILED, "智能服务超时或暂时不可用，请稍后重试");
    }

    private boolean isTimeout(Throwable cause) {
        while (cause != null) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private void logFailure(Platform platform, long start, int retry, int status, Throwable cause) {
        log.warn("platform={} status={} elapsedMs={} retries={} type={}", platform, status,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), retry, cause.getClass().getSimpleName());
    }

    @PreDestroy
    public void close() {
        workers.shutdownNow();
    }
}
