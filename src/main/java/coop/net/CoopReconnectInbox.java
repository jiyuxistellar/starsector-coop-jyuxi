package coop.net;

import java.util.ArrayList;
import java.util.List;

/** One owned FIFO with a per-slot index over selected controls. The owner supplies its lock.
 * A node stores its value once; either removal route unlinks that same node in constant time.
 * Extraction work is bounded by caller budgets, not by the size of the campaign backlog.
 * This does not introduce a new total-memory bound or discard accepted campaign events. */
final class CoopReconnectInbox<E> {
    private static final class Bucket<E> { Node<E> first, last; int size; }
    private static final class Node<E> {
        final E value;
        Node<E> previous, next, controlPrevious, controlNext;
        Bucket<E> bucket;
        Node(E value) { this.value = java.util.Objects.requireNonNull(value); }
    }
    private Node<E> first, last;
    private int size, nextSlot;
    private final List<Bucket<E>> controls;
    private final long[] generations;

    CoopReconnectInbox(int slots) {
        if (slots < 1) throw new IllegalArgumentException("slots");
        generations = new long[slots]; controls = new ArrayList<>(slots);
        for (int i = 0; i < slots; i++) controls.add(new Bucket<>());
    }
    static boolean isControl(CoopMessages.Type type) {
        return type == CoopMessages.Type.SESSION_RESUME_REQUEST
                || type == CoopMessages.Type.SESSION_RESUME_ACCEPT
                || type == CoopMessages.Type.SESSION_RESUME_REJECT
                || type == CoopMessages.Type.LOBBY_CHALLENGE;
    }
    void connection(int slot, long generation) {
        if (generations[slot] == generation) return;
        generations[slot] = generation;
        // Retain old FIFO nodes, but retire their index. Their old bucket stays owned by those
        // nodes until normal removal; it cannot unlink anything from this new socket's bucket.
        controls.set(slot, new Bucket<>());
    }
    void add(int slot, E value, boolean selected) { insert(slot, value, selected, false); }
    void addFirst(int slot, E value, boolean selected) { insert(slot, value, selected, true); }
    private void insert(int slot, E value, boolean selected, boolean head) {
        Bucket<E> bucket = controls.get(slot); // validate before mutating
        Node<E> node = new Node<>(value);
        if (head) {
            node.next = first; if (first == null) last = node; else first.previous = node; first = node;
        } else {
            node.previous = last; if (last == null) first = node; else last.next = node; last = node;
        }
        size++;
        if (!selected) return;
        node.bucket = bucket;
        if (head) {
            node.controlNext = bucket.first;
            if (bucket.first == null) bucket.last = node; else bucket.first.controlPrevious = node;
            bucket.first = node;
        } else {
            node.controlPrevious = bucket.last;
            if (bucket.last == null) bucket.first = node; else bucket.last.controlNext = node;
            bucket.last = node;
        }
        bucket.size++;
    }
    E pollLast() { return last == null ? null : remove(last); }
    E poll() { return first == null ? null : remove(first); }
    E pollControl() { return pollControl(slot -> true); }
    E pollControl(java.util.function.IntPredicate allowed) {
        for (int i = 0; i < controls.size(); i++) {
            int slot = nextSlot; nextSlot = (nextSlot + 1) % controls.size();
            if (!allowed.test(slot)) continue;
            Node<E> node = controls.get(slot).first;
            if (node != null) return remove(node);
        }
        return null;
    }
    private E remove(Node<E> node) {
        if (node.previous == null) first = node.next; else node.previous.next = node.next;
        if (node.next == null) last = node.previous; else node.next.previous = node.previous;
        if (node.bucket != null) {
            Bucket<E> bucket = node.bucket;
            if (node.controlPrevious == null) bucket.first = node.controlNext; else node.controlPrevious.controlNext = node.controlNext;
            if (node.controlNext == null) bucket.last = node.controlPrevious; else node.controlNext.controlPrevious = node.controlPrevious;
            bucket.size--;
        }
        size--;
        return node.value;
    }
    /** Non-destructive inspection by the FIFO owner. Does not rotate priority or extract a node. */
    E firstMatching(java.util.function.Predicate<E> test) {
        for (Node<E> n=first;n!=null;n=n.next) if(test.test(n.value))return n.value;
        return null;
    }
    int size() { return size; }
    int controlSize(int slot) { return controls.get(slot).size; }
    void clear() {
        first = last = null; size = nextSlot = 0;
        for (int i = 0; i < controls.size(); i++) controls.set(i, new Bucket<>());
        java.util.Arrays.fill(generations, 0L);
    }
}
