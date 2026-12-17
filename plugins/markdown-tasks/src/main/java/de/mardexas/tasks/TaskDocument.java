package de.mardexas.tasks;

import de.richmarkdown.plugins.DocumentEventV2;
import de.richmarkdown.plugins.DocumentSlice;
import de.richmarkdown.plugins.DocumentStructure;
import de.richmarkdown.plugins.PluginContextV2;
import java.util.ConcurrentModificationException;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

final class TaskDocument {
    private static final int PAGE_SIZE = 256;
    private static final int MAX_SCAN_PAGES = 192;
    private static final int MAX_ENTRIES = 20_000;
    private static final int MAX_LINE = 4096;
    private static final int MAX_DOCUMENT = 16 * 1024 * 1024;
    private final PluginContextV2 host;
    final TaskIndex index = new TaskIndex();
    DocumentSlice header;
    boolean partial;

    TaskDocument(PluginContextV2 host) { this.host = host; }

    CompletionStage<Boolean> update(String id, DocumentEventV2 event) {
        return host.readDocumentRange(id, 0, 0).thenCompose(current -> {
            if (header != null && header.revision() == current.revision()) {
                boolean changed = header.readOnly() != current.readOnly();
                header = current;
                return CompletableFuture.completedFuture(changed);
            }
            if (current.totalLength() > MAX_DOCUMENT) {
                index.reset(java.util.Collections.emptyNavigableMap());
                partial = false;
                header = current;
                return CompletableFuture.completedFuture(true);
            }
            if (event != null && event.kind() == DocumentEventV2.Kind.CHANGED && event.revision() < current.revision()) {
                return CompletableFuture.completedFuture(false);
            }
            if (!partial && header != null && event != null && event.revision() == current.revision()
                    && event.baseRevision() == header.revision() && header.totalLength() <= MAX_DOCUMENT) {
                var change = TaskIndex.Change.merge(header.totalLength(), event.deltas(), current.totalLength());
                if (change != null && change.newEnd() - change.start() <= MAX_LINE) {
                    return updateWindow(current, change);
                }
            }
            return rebuild(current);
        });
    }

    boolean oversized() { return header.totalLength() > MAX_DOCUMENT; }

    private CompletionStage<Boolean> updateWindow(DocumentSlice current, TaskIndex.Change change) {
        int begin = Math.max(0, change.start() - MAX_LINE);
        int end = Math.min(current.totalLength(), change.newEnd() + MAX_LINE);
        return read(current, begin, end).thenCompose(slice -> {
            int left = slice.text().lastIndexOf('\n', change.start() - slice.start() - 1);
            int right = slice.text().indexOf('\n', change.newEnd() - slice.start());
            if ((left < 0 && slice.start() != 0)
                    || (right < 0 && slice.start() + slice.text().length() != current.totalLength())) {
                return rebuild(current);
            }
            int start = slice.start() + left + 1;
            int newEnd = right < 0 ? current.totalLength() : slice.start() + right + 1;
            int oldEnd = newEnd + header.totalLength() - current.totalLength();
            var updates = new TreeMap<Integer, TaskIndex.Entry>();
            return scan(current, start, newEnd, updates, MAX_SCAN_PAGES).thenApply(ignored -> {
                index.update(start, oldEnd, newEnd, updates);
                header = current;
                return true;
            });
        });
    }

    private CompletionStage<Boolean> rebuild(DocumentSlice current) {
        var updates = new TreeMap<Integer, TaskIndex.Entry>();
        return scan(current, 0, current.totalLength(), updates, MAX_SCAN_PAGES).thenApply(complete -> {
            partial = !complete;
            index.reset(updates);
            header = current;
            return true;
        });
    }

    private CompletionStage<Boolean> scan(DocumentSlice current, int start, int end,
            NavigableMap<Integer, TaskIndex.Entry> updates, int pagesLeft) {
        if (start >= end) return CompletableFuture.completedFuture(true);
        if (pagesLeft == 0 || updates.size() >= MAX_ENTRIES) return CompletableFuture.completedFuture(false);
        return host.readStructure(new DocumentStructure.Query(current.documentId(), current.revision(), start, PAGE_SIZE))
                .thenCompose(page -> extract(current, page, end, updates, 0)
                        .thenCompose(ignored -> page.hasMore() && page.nextStart() < end
                                ? scan(current, page.nextStart(), end, updates, pagesLeft - 1)
                                : CompletableFuture.completedFuture(true)));
    }

    private CompletionStage<Void> extract(DocumentSlice header, DocumentStructure page, int end,
            NavigableMap<Integer, TaskIndex.Entry> updates, int from) {
        var paragraphs = page.paragraphs();
        if (from >= paragraphs.size() || paragraphs.get(from).start() >= end) return CompletableFuture.completedFuture(null);
        int start = paragraphs.get(from).start();
        int limit = Math.min(end, start + DocumentSlice.MAX_TEXT_LENGTH);
        int last = from;
        while (last + 1 < paragraphs.size() && paragraphs.get(last + 1).start() < end
                && Math.min(paragraphs.get(last + 1).end(), paragraphs.get(last + 1).start() + MAX_LINE) <= limit) last++;
        final int next = last + 1;
        var lastParagraph = paragraphs.get(last);
        int readEnd = Math.min(end, Math.min(lastParagraph.end(), lastParagraph.start() + MAX_LINE));
        return read(header, start, readEnd).thenCompose(slice -> {
            for (int i = from; i < next; i++) {
                var paragraph = paragraphs.get(i);
                int localStart = paragraph.start() - slice.start();
                int localEnd = Math.min(slice.text().length(), paragraph.end() - slice.start());
                if (localStart < 0 || localStart >= localEnd) continue;
                String line = slice.text().substring(localStart, Math.min(localEnd, localStart + MAX_LINE));
                if (line.endsWith("\n")) line = line.substring(0, line.length() - 1);
                var entry = TaskIndex.entry(paragraph, line);
                if (entry != null) updates.put(paragraph.start(), entry);
            }
            return extract(header, page, end, updates, next);
        });
    }

    CompletionStage<DocumentSlice> read(DocumentSlice current, int start, int end) {
        return host.readDocumentRange(current.documentId(), start, end).exceptionallyCompose(error ->
                host.readDocumentRange(current.documentId(), start, Math.max(start, end - 1)).exceptionallyCompose(second ->
                        host.readDocumentRange(current.documentId(), Math.max(0, start - 1), Math.max(start, end - 1))))
                .thenApply(slice -> {
                    if (slice.revision() != current.revision()) throw new ConcurrentModificationException();
                    return slice;
                });
    }
}
