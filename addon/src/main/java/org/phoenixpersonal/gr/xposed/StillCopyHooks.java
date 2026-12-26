package org.phoenixpersonal.gr.xposed;

import android.app.Application;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.CameraCharacteristics;
import android.net.Uri;
import android.util.Log;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import org.phoenixpersonal.gr.capture.MotionDirect;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.phoenixpersonal.gr.capture.AddonPhotoCopy;
import org.phoenixpersonal.gr.capture.CameraPaletteHost;
import org.phoenixpersonal.gr.capture.PreviewRevisions;
import org.phoenixpersonal.gr.palette.CameraDiagnostics;
import org.phoenixpersonal.gr.runtime.CameraPaletteRuntime;

/** Shutter and copy receipts are observers. Only an opted-in live shot can stage one OEM output. */
final class StillCopyHooks {
    private DirectWriter writer;
    private final Application app;
    private final ClassLoader loader;
    private final RegisteredStill<Shot> shots = new RegisteredStill<>();

    private StillCopyHooks(Application app, ClassLoader loader) { this.app = app; this.loader = loader; }

    static void install(Application app, ClassLoader loader) {
        List<XC_MethodHook.Unhook> hooks = new ArrayList<>();
        try {
            new StillCopyHooks(app, loader).bind(hooks);
            AddonPhotoCopy.hooksReady();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            CameraDiagnostics.error(CameraDiagnostics.Stage.HOOK, "copy_observer", failure, 0);
            for (XC_MethodHook.Unhook hook : hooks) hook.unhook();
            Log.w("PhoenixStillCopy", "Optional copy observer unavailable", failure);
        }
    }

    private static final class Shot {
        final PreviewRevisions.Request look;
        final int quality, motion;
        boolean tagSeen, original;
        Shot(PreviewRevisions.Request look, int quality, int motion) { this.look = look; this.quality = quality; this.motion = motion; }
    }

    private static final class Dispatch {
        final Object camera, parameters;
        final Shot shot;
        boolean claimed;
        Dispatch(Object camera, Object parameters, Shot shot) {
            this.camera = camera; this.parameters = parameters; this.shot = shot;
        }
    }

    private static final class Save {
        final Shot shot;
        final Object saver;
        final String name;
        Uri uri;
        boolean ambiguous, waiting;
        MotionDirect direct;
        Object task;
        Save(Shot shot, Object saver, String path) {
            this.shot = shot; this.saver = saver; this.name = new File(path).getName();
        }
    }

    private static final class FinalOutput {
        final Object owner, task;
        final Shot shot;
        final byte[] plane;
        boolean filled, forwarded;
        FinalOutput(Object owner, Object task, Shot shot, byte[] plane) {
            this.owner = owner; this.task = task; this.shot = shot; this.plane = plane;
        }
    }

    /** Scope values are per invocation and nested calls cannot borrow the outer capture. */
    private abstract static class During<T> extends XC_MethodHook {
        private final ThreadLocal<List<T>> stack = new ThreadLocal<>();
        abstract T enter(MethodHookParam p) throws ReflectiveOperationException;
        void leave(MethodHookParam p, T value) {}
        T current() {
            List<T> values = stack.get();
            return values == null || values.isEmpty() ? null : values.get(values.size()-1);
        }
        @Override protected void beforeHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
            List<T> values = stack.get();
            if (values == null) { values = new ArrayList<>(1); stack.set(values); }
            int index = values.size();
            values.add(null);
            values.set(index, enter(p));
        }
        @Override protected void afterHookedMethod(MethodHookParam p) {
            List<T> values = stack.get();
            if (values == null || values.isEmpty()) return;
            T value = values.remove(values.size()-1);
            if (values.isEmpty()) stack.remove();
            if (value != null) leave(p, value);
        }
    }

    private Class<?> type(String name) throws ClassNotFoundException { return Class.forName(name, false, loader); }
    private Field field(String owner, String name, Class<?> type) throws ReflectiveOperationException {
        Field f = type(owner).getDeclaredField(name);
        if (f.getType() != type) throw new NoSuchFieldException(owner + "." + name);
        f.setAccessible(true);
        return f;
    }
    private Method method(String owner, String name, Class<?> result, Class<?>... args) throws ReflectiveOperationException {
        return LiveCameraHooks.nativeMethod(loader, owner, name, result, args);
    }

    /** Bound only to the known saver shapes. Stream staging stays inside the accepted save call. */
    private final class DirectWriter {
        final Field holder = field("Rh.r","a",type("Rh.z"));
        final Field jpeg = field("Rh.z","i",byte[].class);
        final Field pipeline = field("Rh.r","n",type("p7.e"));
        final Field deferred = field("p7.e","b",ArrayList.class);
        final Field recipient = field("Nf.b","a",Object.class);
        final Class<?> composer = type("p7.c");

        DirectWriter(During<Save> saving, List<XC_MethodHook.Unhook> hooks) throws ReflectiveOperationException {
            hooks.add(XposedBridge.hookMethod(method("Nf.b","d",void.class,OutputStream.class),
                    new During<MotionDirect.Deferred>() {
                @Override MotionDirect.Deferred enter(MethodHookParam p) throws IllegalAccessException {
                    Save save=saving.current();
                    if(save==null || !save.waiting || recipient.get(p.thisObject)!=save.task) return null;
                    save.waiting=false;
                    byte[] cover=(byte[])jpeg.get(holder.get(save.task));
                    try {
                        MotionDirect.Deferred stream=save.direct.new Deferred((OutputStream)p.args[0],cover==null?8192:cover.length);
                        p.args[0]=stream;
                        return stream;
                    } catch(OutOfMemoryError low) {
                        directFailure(save.shot,low);
                        return null;
                    }
                }
                @Override void leave(MethodHookParam p, MotionDirect.Deferred stream) {
                    if(p.hasThrowable()) return;
                    try {
                        if(stream.finish()) CameraDiagnostics.record(CameraDiagnostics.Stage.MOTION,"direct_stream");
                    } catch(IOException | RuntimeException | OutOfMemoryError failure) {
                        p.setThrowable(failure);
                    }
                }
            }));
        }
        void start(Save save,Object task) throws IllegalAccessException {
            Object pipe=pipeline.get(task);
            List<?> pending=pipe==null ? null : (List<?>)deferred.get(pipe);
            Shot shot=save.shot;
            save.direct=new MotionDirect(app,shot.look.recipe,shot.motion==4,failure -> directFailure(shot,failure));
            if(pending==null || pending.isEmpty()) {
                if(save.direct.replace(task,holder,jpeg))
                    CameraDiagnostics.record(CameraDiagnostics.Stage.MOTION,"direct_payload");
            } else if(pending.size()==1 && composer.isInstance(pending.get(0))) {
                save.task=task;
                save.waiting=true;
            } else CameraPaletteHost.captureUnavailable(shot.look,"unsupported deferred writer");
        }
    }
    private static void directFailure(Shot shot,Throwable error) {
        CameraDiagnostics.error(CameraDiagnostics.Stage.MOTION,"direct_original",error,0);
        CameraPaletteHost.captureUnavailable(shot.look,"direct save: "+error.getClass().getSimpleName());
    }

    private void bind(List<XC_MethodHook.Unhook> hooks) throws ReflectiveOperationException {
        Class<?> camera = type("j9.D0"), module = type("j9.a$j"), task = type("Rh.r");
        Class<?> shot = type("j9.M0"), saver = type("k7.i"), params = type("j9.H1");
        for (Class<?> key : new Class<?>[]{shot, task}) {
            if (key.getMethod("equals", Object.class).getDeclaringClass() != Object.class
                    || key.getMethod("hashCode").getDeclaringClass() != Object.class)
                throw new IllegalStateException("Shot keys require reference identity");
        }
        Field currentParams = field("j9.D0","m0",params), shotParams = field("j9.E0","T",params);
        Field shotCamera = field("j9.O0","b",camera), mode = field("j9.E0","V",int.class);
        Field controller = field("j9.D0","F",type("j9.h0")), settings = field("j9.h0","a",type("j9.i0"));
        Field format = field("j9.i0","X",int.class), target = field("j9.i0","a1",int.class);
        String mivi = "com.xiaomi.camera.mivi.MIVISDKConfig";
        Method miviInstance = method(mivi,"getInstance",type(mivi)), direct = method(mivi,"isSupportMIVI3OutputJpeg",boolean.class);
        String tag = "com.xiaomi.camera.mivi.filter.MIVIRenderTag";
        Field filterId = field(tag,"mFilterId",int.class), none = field("i3.b","N",int.class);
        Class<?> listener = type("j9.E0$a");
        Field listenerShot = field("j9.E0$a","a",type("j9.E0"));
        Field activeTask = field("j9.E0","C",task);
        String result = "com.xiaomi.camera.mivi.qcom.bean.ResultOutputData";
        Class<?> plane = type(result + "$OutputData");
        Method output = method(result,"getOutputData",java.lang.reflect.Array.newInstance(plane,0).getClass());
        Method returned = method(result,"getParallelTaskData",task), raw = method(result,"isUltraRawType",boolean.class);
        Field planeFormat = field(result + "$OutputData","format",int.class);
        Field planeBytes = field(result + "$OutputData","data",byte[].class);
        Method live = method("Rh.r","p",boolean.class);
        Field details = field("Rh.r","j",type("Rh.y")), intent = field("Rh.y","p",boolean.class);
        Field storage = field("Rh.r","k",type("Rh.A")), path = field("Rh.A","g",String.class);
        Field callback = field("Rh.A","l",Object.class);

        During<Dispatch> accepted = new During<Dispatch>() {
            @Override Dispatch enter(MethodHookParam p) throws IllegalAccessException {
                int selected = AddonPhotoCopy.qualityAtShutter();
                int motion = AddonPhotoCopy.motionAtShutter();
                if (selected < 0 && motion == 0) return null;
                // CameraPaletteRuntime checks keyguard and the owning session together before dispatch.
                Object owner = p.args[0], h1 = currentParams.get(p.thisObject);
                if (h1 == null) return null;
                PreviewRevisions.Request look = motion == 0 ? null : CameraPaletteHost.freezeBoundForCopy(owner,true);
                if (look != null) {
                    if (!look.dynamic || !CameraPaletteRuntime.livePhoto(owner,look.session)
                            || motion != AddonPhotoCopy.motionAtShutter()) return null;
                    return new Dispatch(p.thisObject,h1,new Shot(look,1,motion));
                }
                if (selected < 0) return null;
                look = CameraPaletteHost.freezeBoundForCopy(owner);
                if (look == null || !look.dynamic || !CameraPaletteRuntime.ordinaryStill(owner, look.session)) return null;
                return new Dispatch(p.thisObject,h1,new Shot(look,look.recipe.copyQuality(selected),0));
            }
            @Override void leave(MethodHookParam p, Dispatch d) {
                if (!p.hasThrowable() && !d.claimed) CameraPaletteHost.captureUnavailable(d.shot.look,"deferred or non-M0 capture");
            }
        };
        hooks.add(XposedBridge.hookMethod(method("j9.D0","r1",void.class,module,saver,type("qh.a")),accepted));
        During<Shot> building = new During<Shot>() {
            @Override Shot enter(MethodHookParam p) throws ReflectiveOperationException {
                Dispatch d = accepted.current();
                if (d == null || d.claimed || shotCamera.get(p.thisObject) != d.camera
                        || shotParams.get(p.thisObject) != d.parameters || mode.getInt(p.thisObject) != 0xa3) return null;
                Object state = settings.get(controller.get(d.camera));
                if (format.getInt(state) != 256 || target.getInt(state) == 0x14
                        || !Boolean.TRUE.equals(direct.invoke(miviInstance.invoke(null)))) return null;
                d.claimed = true;
                return d.shot;
            }
            @Override void leave(MethodHookParam p, Shot s) {
                if (!p.hasThrowable() && p.getResult() != null && s.original) shots.requested(p.thisObject,s);
                else CameraPaletteHost.captureUnavailable(s.look,"unconfirmed original request");
            }
        };
        hooks.add(XposedBridge.hookMethod(method("j9.M0","U",CaptureRequest.Builder.class),building));
        hooks.add(XposedBridge.hookMethod(type(tag).getDeclaredConstructor(int.class,int.class,int.class,int.class,float.class,boolean.class),
            new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                    Shot s = building.current();
                    if (s == null) return;
                    s.original = !s.tagSeen && !p.hasThrowable() && filterId.getInt(p.thisObject) == none.getInt(null);
                    s.tagSeen = true;
                }
            }));
        String manager = "com.xiaomi.camera.mivi.MIVICaptureManager";
        hooks.add(XposedBridge.hookMethod(method(manager,"addAll",void.class,long.class,String.class,task,
                type(manager+"$FinalPictureListener"),String.class),new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (!listener.isInstance(p.args[3])) return;
                Object owner = listenerShot.get(p.args[3]);
                if (p.args[2] != null && activeTask.get(owner) == p.args[2]) shots.register(owner,p.args[2]);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable()) shots.cancel(p.args[2]);
            }
        }));
        During<FinalOutput> finalizing = new During<FinalOutput>() {
            @Override FinalOutput enter(MethodHookParam p) throws ReflectiveOperationException {
                if (!shots.hasRequest(p.thisObject)) return null;
                Object out = p.args[0], t = returned.invoke(out);
                Shot s = shots.registered(p.thisObject, t);
                if (s == null) {
                    shots.finished(p.thisObject,t,false);
                    return null;
                }
                Object[] planes = (Object[]) output.invoke(out);
                boolean jpeg = !Boolean.TRUE.equals(raw.invoke(out)) && Boolean.TRUE.equals(live.invoke(t)) == (s.motion != 0)
                        && !intent.getBoolean(details.get(t)) && planes != null && planes.length == 1
                        && planes[0] != null && planeFormat.getInt(planes[0]) == 256;
                return new FinalOutput(p.thisObject,t,s,jpeg ? (byte[])planeBytes.get(planes[0]) : null);
            }
            @Override void leave(MethodHookParam p, FinalOutput f) {
                boolean accepted = !p.hasThrowable() && f.forwarded;
                Runnable receipt = shots.finished(f.owner,f.task,accepted);
                if (receipt != null) receipt.run();
                if (!accepted) CameraPaletteHost.captureUnavailable(f.shot.look,"native JPEG abandoned, unsupported or failed");
            }
        };
        hooks.add(XposedBridge.hookMethod(method("j9.M0","O",void.class,type(result)),finalizing));
        hooks.add(XposedBridge.hookMethod(method("Rh.r","q",void.class,int.class,byte[].class),new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                FinalOutput f = finalizing.current();
                if (f != null && f.task == p.thisObject && !p.hasThrowable() && (int)p.args[0] == 0
                        && f.plane != null && f.plane == p.args[1]) f.filled = true;
            }
        }));
        hooks.add(XposedBridge.hookMethod(method("j9.E0","L",void.class,task,CaptureResult.class,CameraCharacteristics.class,String.class),
            new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                FinalOutput f = finalizing.current();
                if (f != null && f.filled && f.owner == p.thisObject && f.task == p.args[0])
                    shots.forwarded(f.owner,f.task);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                FinalOutput f = finalizing.current();
                if (f != null && f.filled && f.owner == p.thisObject && f.task == p.args[0])
                    f.forwarded = !p.hasThrowable();
            }
        }));
        During<Save> saving = new During<Save>() {
            @Override Save enter(MethodHookParam p) throws IllegalAccessException {
                Object t = p.args[0];
                Shot s = shots.beginSave(t);
                if (s == null) return null;
                Object store = storage.get(t), owner = callback.get(store);
                String file = (String)path.get(store);
                if (file == null || !saver.isInstance(owner)) {
                    CameraPaletteHost.captureUnavailable(s.look,"missing OEM storage callback");
                    return null;
                }
                Save save=new Save(s,owner,file);
                if(s.motion>=3) {
                    if(!shots.takeDirect(t) || writer==null || android.os.Looper.myLooper()==android.os.Looper.getMainLooper()) {
                        CameraPaletteHost.captureUnavailable(s.look,"unconfirmed motion or no worker");
                        return null;
                    }
                    try { writer.start(save,t); }
                    catch(IllegalAccessException | RuntimeException | LinkageError failure) { directFailure(s,failure); }
                }
                return save;
            }
            @Override void leave(MethodHookParam p, Save save) {
                if (save.shot.motion>=3) {
                    if(save.waiting) CameraPaletteHost.captureUnavailable(save.shot.look,"unmatched deferred writer");
                    return;
                }
                if (!p.hasThrowable() && !save.ambiguous && save.uri != null) {
                    PreviewRevisions.Request look = save.shot.look;
                    int quality = save.shot.quality;
                    Uri uri = save.uri;
                    String name = save.name;
                    int motion = save.shot.motion;
                    Runnable receipt = shots.published(p.args[0], () -> AddonPhotoCopy.enqueue(app,look,quality,uri,name,motion));
                    if (receipt != null) receipt.run();
                } else {
                    shots.cancel(p.args[0]);
                    CameraPaletteHost.captureUnavailable(save.shot.look,"no unique final media receipt");
                }
            }
        };
        try { writer=new DirectWriter(saving,hooks); }
        catch(ReflectiveOperationException | RuntimeException | LinkageError failure) {
            CameraDiagnostics.error(CameraDiagnostics.Stage.MOTION,"direct_original",failure,0);
        }
        hooks.add(XposedBridge.hookMethod(method("s7.d","a",void.class,task),saving));
        hooks.add(XposedBridge.hookMethod(method("k7.i","o",void.class,Uri.class,boolean.class,String.class,int.class,boolean.class),
            new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Save save = saving.current();
                    if (save == null || p.hasThrowable() || save.saver != p.thisObject || p.args[0] == null) return;
                    Uri uri = (Uri)p.args[0];
                    if (save.uri != null && !save.uri.equals(uri)) save.ambiguous = true;
                    save.uri = uri;
                }
            }));
    }
}
