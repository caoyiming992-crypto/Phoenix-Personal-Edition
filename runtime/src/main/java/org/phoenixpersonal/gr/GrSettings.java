package org.phoenixpersonal.gr;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import org.phoenixpersonal.gr.core.Profile;

final class GrSettings {
    private static final Object LOCK = new Object();
    private static final int MAGIC_V1 = 0x47525031;
    private final File file;

    static final class Snapshot {
        final Profile current;
        final Profile beforeRestore;

        Snapshot(Profile current, Profile beforeRestore) {
            this.current = current;
            this.beforeRestore = beforeRestore;
        }
    }

    GrSettings(File file) {
        this.file = file;
    }

    Snapshot load() throws IOException {
        synchronized (LOCK) {
            return read(file);
        }
    }

    private static Snapshot read(File source) throws IOException {
        try (DataInputStream input = new DataInputStream(new FileInputStream(source))) {
            if (input.readInt() != MAGIC_V1) throw new IOException("Unrecognized profile store");
            Profile current = Profile.parse(input.readUTF());
            Profile beforeRestore = input.readBoolean() ? Profile.parse(input.readUTF()) : null;
            if (input.read() != -1) throw new IOException("Unexpected data in profile store");
            return new Snapshot(current, beforeRestore);
        } catch (FileNotFoundException missing) {
            if (source.exists()) throw missing;
            return new Snapshot(Profile.defaults(), null);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Unreadable profile store", invalid);
        }
    }

    Snapshot update(Profile expected, Profile replacement, boolean restoring) throws IOException {
        synchronized (LOCK) {
            Snapshot previous = expect(expected);
            if (same(previous.current, replacement)) return previous;
            return write(new Snapshot(replacement, restoring ? previous.current : null));
        }
    }

    Snapshot undoRestore(Profile expected) throws IOException {
        synchronized (LOCK) {
            Snapshot previous = expect(expected);
            if (previous.beforeRestore == null) throw new IOException("There is no untouched restore to undo");
            return write(new Snapshot(previous.beforeRestore, null));
        }
    }

    private Snapshot expect(Profile expected) throws IOException {
        Snapshot previous = load();
        if (!same(previous.current, expected)) throw new IOException("Profile changed in another session");
        return previous;
    }

    private Snapshot write(Snapshot update) throws IOException {
        File staged = new File(file.getPath() + ".new");
        try {
            try (FileOutputStream raw = new FileOutputStream(staged);
                 DataOutputStream output = new DataOutputStream(raw)) {
                output.writeInt(MAGIC_V1);
                output.writeUTF(update.current.encode());
                output.writeBoolean(update.beforeRestore != null);
                if (update.beforeRestore != null) output.writeUTF(update.beforeRestore.encode());
                output.flush();
                raw.getFD().sync();
            }
            verify(read(staged), update);
            Files.move(staged.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if (staged.isFile()) staged.delete();
        }
        Snapshot actual = load();
        verify(actual, update);
        return actual;
    }

    private static void verify(Snapshot actual, Snapshot update) throws IOException {
        if (!same(actual.current, update.current) || !same(actual.beforeRestore, update.beforeRestore)) {
            throw new IOException("Profile commit failed read-back");
        }
    }

    private static boolean same(Profile first, Profile second) {
        return first == null ? second == null : second != null && first.encode().equals(second.encode());
    }
}
