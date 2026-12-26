/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.mardexas.tasks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.TreeMap;
import perf.Probe;

public final class TasksProbe {
    public static void main(String[] args) {
        int n = Integer.parseInt(args[0]);
        var index = new TaskIndex();
        var entries = new TreeMap<Integer, TaskIndex.Entry>();
        for (int i = 1; i <= n; i++) {
            int at = i * 32;
            entries.put(at, new TaskIndex.Entry(TaskIndex.task("- [ ] task", at, at + 10, 0), 0, ""));
        }
        index.reset(entries);
        var original = index.items();
        for (int at : new int[]{0, (n / 2) * 32 + 12, (n - 1) * 32 + 12}) {
            Probe.measure("shift_" + n + "_" + at, () -> {
                index.update(at, at + 1, at + 2, Collections.emptyNavigableMap());
                int last = index.items().getLast().task().start();
                index.update(at, at + 2, at + 1, Collections.emptyNavigableMap());
                return last - index.items().getLast().task().start();
            }, delta -> Probe.require(delta == 1 && index.items().size() == n));
            Probe.require(index.items().equals(original));
        }
        String file = ("ordinary line\n".repeat(9) + "- [ ] work @2026-01-01\n").repeat(100);
        Probe.measure("collect", () -> {
            var results = new ArrayList<ProjectTasks.Match>();
            ProjectTasks.collect("file.md", file, results);
            return results;
        }, list -> Probe.require(list.size() == 100 && list.getLast().line() == 1000
                && list.getLast().task().deadline().getYear() == 2026));
    }
}
