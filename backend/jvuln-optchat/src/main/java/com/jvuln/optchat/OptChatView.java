package com.jvuln.optchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.jvuln.util.Utf8Text;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** A tiling of the log. Oldest due siblings merge in batches from a high budget to half of it. */
final class OptChatView {
    final List<MemoryPart> parts = new ArrayList<>();
    boolean merging;

    int load(JsonNode saved, int total, Predicate<MemoryPart> built) {
        if (saved == null || !saved.path("parts").isArray()) return 0;
        List<MemoryPart> loaded = new ArrayList<>();
        long covered = 0;
        try {
            for (JsonNode pair : saved.path("parts")) {
                if (pair.size() != 2 || !pair.get(0).isIntegralNumber() || !pair.get(1).isIntegralNumber()) return 0;
                MemoryPart part = new MemoryPart(pair.get(0).asInt(), pair.get(1).asInt());
                if (part.start() != covered || part.end() > total
                        || (part.getLevel() > 0 && !built.test(part))) return 0;
                loaded.add(part);
                covered = part.end();
            }
        } catch (RuntimeException ignored) {
            return 0;
        }
        parts.addAll(loaded);
        merging = saved.path("merging").asBoolean();
        return (int) covered;
    }

    void push(int id) { parts.add(new MemoryPart(0, id)); }

    long size(ToIntFunction<MemoryPart> lineSize) {
        long result = Utf8Text.bytes("<chat>\n\n</chat>");
        for (MemoryPart part : parts) result += Utf8Text.bytes(part.label() + "|\n") + lineSize.applyAsInt(part);
        return result;
    }

    boolean fit(int total, int high, ToIntFunction<MemoryPart> lineSize, Predicate<MemoryPart> built) {
        int previous = parts.size();
        boolean previousBatch = merging;
        if (size(lineSize) > high) merging = true;
        int low = high / 2;
        while (merging && size(lineSize) > low) {
            int best = mostDue(total, built);
            if (best < 0) break;
            MemoryPart parent = parts.get(best).parent();
            parts.set(best, parent);
            parts.remove(best + 1);
        }
        if (size(lineSize) <= low) merging = false;
        return previous != parts.size() || previousBatch != merging;
    }

    private int mostDue(int total, Predicate<MemoryPart> built) {
        int best = -1;
        double due = Double.NEGATIVE_INFINITY;
        for (int i = 0; i + 1 < parts.size(); i++) {
            MemoryPart a = parts.get(i);
            MemoryPart b = parts.get(i + 1);
            if (a.getLevel() != b.getLevel() || (a.getIndex() & 1) != 0
                    || b.getIndex() != a.getIndex() + 1 || !built.test(a.parent())) continue;
            double age = (total - b.end() + 1) / (double) a.count();
            if (age > due) {
                best = i;
                due = age;
            }
        }
        return best;
    }

    OptChatView copy() {
        OptChatView result = new OptChatView();
        result.parts.addAll(parts);
        result.merging = merging;
        return result;
    }
}
