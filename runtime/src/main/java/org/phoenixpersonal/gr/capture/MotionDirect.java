package org.phoenixpersonal.gr.capture;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.phoenixpersonal.gr.color.ColorRecipe;

/** One accepted motion task, before the OEM writer publishes. Never opens a media URI. */
public final class MotionDirect {
    static final int LIMIT=40*1024*1024;
    private static final AtomicBoolean busy=new AtomicBoolean();
    private final Context app;
    private final ColorRecipe recipe;
    private final boolean steady;
    private final Consumer<Throwable> fallback;

    public MotionDirect(Context app, ColorRecipe recipe, boolean steady, Consumer<Throwable> fallback) {
        this.app=app; this.recipe=recipe; this.steady=steady; this.fallback=fallback;
    }

    private byte[] select(byte[] source) {
        if(source.length>LIMIT || Looper.myLooper()==Looper.getMainLooper() || !busy.compareAndSet(false,true)){
            fallback.accept(new IOException("Unsupported size or busy saver"));
            return source;
        }
        try {
            long until=SystemClock.elapsedRealtime()+10000;
            byte[] result=MotionPhoto.grade(app,recipe,source,steady,LIMIT,s->{},until).jpeg;
            MotionCodec.temperature(app);
            if(SystemClock.elapsedRealtime()>=until) throw new IOException("Direct save time budget");
            return result;
        } catch(IOException | RuntimeException | LinkageError | OutOfMemoryError failure){
            fallback.accept(failure);
            return source;
        } finally {
            busy.set(false);
        }
    }

    // The immediate path reads the very same task.a.i on entry. Never edit its bytes in place.
    public boolean replace(Object task,Field storage,Field jpeg) throws IllegalAccessException {
        Object owner=storage.get(task);
        byte[] source=(byte[])jpeg.get(owner);
        byte[] chosen=select(source);
        if(chosen==source) return false;
        if(storage.get(task)!=owner || jpeg.get(owner)!=source) {
            fallback.accept(new IOException("Motion task changed"));
            return false;
        }
        jpeg.set(owner,chosen);
        return true;
    }

    /** The deferred EXIF composer writes the full envelope here. Only its caller flushes/closes. */
    public final class Deferred extends OutputStream {
        private final OutputStream sink;
        private byte[] buffer;
        private int count;
        public Deferred(OutputStream sink,int estimate) {
            this.sink=sink;
            buffer=new byte[Math.max(8192,Math.min(estimate, LIMIT))];
        }
        @Override public void write(int b) throws IOException {
            if(reserve(1)) buffer[count++]=(byte)b; else sink.write(b);
        }
        @Override public void write(byte[] part,int offset,int length) throws IOException {
            if(!reserve(length)) { sink.write(part,offset,length); return; }
            System.arraycopy(part,offset,buffer,count,length);
            count+=length;
        }
        private boolean reserve(int add) throws IOException {
            if(buffer==null) return false;
            if(add<=buffer.length-count) return true;
            if(add<=LIMIT-count) {
                try {
                    buffer=Arrays.copyOf(buffer,Math.min(LIMIT,Math.max(count+add,buffer.length*2)));
                    return true;
                } catch(OutOfMemoryError low) { fallback.accept(low); }
            } else fallback.accept(new IOException("Large motion stream"));
            // A large OEM stream is relayed once, including its original prefix.
            sink.write(buffer,0,count);
            buffer=null;
            return false;
        }
        public boolean finish() throws IOException {
            if(buffer==null) return false;
            byte[] original;
            try { original=count==buffer.length ? buffer : Arrays.copyOf(buffer,count); }
            catch(OutOfMemoryError low) {
                fallback.accept(low);
                sink.write(buffer,0,count);
                buffer=null;
                return false;
            }
            buffer=null;
            byte[] chosen=select(original);
            // An output error belongs to the OEM writer. Never append a second stream on error.
            sink.write(chosen);
            return chosen!=original;
        }
    }
}
