package com.learnai.payments;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.bson.Document;

/** Stand-in for {@code docker mcp gateway} used by {@link DockerMcpToolClientTest}. */
public final class FakeMcpGateway {

    private FakeMcpGateway() {
    }

    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        String line;
        while ((line = in.readLine()) != null) {
            Document request = Document.parse(line);
            if (!request.containsKey("id")) {
                continue;
            }
            Object id = request.get("id");
            Document response = new Document("jsonrpc", "2.0").append("id", id);
            String method = request.getString("method");
            if ("initialize".equals(method)) {
                response.append("result", new Document("protocolVersion", "2025-06-18")
                        .append("capabilities", new Document())
                        .append("serverInfo", new Document("name", "fake-razorpay").append("version", "1")));
            }
            else if ("tools/call".equals(method)) {
                Document params = request.get("params", Document.class);
                String tool = params.getString("name");
                Document arguments = params.get("arguments", Document.class);
                if ("fail".equals(tool)) {
                    response.append("result", new Document("isError", true).append("content",
                            List.of(new Document("type", "text").append("text", "amount must be at least 100 paise"))));
                }
                else {
                    String text = "create_order".equals(tool)
                            ? new Document("id", "order_fake").append("status", "created")
                                    .append("amount", arguments.get("amount"))
                                    .append("currency", arguments.get("currency")).toJson()
                            : new Document("id", "pay_fake").append("order_id", "order_fake")
                                    .append("status", "captured").append("amount", 19900)
                                    .append("captured", true).toJson();
                    response.append("result",
                            new Document("content", List.of(new Document("type", "text").append("text", text))));
                }
            }
            else {
                response.append("error", new Document("code", -32601).append("message", "unknown method"));
            }
            out.println(response.toJson());
        }
    }
}
