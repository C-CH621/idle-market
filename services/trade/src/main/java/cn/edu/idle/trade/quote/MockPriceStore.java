package cn.edu.idle.trade.quote;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

/** The CSV is the durable, isolated simulated store. No order table is read or written. */
@Component
public class MockPriceStore {
    public static final String SOURCE = "SIMULATED";
    private static final String HEADER = "sample_version,sample_id,category,sku,condition,defect_group,simulated_deal_date,price_fen";
    public record Metadata(String sampleVersion, LocalDate asOf, String source) {}
    public record Sample(String version, String id, String category, String sku, String condition,
                         String defectGroup, LocalDate date, Long priceFen) {}
    private record Key(String version, String id) {}
    private final Metadata metadata;
    private Map<Key, Sample> samples = Map.of();

    @Autowired
    public MockPriceStore(ObjectMapper json) throws IOException {
        this(readMetadata(json));
        reload();
    }
    /** Only reload the packaged fixture; no caller-supplied path, rows or prices are accepted. */
    public synchronized Snapshot reload() throws IOException {
        try (var reader = new InputStreamReader(new ClassPathResource("mock-prices.csv").getInputStream(), StandardCharsets.UTF_8)) {
            importCsv(reader);
        }
        return snapshot();
    }
    private static Metadata readMetadata(ObjectMapper json) throws IOException {
        try (var stream = new ClassPathResource("mock-prices-metadata.json").getInputStream()) { return json.readValue(stream, Metadata.class); }
    }
    MockPriceStore(Metadata metadata) {
        if (metadata.asOf() == null || metadata.sampleVersion() == null || !SOURCE.equals(metadata.source()))
            throw new IllegalStateException("Invalid simulated sample metadata");
        this.metadata = metadata;
    }
    public Metadata metadata() { return metadata; }
    public synchronized List<Sample> samples() { return List.copyOf(samples.values()); }
    public record Snapshot(String sampleVersion, LocalDate asOf, String source, int count) {}
    public synchronized Snapshot snapshot() {
        return new Snapshot(metadata.sampleVersion(), metadata.asOf(), metadata.source(), samples.size());
    }

    /** Atomic, idempotent merge keyed by (version,id). Conflicting duplicate IDs fail closed. */
    synchronized void importCsv(Reader reader) throws IOException {
        var input = new BufferedReader(reader);
        if (!HEADER.equals(input.readLine())) throw new IllegalStateException("Invalid simulated CSV header");
        var next = new LinkedHashMap<>(samples);
        String line;
        while ((line = input.readLine()) != null) {
            if (line.isBlank()) continue;
            var c = line.split(",", -1);
            if (c.length != 8 || c[0].isBlank() || c[1].isBlank()) throw new IllegalStateException("Invalid simulated CSV row");
            Long fen = null;
            try { if (c[7].matches("[0-9]+")) fen = Long.valueOf(c[7]); } catch (NumberFormatException ignored) { /* invalid money excluded */ }
            var sample = new Sample(c[0], c[1], c[2], c[3], c[4], c[5], LocalDate.parse(c[6]), fen);
            var previous = next.putIfAbsent(new Key(c[0], c[1]), sample);
            if (previous != null && !previous.equals(sample)) throw new IllegalStateException("Conflicting simulated sample ID");
        }
        samples = Map.copyOf(next);
    }
}
