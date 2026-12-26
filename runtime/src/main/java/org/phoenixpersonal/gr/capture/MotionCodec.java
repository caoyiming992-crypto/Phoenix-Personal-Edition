package org.phoenixpersonal.gr.capture;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.ImageFormat;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.BatteryManager;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;
import static android.media.MediaFormat.*;

/** Isolated copy worker. Never acquires a camera surface or changes an OEM codec. */
final class MotionCodec {
    private static final int FLEX = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;
    private static final int MAX_CLIP = 24*1024*1024;
    private final Context app;
    private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    private final List<Long> videoPts=new ArrayList<>(), audioPts=new ArrayList<>();
    private final List<Long> audioChecksums=new ArrayList<>();
    private final MediaExtractor input=new MediaExtractor(), sound=new MediaExtractor();
    private final ByteBuffer audioBuffer=ByteBuffer.allocateDirect(128*1024);
    private MediaCodec decoder,encoder;
    private MediaMuxer mux;
    private int w,h,rotation,standard,range,videoTrack=-1,audioTrack=-1;
    private boolean muxStarted,encoded;
    private long progress;
    private byte[] planes;
    private MotionPixels pixels;

    private final long deadline;
    private byte[] chromaRow;

    MotionCodec(Context context,long deadline) { app=context; this.deadline=deadline; }

    private static final class Source extends MediaDataSource {
        final byte[] bytes;
        final int offset;
        Source(byte[] bytes,int offset) { this.bytes=bytes; this.offset=offset; }
        public long getSize() { return bytes.length-offset; }
        public int readAt(long pos,byte[] buffer,int start,int count) {
            if(count==0) return 0;
            if(pos<0 || pos>=getSize()) return -1;
            int size=(int)Math.min(count,getSize()-pos);
            System.arraycopy(bytes,offset+(int)pos,buffer,start,size);
            return size;
        }
        public void close() {}
    }

    private static void require(boolean ok,String why) throws IOException {
        if(!ok) throw new IOException(why);
    }

    static void temperature(Context context) throws IOException {
        PowerManager power=context.getSystemService(PowerManager.class);
        if(power!=null && power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE)
            throw new IOException("Thermal hold");
        Intent battery=context.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        require(battery!=null && battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,420)<420,"Battery hold");
    }

    byte[] render(MotionEnvelope photo,StillPixelGrade look,boolean steady) throws IOException {
        try {
            input.setDataSource(new Source(photo.source,photo.video));
            int video=-1, audio=-1;
            require(input.getTrackCount()<=2,"Extra motion tracks");
            for(int i=0;i<input.getTrackCount();i++){
                String mime=input.getTrackFormat(i).getString(KEY_MIME);
                if(MIMETYPE_AUDIO_AAC.equals(mime) && audio<0) audio=i;
                else if((MIMETYPE_VIDEO_AVC.equals(mime)||MIMETYPE_VIDEO_HEVC.equals(mime)) && video<0) video=i;
                else throw new IOException("Unsupported motion stream");
            }
            require(video>=0,"No motion video");
            input.selectTrack(video);
            MediaFormat source=input.getTrackFormat(video);
            w=source.getInteger(KEY_WIDTH); h=source.getInteger(KEY_HEIGHT);
            long duration=source.getLong(KEY_DURATION);
            require(w>=160 && h>=160 && ((w|h)&1)==0 && (long)w*h<=2304000 &&
                    duration>0 && duration<=6000000L && photo.coverUs<=duration+100000,"Unsupported dimensions or duration");
            int transfer=source.getInteger(KEY_COLOR_TRANSFER,COLOR_TRANSFER_SDR_VIDEO);
            require(transfer==COLOR_TRANSFER_SDR_VIDEO && !source.containsKey(KEY_HDR_STATIC_INFO)
                    && !source.containsKey(KEY_HDR10_PLUS_INFO),"Non SDR clip");
            rotation=source.getInteger(KEY_ROTATION,0);
            source.setInteger(KEY_ROTATION,0);
            source.setInteger(KEY_COLOR_FORMAT,FLEX);
            planes=new byte[w*h*3/2];
            chromaRow=new byte[w-1];
            File temp=File.createTempFile("gr-motion-",".mp4",app.getCacheDir());
            try(ParcelFileDescriptor.AutoCloseInputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(
                    ParcelFileDescriptor.open(temp,ParcelFileDescriptor.MODE_READ_WRITE))) {
                require(temp.delete(),"Cannot unlink temporary clip");
                mux=new MediaMuxer(stream.getFD(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                mux.setOrientationHint(rotation);
                if(audio>=0) {
                    sound.setDataSource(new Source(photo.source,photo.video));
                    sound.selectTrack(audio);
                    audioTrack=mux.addTrack(sound.getTrackFormat(audio));
                }
                decoder=MediaCodec.createDecoderByType(source.getString(KEY_MIME));
                decoder.configure(source,null,null,0);
                decoder.start();
                transcode(source,look,steady);
                require(muxStarted && !videoPts.isEmpty(),"Empty video");
                if(audioTrack>=0) transferSound(sound,true);
                mux.stop();
                mux.release(); mux=null;
                long length=stream.getChannel().size();
                require(length>0 && length<=MAX_CLIP,"Oversize video");
                stream.getChannel().position(0);
                byte[] bytes=new byte[(int)length];
                new java.io.DataInputStream(stream).readFully(bytes);
                verify(bytes);
                return bytes;
            } finally { if(temp.exists()) temp.delete(); }
        } finally {
            try { if(decoder!=null) decoder.release(); }
            finally {
                try { if(encoder!=null) encoder.release(); }
                finally {
                    try { if(mux!=null) mux.release(); }
                    finally { input.release(); sound.release(); }
                }
            }
        }
    }

    private void prepareEncoder(MediaFormat src,MediaFormat actual,StillPixelGrade look,boolean steady) throws IOException {
        standard=actual.getInteger(KEY_COLOR_STANDARD,src.getInteger(KEY_COLOR_STANDARD,0));
        range=actual.getInteger(KEY_COLOR_RANGE,src.getInteger(KEY_COLOR_RANGE,0));
        require((standard==COLOR_STANDARD_BT709 || standard==COLOR_STANDARD_BT601_NTSC || standard==COLOR_STANDARD_BT601_PAL)
                && (range==COLOR_RANGE_FULL || range==COLOR_RANGE_LIMITED)
                && actual.getInteger(KEY_COLOR_TRANSFER,COLOR_TRANSFER_SDR_VIDEO)==COLOR_TRANSFER_SDR_VIDEO,"Unknown decoded colorimetry " + standard + "/" + range + "/" + actual.getInteger(KEY_COLOR_TRANSFER,0)
                        + " source " + src.getInteger(KEY_COLOR_STANDARD,0) + "/" + src.getInteger(KEY_COLOR_RANGE,0)
                        + "/" + src.getInteger(KEY_COLOR_TRANSFER,0));
        pixels=new MotionPixels(w,h,standard==COLOR_STANDARD_BT709,range==COLOR_RANGE_FULL,steady,look);
        MediaFormat out=MediaFormat.createVideoFormat(MIMETYPE_VIDEO_AVC,w,h);
        int fps=src.getInteger(KEY_FRAME_RATE,30);
        require(fps>0 && fps<=60,"Unsupported nominal rate");
        out.setInteger(KEY_COLOR_FORMAT,FLEX);
        out.setInteger(KEY_COLOR_STANDARD,standard); out.setInteger(KEY_COLOR_RANGE,range);
        out.setInteger(KEY_COLOR_TRANSFER,COLOR_TRANSFER_SDR_VIDEO);
        out.setInteger(KEY_FRAME_RATE,fps); out.setInteger(KEY_I_FRAME_INTERVAL,1);
        out.setInteger(KEY_MAX_B_FRAMES,0);
        out.setInteger(KEY_BIT_RATE,Math.max(src.getInteger(KEY_BIT_RATE,0),Math.max(4000000,w*h*fps/4)));
        encoder=MediaCodec.createEncoderByType(MIMETYPE_VIDEO_AVC);
        encoder.configure(out,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
        encoder.start();
    }

    private void transcode(MediaFormat src,StillPixelGrade look,boolean steady) throws IOException {
        boolean sent=false,done=false;
        int frames=0;
        MediaCodec.BufferInfo decoded=new MediaCodec.BufferInfo();
        progress=SystemClock.elapsedRealtime();
        while(!done) {
            checkProgress();
            // Fill available decoder slots before blocking on reordered output.
            while(!sent) {
                int slot=decoder.dequeueInputBuffer(0);
                if(slot<0) break;
                long pts=input.getSampleTime();
                sent=pts<0;
                int size=sent ? 0 : input.readSampleData(decoder.getInputBuffer(slot),0);
                require(sent || (size>0 && videoPts.size()<240 && (input.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)==0),
                        "Invalid video sample");
                decoder.queueInputBuffer(slot,0,size,sent?0:pts,sent?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
                if(!sent) { videoPts.add(pts); input.advance(); }
            }
            int slot=decoder.dequeueOutputBuffer(decoded,4000);
            if(slot<0) { checkProgress(); continue; }
            done=(decoded.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
            long pts=decoded.presentationTimeUs;
            boolean frame=decoded.size>0 && (decoded.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0;
            try {
                if(frame) {
                    if(encoder==null) prepareEncoder(src,decoder.getOutputFormat(slot),look,steady);
                    try(Image image=decoder.getOutputImage(slot)) { transfer(image,false); }
                }
            } finally { decoder.releaseOutputBuffer(slot,false); }
            if(frame) {
                if(++frames%30==0) temperature(app);
                pixels.frame(planes);
                int in=nextInput();
                try(Image image=encoder.getInputImage(in)) { transfer(image,true); }
                encoder.queueInputBuffer(in,0,planes.length,pts,0);
                progress=SystemClock.elapsedRealtime();
                while(drain(0)) { /* drain all ready samples before requesting more input */ }
            }
        }
        require(encoder!=null,"No decoded frames");
        encoder.queueInputBuffer(nextInput(),0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        while(!encoded) { drain(8000); checkProgress(); }
    }

    private void checkProgress() throws IOException {
        long now=SystemClock.elapsedRealtime();
        require(now<deadline,"Direct save time budget");
        require(now-progress<5000,"Codec stalled");
    }
    private int nextInput() throws IOException {
        int slot;
        while((slot=encoder.dequeueInputBuffer(4000))<0){ drain(4000); checkProgress(); }
        return slot;
    }
    private boolean drain(long wait) throws IOException {
        int out=encoder.dequeueOutputBuffer(info,wait);
        if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
            videoTrack=mux.addTrack(encoder.getOutputFormat());
            mux.start(); muxStarted=true;
            return true;
        }
        if(out<0) return false;
        try {
            if(info.size>0 && (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0) {
                require(muxStarted,"Missing codec format");
                mux.writeSampleData(videoTrack,encoder.getOutputBuffer(out),info);
            }
            encoded=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
            progress=SystemClock.elapsedRealtime();
        } finally { encoder.releaseOutputBuffer(out,false); }
        return !encoded;
    }

    private void transfer(Image image,boolean write) throws IOException {
        require(image!=null && image.getFormat()==ImageFormat.YUV_420_888,"Unmapped YUV image");
        android.graphics.Rect rect=image.getCropRect();
        require(rect.width()==w && rect.height()==h && ((rect.top|rect.left)&1)==0,"Unexpected YUV crop");
        int i=0, plane=0;
        for(Image.Plane p:image.getPlanes()){
            int sub=plane++==0?1:2;
            ByteBuffer buffer=p.getBuffer();
            int step=p.getPixelStride(), start=buffer.position()+(rect.top/sub)*p.getRowStride()+(rect.left/sub)*step;
            int stride=p.getRowStride();
            if(step==1 && stride==w/sub) {
                int size=stride*(h/sub);
                buffer.position(start);
                if(write) buffer.put(planes,i,size); else buffer.get(planes,i,size);
                i+=size;
                continue;
            }
            for(int y=0;y<h/sub;y++) {
                int row=start+y*stride;
                if(step==1) {
                    buffer.position(row);
                    if(write) buffer.put(planes,i,w/sub); else buffer.get(planes,i,w/sub);
                    i+=w/sub;
                } else if(step==2 && sub==2) {
                    // The two views can alias (NV12/NV21). Copy only the valid span, preserving
                    // the other channel including when the last row has no trailing padding.
                    buffer.position(row);
                    buffer.get(chromaRow);
                    if(write) {
                        for(int x=0;x<w;x+=2) chromaRow[x]=planes[i++];
                        buffer.position(row);
                        buffer.put(chromaRow);
                    } else {
                        for(int x=0;x<w;x+=2) planes[i++]=chromaRow[x];
                    }
                } else for(int x=0;x<w/sub;x++) {
                    if(write) buffer.put(row+x*step,planes[i++]); else planes[i++]=buffer.get(row+x*step);
                }
            }
        }
        require(i==planes.length,"Incomplete YUV planes");
    }

    private void transferSound(MediaExtractor track,boolean write) throws IOException {
        CRC32 crc=new CRC32();
        int index=0;
        // AAC priming may start before t=0. Only the extractor can signal end of stream.
        while(track.getSampleTrackIndex()>=0) {
            long pts=track.getSampleTime();
            audioBuffer.clear();
            int size=track.readSampleData(audioBuffer,0);
            require(size>0 && index<1024 && (track.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)==0,"Invalid audio");
            audioBuffer.position(0); audioBuffer.limit(size);
            crc.reset(); crc.update(audioBuffer); audioBuffer.rewind();
            if(write) {
                audioPts.add(pts); audioChecksums.add(crc.getValue());
                info.set(0,size,pts,0);
                mux.writeSampleData(audioTrack,audioBuffer,info);
            } else require(index<audioPts.size() && Math.abs(pts-audioPts.get(index))<=1000 &&
                    crc.getValue()==audioChecksums.get(index),"Audio drift packet " + index + " pts=" + pts + " original=" + (index<audioPts.size()?audioPts.get(index):null));
            track.advance(); index++;
        }
        require(index>0 && index==audioPts.size(),"Audio packet count " + index + "/" + audioPts.size());
    }

    private void verify(byte[] clip) throws IOException {
        MediaExtractor check=new MediaExtractor();
        try {
            check.setDataSource(new Source(clip,0));
            require(check.getTrackCount()==(audioTrack<0?1:2),"Track count");
            int video=MIMETYPE_VIDEO_AVC.equals(check.getTrackFormat(0).getString(KEY_MIME))?0:1;
            MediaFormat format=check.getTrackFormat(video);
            require(MIMETYPE_VIDEO_AVC.equals(format.getString(KEY_MIME)) && format.getInteger(KEY_WIDTH)==w
                    && format.getInteger(KEY_HEIGHT)==h && format.getInteger(KEY_ROTATION,0)==rotation
                    && format.getInteger(KEY_COLOR_STANDARD,standard)==standard && format.getInteger(KEY_COLOR_RANGE,range)==range,
                    "Video metadata changed");
            check.selectTrack(video);
            Collections.sort(videoPts);
            int i=0;
            while(check.getSampleTime()>=0){
                require(i<videoPts.size() && Math.abs(check.getSampleTime()-videoPts.get(i))<=1000,"Video PTS drift at "+i);
                i++;
                check.advance();
            }
            require(i==videoPts.size(),"Video frame count");
            if(audioTrack>=0) {
                MediaExtractor samples=new MediaExtractor();
                try {
                    samples.setDataSource(new Source(clip,0));
                    samples.selectTrack(1-video);
                    transferSound(samples,false);
                } finally { samples.release(); }
            }
        } finally { check.release(); }
    }
}
