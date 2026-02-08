package org.berlin.distprop;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class DistPropApp {
	private static final int PORT = 9089;
	private static final String RESOURCE_NAME = "distprop.properties";

	public static void main(String[] args) throws IOException {
		List<Map.Entry<String, String>> entries = loadProperties(RESOURCE_NAME);
		String jsonPayload = buildJsonPayload(entries);

		HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", PORT), 0);
		ExecutorService executor = buildExecutor();
		server.setExecutor(executor);

		server.createContext("/properties", new PropertiesHandler(jsonPayload));
		server.start();

		Runtime.getRuntime().addShutdownHook(new Thread(() -> stopServer(server, executor)));
		System.out.println("DistProp server started on port " + PORT + " (GET /properties)");
	}

	private static void stopServer(HttpServer server, ExecutorService executor) {
		server.stop(1);
		executor.shutdown();
		try {
			if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
				executor.shutdownNow();
			}
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			executor.shutdownNow();
		}
	}

	private static ExecutorService buildExecutor() {
		int cores = Math.max(2, Runtime.getRuntime().availableProcessors());
		int corePoolSize = Math.max(4, cores * 2);
		int maxPoolSize = Math.max(corePoolSize, cores * 4);
		ThreadFactory threadFactory = new NamedThreadFactory("distprop-http-");
		ThreadPoolExecutor executor = new ThreadPoolExecutor(
				corePoolSize,
				maxPoolSize,
				Duration.ofSeconds(30).toMillis(),
				TimeUnit.MILLISECONDS,
				new LinkedBlockingQueue<>(1024),
				threadFactory,
				new ThreadPoolExecutor.CallerRunsPolicy()
		);
		executor.allowCoreThreadTimeOut(true);
		return executor;
	}

	private static List<Map.Entry<String, String>> loadProperties(String resourceName) throws IOException {
		Properties props = new Properties();
		try (InputStream input = DistPropApp.class.getClassLoader().getResourceAsStream(resourceName)) {
			if (input != null) {
				props.load(input);
			}
		}

		List<Map.Entry<String, String>> entries = new ArrayList<>();
		for (String name : props.stringPropertyNames()) {
			entries.add(Map.entry(name, props.getProperty(name)));
		}
		entries.sort(Comparator.comparing(Map.Entry::getKey));
		return List.copyOf(entries);
	}

	private static String buildJsonPayload(List<Map.Entry<String, String>> entries) {
		StringBuilder builder = new StringBuilder();
		builder.append("{\"properties\":[");
		for (int i = 0; i < entries.size(); i++) {
			Map.Entry<String, String> entry = entries.get(i);
			if (i > 0) {
				builder.append(',');
			}
			builder.append("{\"key\":\"")
					.append(jsonEscape(entry.getKey()))
					.append("\",\"value\":\"")
					.append(jsonEscape(entry.getValue()))
					.append("\"}");
		}
		builder.append("]}");
		return builder.toString();
	}

	private static String jsonEscape(String value) {
		if (value == null) {
			return "";
		}
		StringBuilder out = new StringBuilder(value.length() + 8);
		for (int i = 0; i < value.length(); i++) {
			char ch = value.charAt(i);
			switch (ch) {
				case '\\' -> out.append("\\\\");
				case '"' -> out.append("\\\"");
				case '\n' -> out.append("\\n");
				case '\r' -> out.append("\\r");
				case '\t' -> out.append("\\t");
				default -> {
					if (ch < 0x20) {
						out.append(String.format("\\u%04x", (int) ch));
					} else {
						out.append(ch);
					}
				}
			}
		}
		return out.toString();
	}

	private static final class PropertiesHandler implements HttpHandler {
		private final byte[] payloadBytes;

		private PropertiesHandler(String jsonPayload) {
			this.payloadBytes = jsonPayload.getBytes(StandardCharsets.UTF_8);
		}

		@Override
		public void handle(HttpExchange exchange) throws IOException {
			if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
				exchange.sendResponseHeaders(405, -1);
				exchange.close();
				return;
			}

			Headers headers = exchange.getResponseHeaders();
			headers.add("Content-Type", "application/json; charset=utf-8");
			headers.add("Cache-Control", "no-store");
			exchange.sendResponseHeaders(200, payloadBytes.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(payloadBytes);
			}
		}
	}

	private static final class NamedThreadFactory implements ThreadFactory {
		private final AtomicInteger index = new AtomicInteger(1);
		private final String prefix;

		private NamedThreadFactory(String prefix) {
			this.prefix = prefix;
		}

		@Override
		public Thread newThread(Runnable runnable) {
			Thread thread = new Thread(runnable);
			thread.setName(prefix + index.getAndIncrement());
			thread.setDaemon(false);
			thread.setUncaughtExceptionHandler((t, ex) -> ex.printStackTrace());
			return thread;
		}
	}
}
