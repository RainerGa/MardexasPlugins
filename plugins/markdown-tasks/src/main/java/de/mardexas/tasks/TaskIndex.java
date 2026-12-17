package de.mardexas.tasks;

import de.richmarkdown.plugins.DocumentEventV2.TextDelta;
import de.richmarkdown.plugins.DocumentStructure.Paragraph;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.regex.Pattern;

final class TaskIndex {
    static final Pattern MARKER = Pattern.compile("^([ \\t]*)(?:(?:[-+*]|[0-9]+[.)])[ \\t]+)?\\[([ xX])\\](?:[ \\t]+|$)");
    private static final Pattern DATE = Pattern.compile("(?:^|\\s)@(\\d{4}-\\d{2}-\\d{2})(?=\\s|$)");
    private static final Pattern IMPORTANT = Pattern.compile("(?:^|\\s)#wichtig(?=\\s|$)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}]");
    final NavigableMap<Integer, Entry> entries = new TreeMap<>();
    private List<Item> visibleItems;

    record Task(int start, int end, int marker, int prefixEnd, int indent, boolean completed,
                String label, LocalDate deadline, boolean important, boolean empty) {
        Task shift(int distance) {
            return new Task(start + distance, end + distance, marker + distance, prefixEnd + distance,
                    indent, completed, label, deadline, important, empty);
        }
    }

    record Entry(Task task, int heading, String title) {
        Entry shift(int distance) { return task == null ? this : new Entry(task.shift(distance), 0, ""); }
    }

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
        var marker = MARKER.matcher(line);
        if (!marker.find()) return null;
        String body = line.substring(marker.end()).strip();
        var due = DATE.matcher(body);
        LocalDate deadline = null;
        if (due.find()) {
            try { deadline = LocalDate.parse(due.group(1)); }
            catch (DateTimeParseException ignored) { /* Leave an invalid date in the label. */ }
        }
        return new Task(start, end, start + marker.start(2), start + marker.end(),
                indentation * 4 + marker.group(1).replace("\t", "    ").length(),
                marker.group(2).charAt(0) != ' ', body.isBlank() ? "Leere Aufgabe" : label(body),
                deadline, IMPORTANT.matcher(body).find(), body.isBlank());
    }

    static String label(String text) {
        String clean = CONTROL.matcher(text).replaceAll(" ").strip();
        return clean.substring(0, clean.offsetByCodePoints(0, Math.min(160, clean.codePointCount(0, clean.length()))));
    }

    void reset(NavigableMap<Integer, Entry> updates) {
        entries.clear();
        entries.putAll(updates);
        visibleItems = null;
    }

    void update(int start, int oldEnd, int newEnd, NavigableMap<Integer, Entry> updates) {
        int distance = newEnd - oldEnd;
        if (distance == 0) {
            var affected = entries.subMap(start, true, oldEnd, false);
            if (affected.equals(updates)) return;
            affected.clear();
            entries.putAll(updates);
            visibleItems = null;
            return;
        }
        visibleItems = null;
        var tail = new TreeMap<>(entries.tailMap(oldEnd, true));
        entries.tailMap(start, true).clear();
        entries.putAll(updates);
        tail.forEach((offset, entry) -> entries.put(offset + distance, entry.shift(distance)));
    }

    List<Item> items() {
        if (visibleItems != null) return visibleItems;
        var result = new ArrayList<Item>();
        var section = new String[6];
        var parents = new ArrayDeque<Parent>();
        String group = "";
        for (var entry : entries.values()) {
            if (entry.task() == null) {
                flush(result, parents, Integer.MIN_VALUE);
                section[entry.heading() - 1] = entry.title();
                java.util.Arrays.fill(section, entry.heading(), section.length, null);
                group = String.join(" › ", java.util.Arrays.stream(section).filter(java.util.Objects::nonNull).toList());
                continue;
            }
            Task task = entry.task();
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
