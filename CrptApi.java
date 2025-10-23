import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public class CrptApi {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Semaphore semaphore;
    private final ScheduledExecutorService scheduler;
    private final String authToken;
    private final String productGroup;

    public CrptApi(String authToken, String productGroup, TimeUnit timeUnit, int requestLimit) {
        if (requestLimit <= 0) {
            throw new IllegalArgumentException("requestLimit must be positive");
        }
        this.authToken = authToken;
        this.productGroup = productGroup;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.objectMapper = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL);

        this.semaphore = new Semaphore(requestLimit);
        this.scheduler = java.util.concurrent.Executors.newScheduledThreadPool(1, r -> {
            Thread t = new Thread(r, "CrptApi-RateLimiter");
            t.setDaemon(true);
            return t;
        });
     
        long period = timeUnit.toSeconds(1);
        if (period == 0) period = 1; 
        this.scheduler.scheduleAtFixedRate(
                () -> semaphore.release(requestLimit),
                period,
                period,
                TimeUnit.SECONDS
        );
    }

    public void createProductDocument(Document doc, String signature) throws Exception {
        try {
            semaphore.acquire(); 
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Thread interrupted while waiting for rate limit", e);
        }

        try {
            String docJson = objectMapper.writeValueAsString(doc);
            String docBase64 = Base64.getEncoder().encodeToString(docJson.getBytes(StandardCharsets.UTF_8));
            String signatureBase64 = Base64.getEncoder().encodeToString(signature.getBytes(StandardCharsets.UTF_8));

            ApiRequest requestDto = new ApiRequest();
            requestDto.documentFormat = "MANUAL";
            requestDto.productDocument = docBase64;
            requestDto.signature = signatureBase64;
            requestDto.type = "LP_INTRODUCE_GOODS";

            String body = objectMapper.writeValueAsString(requestDto);
            String encodedPg = URLEncoder.encode(productGroup, StandardCharsets.UTF_8);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://ismp.crpt.ru/api/v3/lk/documents/create?pg=" + encodedPg))
                    .header("Authorization", "Bearer " + authToken)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                throw new RuntimeException("API request failed with status " + response.statusCode() + ": " + response.body());
            }

        } catch (IOException | InterruptedException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Thread interrupted while waiting for rate limit");
            } else {
                throw new RuntimeException("Error while creating product document", e);
            }
        }
    }

    public void close() {
        scheduler.shutdown();
    }

    private static class ApiRequest {
        public String documentFormat;
        public String productDocument;
        public String signature;
        public String type;
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public static class Document {
        public String participantInn;
        public String productionDate;
        public String productionType = "OWN_PRODUCTION";
        public List<Product> products;

        public static class Product {
            public String certificateDocument;
            public String certificateDocumentDate;
            public String certificateDocumentNumber;
            public String ownerInn;
            public String producerInn;
            public String productionDate;
            public String tnvedCode;
            public String uitCode;
            public String uituCode;
        }
    }
}