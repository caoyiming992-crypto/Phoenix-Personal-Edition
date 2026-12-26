package org.phoenixpersonal.gr.capture;

/** Worker-confined planar YUV420. Same full 64³ RGB evaluator and mix as the still. */
final class MotionPixels {
    private final int w,h,n;
    private final int rv,gu,gv,bu,yr,yg,yb,cb,cr,y0,ys,lumaScale;
    private final StillPixelGrade grade;
    private final SteadyCrop crop;
    // One clip, one colorimetry. Key by all three input bytes before conversion, with a nonzero tag.
    private final int[] mapped=new int[4*32768];

    // Memoize the most recent decoded planes only when an input fits the clip-local budget.
    private final byte[] lastInput,lastOutput;
    private boolean ready;

    MotionPixels(int w,int h,boolean hd,boolean full,boolean stabilize,StillPixelGrade grade) {
        this.w=w; this.h=h; this.n=w*h;
        this.grade=grade;
        boolean cache=!stabilize && n<=524288;
        lastInput=cache?new byte[n*3/2]:null;
        lastOutput=cache?new byte[n*3/2]:null;
        crop=stabilize ? new SteadyCrop(w,h) : null;
        double r=hd?.2126:.299, b=hd?.0722:.114, g=1-r-b;
        double l=full?1:219.0/255, c=full?1:224.0/255;
        y0=full?0:16;
        ys=fp(1/l);
        rv=fp(2*(1-r)/c); bu=fp(2*(1-b)/c);
        gu=fp(-2*b*(1-b)/g/c); gv=fp(-2*r*(1-r)/g/c);
        yr=fp(l*r); yg=fp(l*g); yb=fp(l*b);
        lumaScale=yr+yg+yb;
        cb=fp(c/(2*(1-b)*l)); cr=fp(c/(2*(1-r)*l));
    }
    private static int fp(double v) { return (int)Math.round(16384*v); }
    private static int clip(int v) { return v<0?0:Math.min(255,v); }

    void frame(byte[] yuv) {
        if(crop!=null) crop.apply(yuv);
        if(lastInput!=null) {
            if(ready && java.util.Arrays.equals(yuv,lastInput)) {
                System.arraycopy(lastOutput,0,yuv,0,yuv.length);
                return;
            }
            System.arraycopy(yuv,0,lastInput,0,yuv.length);
        }
        int uv=n;
        for(int y=0;y<h;y+=2) for(int x=0;x<w;x+=2,uv++) {
            int chroma=0x01000000 | (yuv[uv]&255)<<16 | (yuv[uv+n/4]&255)<<8;
            int origin=y*w+x;
            int sumB=0,sumR=0;
            for(int i=0;i<4;i++){
                int ix=origin+(i&1)+(i>>1)*w;
                int key=chroma | (yuv[ix]&255);
                int at=((key*0x9e3779b9)>>>17)<<2;
                if(mapped[at]!=key) {
                    int u=(key>>>16&255)-128, v=(key>>>8&255)-128;
                    int light=((key&255)-y0)*ys+8192;
                    int rgb=0xff000000 | clip((light+rv*v)>>14)<<16
                            | clip((light+gu*u+gv*v)>>14)<<8 | clip((light+bu*u)>>14);
                    int value=grade.pixel(rgb);
                    int r=value>>>16&255, g=value>>>8&255, b=value&255;
                    int out=yr*r+yg*g+yb*b;
                    mapped[at]=key;
                    mapped[at+1]=clip(y0+((out+8192)>>14));
                    // Retain unrounded contributions until all four pixels have been mixed.
                    mapped[at+2]=b*lumaScale-out;
                    mapped[at+3]=r*lumaScale-out;
                }
                if(i==0 && yuv[ix]==yuv[ix+1] && yuv[ix]==yuv[ix+w] && yuv[ix]==yuv[ix+w+1]){
                    yuv[ix]=yuv[ix+1]=yuv[ix+w]=yuv[ix+w+1]=(byte)mapped[at+1];
                    sumB=mapped[at+2]*4;
                    sumR=mapped[at+3]*4;
                    break;
                }
                yuv[ix]=(byte)mapped[at+1];
                sumB+=mapped[at+2];
                sumR+=mapped[at+3];
            }
            yuv[uv]=(byte)clip(128+(int)((sumB*(long)cb+(1L<<29))>>30));
            yuv[uv+n/4]=(byte)clip(128+(int)((sumR*(long)cr+(1L<<29))>>30));
        }
        if(lastOutput!=null) {
            System.arraycopy(yuv,0,lastOutput,0,yuv.length);
            ready=true;
        }
    }
}
