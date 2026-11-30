package com.jvuln.llm.util;

import com.jvuln.store.entity.ProxySettings;
import com.jvuln.util.DbProxyConfigProvider;
import com.jvuln.util.DbProxyConfigProvider.ProxyRoute;
import com.jvuln.util.DbProxyConfigProvider.RuntimeProxyConfig;
import com.jvuln.util.DbProxyConfigProvider.Scope;
import com.jvuln.util.RequestLogContext;
import io.netty.channel.ChannelOption;
import io.netty.channel.ConnectTimeoutException;
import io.netty.handler.timeout.ReadTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.transport.ProxyProvider;
import reactor.util.retry.Retry;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** Applies the current connection, read and retry settings to outbound platform requests. */
@Component
public class HttpUtil {

    private static final Logger log = LoggerFactory.getLogger(HttpUtil.class);
    private static final Duration INITIAL_BACKOFF = Duration.ofSeconds(1);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(10);
    private static final HttpUtil DEFAULTS = fixed(ProxySettings.DEFAULT_URL_CONNECT_TIMEOUT,
            ProxySettings.DEFAULT_URL_READ_TIMEOUT, ProxySettings.DEFAULT_LLM_TIMEOUT,
            ProxySettings.DEFAULT_HTTP_MAX_RETRIES);

    private final Function<Scope, RuntimeProxyConfig> settings;

    @Autowired
    public HttpUtil(DbProxyConfigProvider provider) {
        this(provider::getProxyConfig);
    }

    private HttpUtil(Function<Scope, RuntimeProxyConfig> settings) {
        this.settings = settings;
    }

    public static HttpUtil defaults() {
        return DEFAULTS;
    }

    public static HttpUtil fixed(int connectTimeout, int readTimeout, int llmTimeout, int maxRetries) {
        RuntimeProxyConfig url = RuntimeProxyConfig.direct(connectTimeout, readTimeout, maxRetries);
        RuntimeProxyConfig llm = RuntimeProxyConfig.direct(connectTimeout, llmTimeout, maxRetries);
        return new HttpUtil(scope -> scope == Scope.LLM ? llm : url);
    }

    public Client client(Consumer<WebClient.Builder> customize) {
        return client(false, customize);
    }

    public Client client(boolean followRedirects, Consumer<WebClient.Builder> customize) {
        return new Client(Scope.URL, followRedirects, customize);
    }

    public Client llmClient(Consumer<WebClient.Builder> customize) {
        return new Client(Scope.LLM, false, customize);
    }

    public static boolean isTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ReadTimeoutException || cause instanceof ConnectTimeoutException
                    || cause instanceof SocketTimeoutException || cause instanceof TimeoutException) return true;
        }
        return false;
    }

    public final class Client {
        private final Scope scope;
        private final boolean followRedirects;
        private final WebClient.Builder template;

        private Client(Scope scope, boolean followRedirects,
                       Consumer<WebClient.Builder> customize) {
            this.scope = scope;
            this.followRedirects = followRedirects;
            this.template = WebClient.builder();
            customize.accept(template);
        }

        public <T> T execute(Function<WebClient, Mono<T>> request) {
            return execute(request, null);
        }

        public <T> T execute(Function<WebClient, Mono<T>> request, BiConsumer<Integer, Integer> onAttempt) {
            return execute(request, onAttempt, true);
        }

        /** Use for writes that cannot safely be submitted twice. */
        public <T> T executeOnce(Function<WebClient, Mono<T>> request) {
            return execute(request, null, false);
        }

        private <T> T execute(Function<WebClient, Mono<T>> request, BiConsumer<Integer, Integer> onAttempt,
                              boolean allowRetry) {
            RuntimeProxyConfig config = settings.apply(scope);
            WebClient client = build(config);
            int retries = allowRetry ? config.getHttpMaxRetries() : 0;
            AtomicInteger attempts = new AtomicInteger();
            Mono<T> result = Mono.defer(() -> {
                if (onAttempt != null) onAttempt.accept(attempts.incrementAndGet(), retries);
                return request.apply(client);
            }).onErrorMap(HttpUtil::unwrapResponseFailure)
                    .timeout(Duration.ofMillis((long) config.getConnectTimeout() + config.getReadTimeout()));
            if (retries > 0) {
                result = result.retryWhen(retry(retries, HttpUtil::isRetryableError));
            }
            return result.contextWrite(RequestLogContext.capture()).block();
        }

        public <T> Flux<T> stream(Function<WebClient, Flux<T>> request) {
            RuntimeProxyConfig config = settings.apply(scope);
            WebClient client = build(config);
            int retries = config.getHttpMaxRetries();
            return Flux.defer(() -> {
                AtomicBoolean emitted = new AtomicBoolean();
                Flux<T> result = Flux.defer(() -> request.apply(client))
                        .onErrorMap(HttpUtil::unwrapResponseFailure).doOnNext(value -> emitted.set(true));
                return retries == 0 ? result : result.retryWhen(retry(retries,
                        failure -> !emitted.get() && isRetryableError(failure)));
            }).contextWrite(RequestLogContext.capture());
        }

        private WebClient build(RuntimeProxyConfig config) {
            int connectTimeout = config.getConnectTimeout();
            HttpClient transport = HttpClient.create()
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeout)
                    .responseTimeout(Duration.ofMillis(config.getReadTimeout()))
                    .followRedirect(followRedirects)
                    .disableRetry(true);
            ProxyRoute route = config.getProxy();
            if (route.isEnabled()) {
                transport = transport.proxy(proxy -> proxy.type(ProxyProvider.Proxy.valueOf(route.getType().name()))
                        .host(route.getHost()).port(route.getPort()).connectTimeoutMillis(connectTimeout));
            }
            return template.clone().clientConnector(new ReactorClientHttpConnector(transport)).build();
        }
    }

    private static Retry retry(int retries, Predicate<Throwable> retryable) {
        return Retry.backoff(retries, INITIAL_BACKOFF).maxBackoff(MAX_BACKOFF)
                .filter(retryable)
                .doBeforeRetry(signal -> log.warn("HTTP retry {}/{}: {}", signal.totalRetries() + 1,
                        retries, describeFailure(signal.failure())))
                .onRetryExhaustedThrow((spec, signal) -> signal.failure());
    }

    private static boolean isRetryableError(Throwable failure) {
        if (failure instanceof WebClientResponseException) {
            int status = ((WebClientResponseException) failure).getRawStatusCode();
            return status == 408 || status == 429 || (status >= 500 && status < 600);
        }
        return failure instanceof WebClientRequestException || failure instanceof TimeoutException
                || failure instanceof IOException || failure instanceof ReadTimeoutException;
    }

    private static Throwable unwrapResponseFailure(Throwable failure) {
        if (failure instanceof WebClientResponseException
                && ((WebClientResponseException) failure).getRawStatusCode() < 400 && failure.getCause() != null) {
            return failure.getCause();
        }
        return failure;
    }

    private static String describeFailure(Throwable failure) {
        if (failure instanceof WebClientResponseException) {
            return "HTTP " + ((WebClientResponseException) failure).getRawStatusCode();
        }
        return failure.getClass().getSimpleName();
    }
}
