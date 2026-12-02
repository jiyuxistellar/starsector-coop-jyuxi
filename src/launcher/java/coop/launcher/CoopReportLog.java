package coop.launcher;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Copies the log as it exists at export time without retaining the whole file in memory. */
final class CoopReportLog {
    private static final String HEADER = "(?:authorization|cookie|set-cookie)";
    private static final String FIELD = "[\"']?(?:coop\\.password|password|pw|access[_-]?token|token|csrf|session(?:[_-]?(?:id|token))?|cookie)[\"']?";
    private static final String VALUE = "(?:\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|[^\\s,;&]+)";
    private static final String REDACTED = "[REDACTED]";

    private static final Pattern INVITE = Pattern.compile("(?i)coop(?:://|%3a%2f%2f|%253a%252f%252f)[^\\s\"'<>]+");
    private static final Pattern QUERY = Pattern.compile("(?i)([?&](?:pw|password|token)=)[^&\\s\"'<>]+");
    private static final Pattern ENCODED_QUERY = Pattern.compile("(?i)((?:%3f|%26)(?:pw|password|token)%3d)[^\\s\"'<>]+");
    private static final Pattern HEADERS = Pattern.compile("(?i)(" + HEADER + "\\s*[:=]\\s*)[^\\r\\n]+");
    private static final Pattern FIELDS = Pattern.compile("(?i)(" + FIELD + "\\s*[:=]\\s*)" + VALUE);
    private static final Pattern FIELD_AT_END = Pattern.compile("(?i)(?:(" + HEADER + ")|" + FIELD + ")\\s*+([:=])?\\s*+\\z");
    private static final Pattern CONTINUED_VALUE = Pattern.compile("^(\\s*)" + VALUE);

    private final String password;
    private final List<String> passwordLines;

    CoopReportLog(String password) {
        this.password = password;
        this.passwordLines = password.lines().filter(line -> !line.isEmpty()).distinct().toList();
    }

    String redact(String text) {
        return redactFields(password.isEmpty() ? text : text.replace(password, REDACTED));
    }

    private static String redactFields(String text) {
        text = INVITE.matcher(text).replaceAll("[REDACTED-INVITE]");
        text = QUERY.matcher(text).replaceAll("$1" + REDACTED);
        text = ENCODED_QUERY.matcher(text).replaceAll("$1" + REDACTED);
        text = HEADERS.matcher(text).replaceAll("$1" + REDACTED);
        return FIELDS.matcher(text).replaceAll("$1" + REDACTED);
    }

    record Range(long size, long endByte) {
        String json(String entry) {
            return "{\"entry\":" + JSONObject.quote(entry) + ",\"size\":" + size
                    + ",\"startByte\":0,\"endByte\":" + endByte + ",\"truncated\":" + (endByte < size) + "}";
        }
    }

    static String formatRanges(List<String> ranges) {
        return "{\"byteRangesBeforeRedaction\":true,\"files\":[" + String.join(",", ranges) + "]}";
    }

    /** Returns null for an absent or unreadable source before writing any archive entry. */
    Range pack(ZipOutputStream zip, String entry, Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        FileChannel channel;
        try {
            channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException unavailable) {
            return null;
        }
        try (channel) {
            long size = channel.size();
            var source = new SnapshotInput(Channels.newInputStream(channel), size);
            var reader = new BufferedReader(new InputStreamReader(source, StandardCharsets.UTF_8));
            var writer = new BufferedWriter(new OutputStreamWriter(zip, StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry(entry));
            copyLines(reader, writer);
            writer.flush();
            zip.closeEntry();
            return new Range(size, size - source.remaining);
        }
    }

    private record PendingField(boolean header, boolean hasDelimiter) { }

    private void copyLines(BufferedReader reader, BufferedWriter writer) throws IOException {
        PendingField pending = null;
        String line;
        while ((line = reader.readLine()) != null) {
            if (pending != null && !line.isBlank()) {
                String withoutLeadingSpace = line.stripLeading();
                int valueAt = 0;
                if (!pending.hasDelimiter()) {
                    char first = withoutLeadingSpace.charAt(0);
                    if (first == ':' || first == '=') {
                        valueAt = line.length() - withoutLeadingSpace.length() + 1;
                        pending = new PendingField(pending.header(), true);
                    } else {
                        pending = null;
                    }
                }
                if (pending != null && !line.substring(valueAt).isBlank()) {
                    String value = line.substring(valueAt);
                    line = line.substring(0, valueAt) + (pending.header()
                            ? value.substring(0, value.length() - value.stripLeading().length()) + REDACTED
                            : CONTINUED_VALUE.matcher(value).replaceFirst("$1" + REDACTED));
                    pending = null;
                }
            }

            // Room passwords normally occupy one line. For a multiline value, also hide each
            // non-empty part so no piece is exposed when the log is streamed one line at a time.
            for (String part : passwordLines) line = line.replace(part, REDACTED);
            line = redactFields(line);
            var trailing = FIELD_AT_END.matcher(line);
            if (trailing.find()) pending = new PendingField(trailing.group(1) != null, trailing.group(2) != null);
            writer.write(line);
            writer.write('\n');
        }
    }

    private static final class SnapshotInput extends FilterInputStream {
        private long remaining;

        SnapshotInput(InputStream input, long size) {
            super(input);
            remaining = size;
        }

        @Override
        public int read() throws IOException {
            if (remaining == 0) return -1;
            int value = in.read();
            if (value >= 0) remaining--;
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining == 0) return -1;
            int count = in.read(buffer, offset, (int) Math.min(length, remaining));
            if (count > 0) remaining -= count;
            return count;
        }
    }
}
