package com.jvuln.collector;

import com.jvuln.llm.util.HttpUtil;
import com.jvuln.util.RequestLogContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.jvuln.util.ValueUtils.errorMessage;

@Component
public class SecureEvidenceFetcher implements EvidencePageFetcher {

    private static final int DEFAULT_MAX_BYTES = 512 * 1024;
    private static final int MAX_FULL_PAGE_BYTES = 8 * 1024 * 1024;
    private static final int DEFAULT_MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final int DEFAULT_MAX_CHARS = 4000;
    private static final int DEFAULT_MAX_REDIRECTS = 3;
    private static final int MAX_IMAGES_PER_PAGE = 10;
    private static final Pattern CHARSET = Pattern.compile("(?i)charset\\s*=\\s*[\"']?([^\\s;\"']+)");
    private final PublicUrlPolicy urlPolicy;
    private final int maxBytes;
    private final int maxImageBytes;
    private final int maxChars;
    private final int maxRedirects;
    private final HttpUtil.Client http;

    @Autowired
    public SecureEvidenceFetcher(HttpUtil http) {
        this(new PublicUrlPolicy(), DEFAULT_MAX_BYTES, DEFAULT_MAX_IMAGE_BYTES, DEFAULT_MAX_CHARS,
                DEFAULT_MAX_REDIRECTS, http);
    }

    SecureEvidenceFetcher(PublicUrlPolicy urlPolicy, int maxBytes, int maxChars,
                          int maxRedirects, int connectTimeoutMs, int readTimeoutMs) {
        this(urlPolicy, maxBytes, DEFAULT_MAX_IMAGE_BYTES, maxChars, maxRedirects,
                HttpUtil.fixed(connectTimeoutMs, readTimeoutMs, readTimeoutMs, 0));
    }

    private SecureEvidenceFetcher(PublicUrlPolicy urlPolicy, int maxBytes, int maxImageBytes, int maxChars,
                                  int maxRedirects, HttpUtil http) {
        this.urlPolicy = urlPolicy;
        this.maxBytes = maxBytes;
        this.maxImageBytes = maxImageBytes;
        this.maxChars = maxChars;
        this.maxRedirects = maxRedirects;
        this.http = http.client(builder -> builder
                .filter(RequestLogContext.webRequestFilter())
                .defaultHeader("User-Agent", "JVuln-Platform/1.0 Evidence Collector"));
    }

    @Override
    public FetchOutcome fetch(String url) {
        return fetch(url, false);
    }

    @Override
    public FetchOutcome fetchFullPage(String url) {
        return fetch(url, true);
    }

    private FetchOutcome fetch(String url, boolean fullPage) {
        try {
            Download page = download(url, "Evidence", "text/html,text/plain,application/xhtml+xml",
                    fullPage ? MAX_FULL_PAGE_BYTES : maxBytes, type -> !fullPage || isTextContent(type));
            String contentType = page.contentType;
            if (fullPage && !isTextContent(contentType)) {
                return FetchOutcome.failed("Page response is not HTML or text: " + contentType);
            }
            String body = decode(page);
            boolean html = isHtml(body, contentType);
            if (fullPage) {
                if (body.trim().isEmpty()) {
                    return FetchOutcome.failed("Page response contained no content");
                }
                return FetchOutcome.fullPage(extract(body, contentType, true), body,
                        html ? "text/html" : contentType);
            }
            List<String> imageUrls = html ? extractImageUrls(body, page.uri.toString())
                    : java.util.Collections.emptyList();
            String excerpt = extract(body, contentType, false);
            if (excerpt.isEmpty() && imageUrls.isEmpty()) {
                return FetchOutcome.failed("Evidence response contained no text");
            }
            return FetchOutcome.success(excerpt, imageUrls);
        } catch (SecurityException e) {
            return FetchOutcome.rejected(errorMessage(e, 300));
        } catch (Exception e) {
            return HttpUtil.isTimeout(e) ? FetchOutcome.timedOut("Evidence fetch timed out")
                    : FetchOutcome.failed(errorMessage(e, 300));
        }
    }

    @Override
    public ImageOutcome fetchImage(String url) {
        try {
            Download image = download(url, "Image", "image/png,image/jpeg,image/gif,image/webp,image/*",
                    maxImageBytes, type -> !normalizeImageMediaType(type).isEmpty());
            String mediaType = normalizeImageMediaType(image.contentType);
            if (mediaType.isEmpty()) {
                return ImageOutcome.failed("Unsupported image content type: " + image.contentType);
            }
            return ImageOutcome.success(image.bytes, mediaType);
        } catch (Exception e) {
            return ImageOutcome.failed(HttpUtil.isTimeout(e) ? "Image fetch timed out" : errorMessage(e, 300));
        }
    }

    private Download download(String url, String label, String accept, int maxBytes,
                              Predicate<String> supportedType) throws IOException {
        URI current = URI.create(url);
        for (int redirect = 0; redirect <= maxRedirects; redirect++) {
            URI uri = urlPolicy.requirePublic(current.toString());
            Download response;
            try {
                response = request(uri, accept, maxBytes, supportedType);
            } catch (WebClientResponseException e) {
                throw new IOException(label + " server returned HTTP " + e.getRawStatusCode(), e);
            } catch (DataBufferLimitException e) {
                throw new IOException(label + " response size exceeds limit", e);
            }
            if (!isRedirect(response.status)) {
                if (response.status < 200 || response.status >= 300) {
                    throw new IOException(label + " server returned HTTP " + response.status);
                }
                return response;
            }
            if (redirect == maxRedirects) break;
            if (response.location == null || response.location.trim().isEmpty()) {
                throw new IOException(label + " redirect has no location");
            }
            current = uri.resolve(response.location.trim());
        }
        throw new IOException(label + " redirect limit exceeded");
    }

    private Download request(URI uri, String accept, int maxBytes, Predicate<String> supportedType) {
        return http.execute(client -> client.get().uri(uri).header(HttpHeaders.ACCEPT, accept)
                .exchangeToMono(response -> {
                    int status = response.rawStatusCode();
                    if (status >= 400) return response.createException().flatMap(Mono::error);
                    HttpHeaders headers = response.headers().asHttpHeaders();
                    String type = headers.getFirst(HttpHeaders.CONTENT_TYPE);
                    String location = headers.getFirst(HttpHeaders.LOCATION);
                    if (status < 200 || status >= 300 || !supportedType.test(type)) {
                        return Mono.just(new Download(uri, status, type, location, new byte[0]));
                    }
                    if (headers.getContentLength() > maxBytes) {
                        return Mono.error(new DataBufferLimitException("Response size exceeds limit"));
                    }
                    return DataBufferUtils.join(response.bodyToFlux(DataBuffer.class),
                                    maxBytes)
                            .map(buffer -> {
                                try {
                                    byte[] bytes = new byte[buffer.readableByteCount()];
                                    buffer.read(bytes);
                                    return bytes;
                                } finally {
                                    DataBufferUtils.release(buffer);
                                }
                            })
                            .defaultIfEmpty(new byte[0])
                            .map(bytes -> new Download(uri, status, type, location, bytes));
                }));
    }

    private String decode(Download page) throws IOException {
        String contentType = page.contentType == null ? "" : page.contentType;
        String utf8 = new String(page.bytes, StandardCharsets.UTF_8);
        Matcher charset = CHARSET.matcher(contentType);
        if (charset.find()) {
            return new String(page.bytes, Charset.forName(charset.group(1)));
        }
        if (isHtml(utf8, contentType)) {
            Document document = Jsoup.parse(new ByteArrayInputStream(page.bytes), null, page.uri.toString());
            return new String(page.bytes, document.charset());
        }
        return utf8;
    }

    private String extract(String body, String contentType, boolean fullPage) {
        String text;
        if (isHtml(body, contentType)) {
            Document document = Jsoup.parse(body);
            document.select(fullPage ? "script, style, iframe, canvas, svg, noscript"
                    : "script, style, nav, footer, header, aside, iframe, "
                    + "video, audio, canvas, svg, noscript, form, button, input, "
                    + ".comments, .comment, .ad, .advertisement, .sidebar, .menu").remove();
            text = document.body() == null ? ""
                    : (fullPage ? fullText(document.body()) : document.body().text());
        } else {
            text = body;
        }
        if (fullPage) return text.trim();
        text = text.replaceAll("\\s+", " ").trim();
        return text.length() <= maxChars ? text : text.substring(0, maxChars);
    }

    private String fullText(Element body) {
        for (Element element : body.getAllElements()) {
            if (element == body) continue;
            if ("pre".equals(element.tagName())) {
                element.before("\n```\n");
                element.after("\n```\n");
            } else if ("br".equals(element.tagName())) {
                element.after("\n");
            } else if ("td".equals(element.tagName()) || "th".equals(element.tagName())) {
                element.after("\t");
            } else if (element.isBlock()) {
                element.before("\n");
                element.after("\n");
            }
        }
        return body.wholeText();
    }

    private boolean isTextContent(String contentType) {
        if (contentType == null || contentType.trim().isEmpty()) return true;
        String type = contentType.toLowerCase(Locale.ROOT).split(";", 2)[0].trim();
        return type.startsWith("text/") || "application/xhtml+xml".equals(type)
                || "application/json".equals(type) || "application/xml".equals(type);
    }

    private boolean isHtml(String body, String contentType) {
        if (contentType != null && !contentType.trim().isEmpty()) {
            String type = contentType.toLowerCase(Locale.ROOT);
            if (type.contains("html")) return true;
            if (type.startsWith("text/") || type.contains("xml") || type.contains("json")) return false;
        }
        return body.trim().startsWith("<");
    }

    /** Extracts content-image URLs (screenshots), skipping avatars, icons, and site chrome. */
    private List<String> extractImageUrls(String body, String baseUri) {
        List<String> urls = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Document document = Jsoup.parse(body, baseUri);
        for (Element img : document.select("img[src]")) {
            String src = img.absUrl("src");
            if (src == null || src.trim().isEmpty() || !isContentImage(src)) {
                continue;
            }
            if (seen.add(src) && urls.size() < MAX_IMAGES_PER_PAGE) {
                urls.add(src);
            }
        }
        return urls;
    }

    private boolean isContentImage(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("avatars.githubusercontent.com")
                || lower.contains("githubassets.com")
                || lower.contains("gravatar.com")
                || lower.contains("/emoji/")
                || lower.contains("badge") || lower.contains("shields.io")
                || lower.contains("icon") || lower.contains("logo")
                || lower.contains("spinner")) {
            return false;
        }
        return lower.contains("user-images.githubusercontent.com")
                || lower.contains("/user-attachments/")
                || lower.endsWith(".png") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg") || lower.endsWith(".gif")
                || lower.endsWith(".webp");
    }

    private boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303
                || status == 307 || status == 308;
    }

    private static final class Download {
        private final URI uri;
        private final int status;
        private final String contentType;
        private final String location;
        private final byte[] bytes;

        private Download(URI uri, int status, String contentType, String location, byte[] bytes) {
            this.uri = uri;
            this.status = status;
            this.contentType = contentType;
            this.location = location;
            this.bytes = bytes;
        }
    }

    private String normalizeImageMediaType(String contentType) {
        if (contentType == null) {
            return "";
        }
        String value = contentType.toLowerCase(Locale.ROOT).trim();
        int semicolon = value.indexOf(';');
        if (semicolon >= 0) {
            value = value.substring(0, semicolon).trim();
        }
        switch (value) {
            case "image/png":
            case "image/jpeg":
            case "image/gif":
            case "image/webp":
                return value;
            default:
                return "";
        }
    }
}
