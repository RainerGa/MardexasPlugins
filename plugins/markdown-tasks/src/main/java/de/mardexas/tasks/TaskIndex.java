package de.mardexas.tasks;

import de.richmarkdown.plugins.DocumentEventV2.TextDelta;
import de.richmarkdown.plugins.DocumentStructure.Paragraph;
import de.richmarkdown.plugins.TextEdit;
import java.time.LocalDate;
import java.time.DateTimeException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.regex.Pattern;

final class TaskIndex {
    static final Pattern MARKER = Pattern.compile("^([ \\t]*)(?:(?:[-+*]|[0-9]+[.)])[ \\t]+)?\\[([ xX])\\](?:[ \\t]+|$)");
    private static final Pattern DATE = Pattern.compile("(?:^|\\s)@(\\d{4}-\\d{2}-\\d{2})(?=\\s|$)");
    private static final Pattern IMPORTANT = Pattern.compile("(?:^|\\s)#wichtig(?=\\s|$)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}]");
    // A row owns its current offset. The parsed entry stays immutable, including
    // while a previous view is still handling an action against its revision.
    private static final class Row {
        int offset;
        final Entry entry;
        Row(int offset, Entry entry) {
            this.offset = offset;
            this.entry = entry;
        }
        Task task() {
            Task task = entry.task();
            return task == null || task.start() == offset ? task : task.shift(offset - task.start());
        }
    }

    private final ArrayList<Row> rows = new ArrayList<>();
    private List<Item> visibleItems;

    record Task(int start, int end, int marker, int prefixEnd, int indent, boolean completed,
                String label, LocalDate deadline, boolean important, boolean empty) {
        Task shift(int distance) {
            return new Task(start + distance, end + distance, marker + distance, prefixEnd + distance,
                    indent, completed, label, deadline, important, empty);
        }
    }

    record Entry(Task task, int heading, String title) {}

    record Item(Task task, String section, int children, int completeChildren) {
        String title() {
            return task.label() + (children == 0 ? "" : " (" + completeChildren + "/" + children + ")");
        }
    }

    record Change(int start, int oldEnd, int newEnd) {
        static Change merge(int previousLength, List<TextDelta> deltas, int newLength) {
            int length = previousLength;
            int first = previousLength;
            int tail = previousLength;
            for (var delta : deltas) {
                if (delta.start() > length || delta.removedLength() > length - delta.start()) return null;
                first = Math.min(first, delta.start());
                tail = Math.min(tail, length - delta.start() - delta.removedLength());
                length += delta.insertedLength() - delta.removedLength();
            }
            return length != newLength || deltas.isEmpty() ? null : new Change(first, previousLength - tail, length - tail);
        }
    }

    static Entry entry(Paragraph paragraph, String line) {
        if (paragraph.codeBlock() || paragraph.tableRows() != 0) return null;
        if (paragraph.headingLevel() > 0) {
            return new Entry(null, paragraph.headingLevel(), label(line.strip()));
        }
        var task = task(line, paragraph.start(), paragraph.end(), paragraph.indentation());
        return task == null ? null : new Entry(task, 0, "");
    }

    static Task task(String line, int start, int end, int indentation) {
        if (line.indexOf('[') < 0) return null;
        var marker = MARKER.matcher(line);
        if (!marker.find()) return null;
        String body = line.substring(marker.end()).strip();
        var due = due(line);
        int indent = indentation * 4;
        for (int i = 0; i < marker.end(1); i++) indent += line.charAt(i) == '\t' ? 4 : 1;
        return new Task(start, end, start + marker.start(2), start + marker.end(), indent,
                line.charAt(marker.start(2)) != ' ', body.isEmpty() ? "Leere Aufgabe" : label(body),
                due == null ? null : due.date(), body.indexOf('#') >= 0 && IMPORTANT.matcher(body).find(), body.isEmpty());
    }

    private record Due(LocalDate date, int start, int end) {}

    private static Due due(String line) {
        if (line.indexOf('@') < 0) return null;
        var match = DATE.matcher(line);
        while (match.find()) {
            // DATE already verified the fixed-width ASCII fields. LocalDate checks the calendar.
            int start = match.start(1);
            try {
                var date = LocalDate.of(Integer.parseInt(line, start, start + 4, 10),
                        Integer.parseInt(line, start + 5, start + 7, 10),
                        Integer.parseInt(line, start + 8, start + 10, 10));
                return new Due(date, start - 1, match.end());
            } catch (DateTimeException ignored) { /* Keep invalid dates as ordinary text. */ }
        }
        return null;
    }

    static TextEdit deadlineEdit(Task task, String line, LocalDate date) {
        int base = task.start();
        var due = due(line);
        if (due == null) {
            int end = Math.max(task.prefixEnd() - base, line.stripTrailing().length());
            String separator = end > 0 && Character.isWhitespace(line.charAt(end - 1)) ? "" : " ";
            return new TextEdit(base + end, base + end, separator + "@" + date);
        }
        int start = due.start();
        int end = due.end();
        if (date == null) {
            if (base + start > task.prefixEnd() && line.charAt(start - 1) == ' ') start--;
            else if (end < line.length() && line.charAt(end) == ' ') end++;
        }
        return new TextEdit(base + start, base + end, date == null ? "" : "@" + date);
    }

    static String label(String text) {
        // The usual case is a short plain label. Keep the Unicode-aware fallback
        // for formatting controls, supplementary characters and truncation.
        if (text.length() <= 160) {
            int i = 0;
            while (i < text.length() && text.charAt(i) >= ' ' && text.charAt(i) < 127) i++;
            if (i == text.length()) return text.strip();
        }
        String clean = CONTROL.matcher(text).replaceAll(" ").strip();
        return clean.substring(0, clean.offsetByCodePoints(0, Math.min(160, clean.codePointCount(0, clean.length()))));
    }

    void reset(NavigableMap<Integer, Entry> updates) {
        rows.clear();
        updates.forEach((offset, entry) -> rows.add(new Row(offset, entry)));
        visibleItems = null;
    }

    private int lowerBound(int position) {
        int low = 0, high = rows.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (rows.get(mid).offset < position) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    Task lookup(int position, boolean exact) {
        int i = lowerBound(position);
        if (i < rows.size() && rows.get(i).offset == position) return rows.get(i).task();
        return exact || i == 0 ? null : rows.get(i - 1).task();
    }

    List<Task> around(int caret) {
        int split = lowerBound(caret);
        var before = new ArrayList<Task>();
        int i = split;
        while (i > 0 && before.size() < 96) {
            Task task = rows.get(--i).task();
            if (task != null) before.add(task);
        }
        var after = new ArrayList<Task>();
        for (int j = split; j < rows.size() && before.size() + after.size() < 256; j++) {
            Task task = rows.get(j).task();
            if (task != null) after.add(task);
        }
        while (after.isEmpty() && i > 0 && before.size() < 256) {
            Task task = rows.get(--i).task();
            if (task != null) before.add(task);
        }
        var result = new ArrayList<>(before.reversed());
        result.addAll(after);
        return result;
    }

    void update(int start, int oldEnd, int newEnd, NavigableMap<Integer, Entry> updates) {
        int distance = newEnd - oldEnd;
        int from = lowerBound(start);
        int tail = lowerBound(oldEnd);
        if (from == tail && updates.isEmpty()) {
            if (distance == 0 || tail == rows.size()) return;
            // No structural change. Section titles and descendant counts survive.
            if (visibleItems != null) {
                var shifted = new ArrayList<>(visibleItems);
                for (int i = shifted.size() - 1; i >= 0; i--) {
                    Item item = shifted.get(i);
                    if (item.task().start() < oldEnd) break;
                    shifted.set(i, new Item(item.task().shift(distance), item.section(),
                            item.children(), item.completeChildren()));
                }
                visibleItems = List.copyOf(shifted);
            }
        } else {
            visibleItems = null;
        }
        if (distance != 0) {
            for (int i = tail; i < rows.size(); i++) rows.get(i).offset += distance;
        }
        if (from < tail) rows.subList(from, tail).clear();
        if (!updates.isEmpty()) {
            var replacement = new ArrayList<Row>(updates.size());
            updates.forEach((offset, entry) -> replacement.add(new Row(offset, entry)));
            rows.addAll(from, replacement);
        }
    }

    List<Item> items() {
        if (visibleItems != null) return visibleItems;
        var result = new ArrayList<Item>();
        var section = new String[6];
        var parents = new ArrayDeque<Parent>();
        String group = "";
        for (var row : rows) {
            Entry entry = row.entry;
            if (entry.task() == null) {
                flush(result, parents, Integer.MIN_VALUE);
                section[entry.heading() - 1] = entry.title();
                java.util.Arrays.fill(section, entry.heading(), section.length, null);
                group = String.join(" › ", java.util.Arrays.stream(section).filter(java.util.Objects::nonNull).toList());
                continue;
            }
            Task task = row.task();
            flush(result, parents, task.indent());
            for (Parent parent : parents) {
                parent.children++;
                if (task.completed()) parent.completed++;
            }
            parents.push(new Parent(task, group, result.size()));
            result.add(null);
        }
        flush(result, parents, Integer.MIN_VALUE);
        visibleItems = List.copyOf(result);
        return visibleItems;
    }

    private static void flush(List<Item> items, ArrayDeque<Parent> parents, int indent) {
        while (!parents.isEmpty() && parents.peek().task.indent() >= indent) {
            Parent parent = parents.pop();
            items.set(parent.index, new Item(parent.task, parent.section, parent.children, parent.completed));
        }
    }

    private static final class Parent {
        final Task task;
        final String section;
        final int index;
        int children;
        int completed;

        Parent(Task task, String section, int index) {
            this.task = task;
            this.section = section;
            this.index = index;
        }
    }
}
