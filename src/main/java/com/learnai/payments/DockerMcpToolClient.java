package com.learnai.payments;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * Talks to the Razorpay MCP server hosted by the local Docker Desktop MCP Toolkit.
 *
 * <p>The gateway process is started on the first payment request instead of at boot so the application and its tests
 * keep working when Docker is unavailable or the toolkit profile is not configured. Each gateway spawn gets its own
 * reader thread; the process is replaced if it dies.</p>
 */
@Component
public class DockerMcpToolClient implements McpToolClient {

    private static final Logger log = LoggerFactory.getLogger(DockerMcpToolClient.class);

    private static final String PROTOCOL_VERSION = "2025-06-18";
    private static final String CLIENT_NAME = "learnai-backend";
    private static final String STDERR_END = "\u0000eof";
    private static final int STDERR_LIMIT = 4000;

    private final PaymentsProperties.Mcp config;
    private final Object lock = new Object();
    private final StringBuffer stderr = new StringBuffer();

    private Process process;
    private Writer stdin;
    private BlockingQueue<String> lines;
    private long nextId = 1;
    private boolean ready;

    public DockerMcpToolClient(PaymentsProperties properties) {
        this.config = properties.mcp();
    }

    @Override
    public boolean enabled() {
        return config.enabled();
    }

    @Override
    public Document call(String tool, Document arguments) {
        if (!config.enabled()) {
            throw new PaymentUnavailableException(
                    "Razorpay payments are disabled. Set learnai.payments.mcp.enabled=true to use the Docker MCP Toolkit.");
        }
        synchronized (lock) {
            try {
                ensureStarted();
                return invoke(tool, arguments);
            }
            catch (PaymentUnavailableException e) {
                stop();
                throw e;
            }
            catch (Exception e) {
                stop();
                throw new PaymentUnavailableException("Razorpay MCP call " + tool + " failed: " + describe(e), e);
            }
        }
    }

    private Document invoke(String tool, Document arguments) throws Exception {
        long id = nextId++;
        send(new Document("jsonrpc", "2.0").append("id", id).append("method", "tools/call")
                .append("params", new Document("name", tool).append("arguments", arguments)));
        Document response = await(id);
        Document result = response.get("result", Document.class);
        if (result == null) {
            Document error = response.get("error", Document.class);
            throw new PaymentUnavailableException("Razorpay MCP error for " + tool + ": "
                    + (error == null ? "missing result" : error.getString("message")));
        }
        String text = textOf(result);
        if (Boolean.TRUE.equals(result.getBoolean("isError"))) {
            throw new PaymentUnavailableException("Razorpay refused " + tool + ": " + text);
        }
        return parseJson(text, tool);
    }

    private void ensureStarted() throws Exception {
        if (ready && process != null && process.isAlive()) {
            return;
        }
        stop();
        List<String> command = new ArrayList<>();
        command.add(config.command());
        if (config.args() == null || config.args().isEmpty()) {
            command.addAll(List.of("mcp", "gateway", "run", "--profile", config.profile(), "--transport", "stdio"));
        }
        else {
            command.addAll(config.args());
        }
        log.info("Starting Razorpay MCP gateway: {}", String.join(" ", command));
        process = new ProcessBuilder(command).redirectErrorStream(false).start();
        stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        lines = queue;
        synchronized (stderr) {
            stderr.setLength(0);
        }
        startReader("mcp-rauzerpay-stdout", process.getInputStream(), queue);
        startReader("mcp-rauzerpay-stderr", process.getErrorStream(), queue);
        initialize();
    }

    private void initialize() throws Exception {
        long id = nextId++;
        send(new Document("jsonrpc", "2.0").append("id", id).append("method", "initialize")
                .append("params", new Document("protocolVersion", PROTOCOL_VERSION)
                        .append("capabilities", new Document())
                        .append("clientInfo", new Document("name", CLIENT_NAME).append("version", "1.0"))));
        Document response = await(id);
        Document error = response.get("error", Document.class);
        if (error != null) {
            throw new PaymentUnavailableException("Razorpay MCP gateway could not start: " + error.getString("message"));
        }
        send(new Document("jsonrpc", "2.0").append("method", "notifications/initialized"));
        ready = true;
    }

    private void send(Document message) throws IOException {
        if (process == null || !process.isAlive()) {
            throw new PaymentUnavailableException("Razorpay MCP gateway is not running." + stderrTail());
        }
        stdin.write(message.toJson());
        stdin.write('\n');
        stdin.flush();
    }

    private Document await(long id) throws Exception {
        long deadline = System.nanoTime() + config.timeout().toNanos();
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new PaymentUnavailableException("Razorpay MCP gateway timed out after " + config.timeout().toSeconds()
                        + "s." + stderrTail());
            }
            String line = lines.poll(remaining, TimeUnit.NANOSECONDS);
            if (line == null) {
                continue;
            }
            if (STDERR_END.equals(line)) {
                throw new PaymentUnavailableException("Razorpay MCP gateway stopped unexpectedly." + stderrTail());
            }
            if (line.isBlank() || !line.trim().startsWith("{")) {
                log.debug("Ignoring MCP output: {}", line);
                continue;
            }
            Document message;
            try {
                message = Document.parse(line);
            }
            catch (RuntimeException e) {
                log.debug("Ignoring unparsable MCP output: {}", line);
                continue;
            }
            if (id == number(message, "id", Long.MIN_VALUE)) {
                return message;
            }
        }
    }

    private void startReader(String name, java.io.InputStream stream, BlockingQueue<String> queue) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if ("mcp-rauzerpay-stdout".equals(name)) {
                        queue.offer(line);
                    }
                    else {
                        appendStderr(line);
                    }
                }
            }
            catch (IOException e) {
                log.debug("MCP reader {} closed: {}", name, e.getMessage());
            }
            if ("mcp-rauzerpay-stdout".equals(name)) {
                queue.offer(STDERR_END);
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
    }

    private void appendStderr(String line) {
        log.debug("razorpay-mcp: {}", line);
        synchronized (stderr) {
            stderr.append(line).append('\n');
            if (stderr.length() > STDERR_LIMIT) {
                stderr.delete(0, stderr.length() - STDERR_LIMIT);
            }
        }
    }

    private String stderrTail() {
        String tail;
        synchronized (stderr) {
            tail = stderr.toString().trim();
        }
        return tail.isEmpty() ? "" : " Gateway said: " + tail.replaceAll("\\s+", " ");
    }

    private static String textOf(Document result) {
        List<Document> content = result.getList("content", Document.class);
        if (content == null) {
            return result.toJson();
        }
        StringBuilder text = new StringBuilder();
        for (Document item : content) {
            if ("text".equals(item.getString("type")) && item.getString("text") != null) {
                if (!text.isEmpty()) {
                    text.append('\n');
                }
                text.append(item.getString("text"));
            }
        }
        return text.toString();
    }

    private static Document parseJson(String text, String tool) {
        if (text == null || text.isBlank()) {
            throw new PaymentUnavailableException("Razorpay MCP tool " + tool + " returned no data.");
        }
        int object = text.indexOf('{');
        int array = text.indexOf('[');
        if (array >= 0 && (object < 0 || array < object)) {
            int end = text.lastIndexOf(']');
            if (end > array) {
                return Document.parse("{\"items\":" + text.substring(array, end + 1) + "}");
            }
        }
        int start = Math.max(object, 0);
        int end = text.lastIndexOf('}');
        if (end <= start) {
            throw new PaymentUnavailableException("Razorpay MCP tool " + tool + " returned non-JSON data: " + text);
        }
        return Document.parse(text.substring(start, end + 1));
    }

    private static long number(Document document, String key, long fallback) {
        Object value = document.get(key);
        return value instanceof Number number ? number.longValue() : fallback;
    }

    private String describe(Exception e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return message + stderrTail();
    }

    private void stop() {
        ready = false;
        if (stdin != null) {
            try {
                stdin.close();
            }
            catch (IOException ignored) {
            }
            stdin = null;
        }
        if (process != null) {
            process.destroy();
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
            process = null;
        }
        lines = null;
    }

    @PreDestroy
    public void close() {
        synchronized (lock) {
            stop();
        }
    }
}
