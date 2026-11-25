package com.jvuln.optchat;

/** A node at level l covers 2^l messages, starting at i * 2^l (OptChat's id+n). */
public final class MemoryPart implements Comparable<MemoryPart> {
    private final int level;
    private final int index;

    public MemoryPart(int level, int index) {
        if (level < 0 || level > 30 || index < 0) {
            throw new IllegalArgumentException("Invalid memory node");
        }
        this.level = level;
        this.index = index;
    }

    public int getLevel() { return level; }
    public int getIndex() { return index; }
    public long start() { return (long) index << level; }
    public long count() { return 1L << level; }
    public long end() { return start() + count(); }
    public String label() { return start() + "+" + count(); }
    public MemoryPart parent() { return new MemoryPart(level + 1, index / 2); }
    public MemoryPart sibling() { return new MemoryPart(level, index ^ 1); }
    public MemoryPart left() { return new MemoryPart(level - 1, index * 2); }
    public MemoryPart right() { return new MemoryPart(level - 1, index * 2 + 1); }

    @Override
    public int compareTo(MemoryPart other) {
        long boundary = level == 0 ? start() : end();
        long otherBoundary = other.level == 0 ? other.start() : other.end();
        int byEnd = Long.compare(boundary, otherBoundary);
        if (byEnd != 0) return byEnd;
        int byLevel = Integer.compare(other.level, level);
        return byLevel != 0 ? byLevel : Integer.compare(index, other.index);
    }

    @Override
    public boolean equals(Object value) {
        if (!(value instanceof MemoryPart)) return false;
        MemoryPart other = (MemoryPart) value;
        return level == other.level && index == other.index;
    }

    @Override
    public int hashCode() { return level * 31 + index; }
}
