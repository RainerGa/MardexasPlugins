package de.mardexas.tasks;

import de.richmarkdown.plugins.PluginContextV2;
import de.richmarkdown.plugins.PluginWorkspace.Operation;
import de.richmarkdown.plugins.PluginWorkspace.Request;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

final class ProjectTasks {
    private static final int MAX_FILE_BYTES = 262144;
    private static final int MAX_SCAN_BYTES = 16 * 1024 * 1024;
    private static final int MAX_TASKS = 10000;
    private static final String ROOT = "workspace";
    private final PluginContextV2 host;
    record Match(String path, TaskIndex.Task task, int line) { }
    record Results(List<Match> matches, boolean complete, int skipped) { }

    ProjectTasks(PluginContextV2 host) { this.host = host; }

    CompletionStage<Results> scan(String id) {
        return host.workspace(new Request(id, Operation.LIST_MARKDOWN, ROOT, "", "", 0)).thenCompose(list -> {
            List<String> paths = list.content().lines().toList();
            return scan(id, paths, 0, new ArrayList<>(), 0, 0, list.eof());
        });
    }

    private CompletionStage<Results> scan(String id, List<String> paths, int index, List<Match> results,
            int bytes, int skipped, boolean complete) {
        if (index >= paths.size() || bytes >= MAX_SCAN_BYTES || results.size() >= MAX_TASKS) {
            return CompletableFuture.completedFuture(new Results(List.copyOf(results), complete && index == paths.size(), skipped));
        }
        String path = paths.get(index);
        return read(id, path, new ByteArrayOutputStream()).handle((content, error) -> content)
                .thenCompose(content -> {
                    if (content == null) return scan(id, paths, index + 1, results, bytes, skipped + 1, complete);
                    try {
                        String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
                        collect(path, source, results);
                        return scan(id, paths, index + 1, results, bytes + content.length, skipped, complete);
                    } catch (java.nio.charset.CharacterCodingException invalid) {
                        return scan(id, paths, index + 1, results, bytes + content.length, skipped + 1, complete);
                    }
                });
    }

    private CompletionStage<byte[]> read(String id, String path, ByteArrayOutputStream buffer) {
        return host.workspace(new Request(id, Operation.READ_FILE, ROOT, path, "", buffer.size())).thenCompose(part -> {
            buffer.writeBytes(Base64.getDecoder().decode(part.content()));
            if (buffer.size() > MAX_FILE_BYTES) return CompletableFuture.completedFuture(null);
            return part.eof() ? CompletableFuture.completedFuture(buffer.toByteArray()) : read(id, path, buffer);
        });
    }

    static void collect(String path, String source, List<Match> results) {
        int position = 0;
        int lineNumber = 0;
        char fence = 0;
        int width = 0;
        boolean comment = false;
        // Find line boundaries directly. Ordinary prose needs neither a substring
        // nor a matcher. Keep the original logical offset convention for CRLF.
        int cr = source.indexOf('\r');
        for (int begin = 0; begin < source.length();) {
            int limit = cr < 0 ? source.length() : cr;
            int lf = source.indexOf('\n', begin, limit);
            int end = lf < 0 ? limit : lf;
            if (end == cr) cr = source.indexOf('\r', end + 1);
            lineNumber++;
            int first = begin;
            while (first < end && Character.isWhitespace(source.charAt(first))) first++;
            if (first < end) {
                char marker = source.charAt(first);
                int tail = first;
                if (marker == '`' || marker == '~') {
                    while (tail < end && source.charAt(tail) == marker) tail++;
                }
                int run = tail - first;
                if (fence != 0) {
                    if (marker == fence && run >= width && source.substring(tail, end).isBlank()) fence = 0;
                } else if (comment || marker == '<' && source.startsWith("<!--", first)) {
                    comment = source.indexOf("-->", first, end) < 0;
                } else if (run >= 3) {
                    fence = marker;
                    width = run;
                } else if (results.size() < MAX_TASKS && (marker == '[' || marker == '-' || marker == '*'
                        || marker == '+' || marker >= '0' && marker <= '9')) {
                    var task = TaskIndex.task(source.substring(begin, end), position, position + end - begin, 0);
                    if (task != null) results.add(new Match(path, task, lineNumber));
                }
            }
            position += end - begin + 1;
            begin = end + 1;
            if (begin < source.length() && source.charAt(end) == '\r' && source.charAt(begin) == '\n') begin++;
        }
    }

    CompletionStage<Void> open(String id, Match match) {
        return host.workspace(new Request(id, Operation.OPEN_PROJECT_MARKDOWN, ROOT, match.path(), "",
                match.line())).thenApply(ignored -> null);
    }
}
