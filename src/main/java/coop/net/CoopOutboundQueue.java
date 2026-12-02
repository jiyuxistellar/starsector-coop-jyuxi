package coop.net;

import java.util.AbstractSequentialList;
import java.util.LinkedList;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.ToLongFunction;

/** Owns one peer's queue. JDK skeletal List preserves list equality and controlled iterator edits. */
final class CoopOutboundQueue<T> extends AbstractSequentialList<T> {
    private final LinkedList<T> messages = new LinkedList<>();
    private final TreeMap<Long, Integer> times = new TreeMap<>();
    private final ToLongFunction<T> sizeOf, timeOf;
    private long estimatedBytes;

    CoopOutboundQueue(ToLongFunction<T> sizeOf, ToLongFunction<T> timeOf) {
        this.sizeOf = Objects.requireNonNull(sizeOf, "sizeOf");
        this.timeOf = Objects.requireNonNull(timeOf, "timeOf");
    }

    @Override public int size() { return messages.size(); }
    @Override public ListIterator<T> listIterator(int index) {
        var cursor = messages.listIterator(index);
        return new ListIterator<>() {
            private boolean hasLast, lastWasNext;
            public boolean hasNext() { return cursor.hasNext(); }
            public boolean hasPrevious() { return cursor.hasPrevious(); }
            public int nextIndex() { return cursor.nextIndex(); }
            public int previousIndex() { return cursor.previousIndex(); }
            public T next() {
                var value=cursor.next(); hasLast=true; lastWasNext=true; return value;
            }
            public T previous() {
                var value=cursor.previous(); hasLast=true; lastWasNext=false; return value;
            }
            private T currentLast() {
                if (!hasLast) throw new IllegalStateException();
                // Another iterator may have replaced this node without a structural modification.
                // Revisit the node and restore the cursor in O(1), rather than searching by index.
                if (lastWasNext) {
                    var value=cursor.previous(); cursor.next(); return value;
                }
                var value=cursor.next(); cursor.previous(); return value;
            }
            public void remove() {
                var actual=currentLast(); cursor.remove(); removed(actual); hasLast=false; modCount++;
            }
            public void set(T message) {
                var actual=currentLast(); cursor.set(message); removed(actual); inserted(message);
            }
            public void add(T message) {
                cursor.add(message); inserted(message); hasLast=false; modCount++;
            }
        };
    }

    @Override public void clear() {
        messages.clear(); times.clear(); estimatedBytes = 0; modCount++;
    }

    long estimatedBytes() { return estimatedBytes; }
    long oldestAge(long now) { return times.isEmpty() ? 0 : Math.max(0, now-times.firstKey()); }

    private long estimate(T message) {
        return message == null ? 0 : sizeOf.applyAsLong(message);
    }
    private void inserted(T message) {
        estimatedBytes += estimate(message);
        if (message != null) times.merge(timeOf.applyAsLong(message),1,Integer::sum);
    }
    private void removed(T message) {
        estimatedBytes -= estimate(message);
        if (message != null) times.compute(timeOf.applyAsLong(message),(time,count)->count==1?null:count-1);
    }
    public void addFirst(T message) { add(0, message); }
    T peek() { return messages.peek(); }
    public T removeFirst() {
        if (isEmpty()) throw new NoSuchElementException();
        return remove(0);
    }
    public T removeLast() {
        if (isEmpty()) throw new NoSuchElementException();
        return remove(size()-1);
    }
}
