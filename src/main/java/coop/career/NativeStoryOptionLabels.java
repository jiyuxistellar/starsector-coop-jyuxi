package coop.career;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Default Knight Errant labels. Native option IDs and their order come from the schema. */
final class NativeStoryOptionLabels {
    private static final String RESOURCE = "/data/config/coop_native_knight_labels.tsv";
    private static final Set<String> KNIGHT_OPTIONS = Set.copyOf(NativeKnightOptions.OPTIONS);

    private NativeStoryOptionLabels() {}

    static Map<String, String> knightDefaults() {
        var source = NativeStoryOptionLabels.class.getResourceAsStream(RESOURCE);
        if (source == null) throw new IllegalStateException("Missing task labels: " + RESOURCE);
        try (var reader = new BufferedReader(new InputStreamReader(source, StandardCharsets.UTF_8.newDecoder()))) {
            return readKnightDefaults(reader);
        } catch (IOException e) {
            throw new IllegalStateException("Could not load task labels: " + RESOURCE, e);
        }
    }

    static Map<String, String> readKnightDefaults(BufferedReader reader) throws IOException {
        var labels = new HashMap<String, String>();
        String line;
        while ((line = reader.readLine()) != null) {
            String[] fields = line.split("\t", -1);
            if (fields.length != 2 || !KNIGHT_OPTIONS.contains(fields[0]))
                throw new IllegalArgumentException("Unknown or malformed Knight Errant option: " + line);
            String label = CareerBoard.word(fields[1], 320);
            if (labels.putIfAbsent(fields[0], label) != null)
                throw new IllegalArgumentException("Duplicate Knight Errant option: " + fields[0]);
        }
        if (!labels.keySet().equals(KNIGHT_OPTIONS)) throw new IllegalArgumentException("Missing Knight Errant option labels");
        return Map.copyOf(labels);
    }
}
