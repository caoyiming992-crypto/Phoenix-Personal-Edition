package org.phoenixpersonal.gr.xposed;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Frozen M0 and Rh.r use Object equality. Dropped OEM tasks retain no capture buffers. */
final class RegisteredStill<T> {
    private static final class Entry<T> {
        final T value;
        WeakReference<Object> task;
        boolean forwarded, accepted, saving;
        Runnable receipt;
        Entry(T value) { this.value = value; }
    }
    private final WeakHashMap<Object, Entry<T>> requests = new WeakHashMap<>();
    private final WeakHashMap<Object, Entry<T>> tasks = new WeakHashMap<>();

    synchronized void requested(Object owner, T look) { requests.put(owner, new Entry<>(look)); }

    synchronized void register(Object owner, Object task) {
        Entry<T> entry = requests.get(owner);
        if (entry == null || task == null) return;
        if (entry.task != null) {
            if (entry.task.get() != task) {
                tasks.remove(entry.task.get());
                requests.remove(owner);
            }
            return;
        }
        Entry<T> other = tasks.get(task);
        if (other != null && other != entry) {
            tasks.remove(task);
            requests.remove(owner);
            return;
        }
        entry.task = new WeakReference<>(task);
        tasks.put(task, entry);
    }

    synchronized void cancel(Object task) { tasks.remove(task); }

    synchronized boolean hasRequest(Object owner) { return requests.containsKey(owner); }

    synchronized T registered(Object owner, Object task) {
        Entry<T> entry = requests.get(owner);
        return entry != null && entry.task != null && entry.task.get() == task && tasks.get(task) == entry
                ? entry.value : null;
    }

    synchronized void forwarded(Object owner, Object task) {
        if (registered(owner, task) != null) tasks.get(task).forwarded = true;
    }

    synchronized Runnable finished(Object owner, Object task, boolean success) {
        Entry<T> entry = requests.remove(owner);
        if (entry == null || entry.task == null) return null;
        Object bound = entry.task.get();
        if (bound == null || tasks.get(bound) != entry) return null;
        if (!success || bound != task || !entry.forwarded) {
            tasks.remove(bound);
            return null;
        }
        entry.accepted = true;
        if (entry.receipt == null) return null;
        tasks.remove(bound);
        return entry.receipt;
    }

    synchronized T beginSave(Object task) {
        Entry<T> entry = tasks.get(task);
        if (entry == null || !entry.forwarded || entry.saving) return null;
        entry.saving = true;
        return entry.value;
    }

    // Direct output must be decided before the writer starts. A late confirmation cannot be used.
    synchronized boolean takeDirect(Object task) {
        Entry<T> entry = tasks.remove(task);
        return entry != null && entry.saving && entry.accepted && entry.receipt == null;
    }

    synchronized Runnable published(Object task, Runnable receipt) {
        Entry<T> entry = tasks.get(task);
        if (entry == null || !entry.saving || entry.receipt != null) return null;
        if (!entry.accepted) {
            entry.receipt = receipt;
            return null;
        }
        tasks.remove(task);
        return receipt;
    }
}
