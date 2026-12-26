package org.phoenixpersonal.gr.capture;

/** Optional short-clip correction. Estimate translation and small roll from original luma, never accumulate warped frames. */
final class SteadyCrop {
    private final int width,height,radius;
    private final byte[] current,previous;
    private final int[] points=new int[384], offset=new int[384];
    private boolean first=true;
    private double sx,sy,roll;

    SteadyCrop(int width,int height) {
        this.width=width; this.height=height;
        radius=Math.max(4, Math.min(width,height)/24);
        previous=new byte[width*height];
        current=new byte[width*height*3/2];
    }
    void apply(byte[] frame) {
        if(!first) estimate(frame);
        first=false;
        System.arraycopy(frame,0,previous,0,previous.length);
        System.arraycopy(frame,0,current,0,frame.length);
        warp(frame,0,width,height,sx,sy);
        warp(frame,width*height,width/2,height/2,sx*.5,sy*.5);
        warp(frame,width*height*5/4,width/2,height/2,sx*.5,sy*.5);
    }
    private void estimate(byte[] image) {
        int count=0;
        int span=Math.max(width,height);
        double angle=Math.min(.016,(.06*Math.min(width,height)-5)/span);
        int border=radius+6+(int)Math.ceil(angle*span*.5);
        // Distributed edges reduce the influence of faces and single moving foreground objects.
        for(int j=0;j<16;j++) for(int i=0;i<24;i++) {
            int cy=border+(2*j+1)*(height-2*border)/32;
            int cx=border+(2*i+1)*(width-2*border)/48;
            int best=13, pick=0;
            for(int y=cy-2;y<=cy+2;y+=2) for(int x=cx-2;x<=cx+2;x+=2) {
                int p=y*width+x;
                int gx=(previous[p+1]&255)-(previous[p-1]&255);
                int gy=(previous[p+width]&255)-(previous[p-width]&255);
                int edge=Math.abs(gx)+Math.abs(gy);
                if(edge>best){
                    best=edge;
                    // Alternate light and dark edge endpoints across cells to avoid polarity bias.
                    int across=Math.abs(gx)>=Math.abs(gy)?1:width;
                    boolean plus=(across==1?gx:gy)>0;
                    pick=p+(plus==(((i+j)&1)==0)?across:-across);
                }
            }
            if(pick!=0) points[count++]=pick;
        }
        if(count<20){ sx*=.7; sy*=.7; roll*=.7; return; }
        int dx=0,dy=0,min=Integer.MAX_VALUE;
        int stride=Math.max(2,radius/8);
        for(int step=stride;step>0;step/=2) {
            int range=step==stride?radius:step*2+1;
            int ox=dx,oy=dy;
            for(int y=oy-range;y<=oy+range;y+=step) for(int x=ox-range;x<=ox+range;x+=step) {
                if(Math.abs(x)>radius || Math.abs(y)>radius) continue;
                int d=y*width+x,cost=(Math.abs(x)+Math.abs(y))*count/32;
                for(int k=0;k<count && cost<min;k++) {
                    int p=points[k];
                    cost+=Math.min(48,Math.abs((previous[p]&255)-(image[p+d]&255)));
                }
                if(cost<min){min=cost; dx=x; dy=y;}
            }
        }
        if(min>count*31){sx=sy=roll=0;return;}
        // Small rotations move opposite edges in opposite directions. Require a material
        // reduction over translation alone, so a flat or static scene cannot accumulate roll.
        double spin=0;
        int bestCost=min, tx=dx, ty=dy;
        if(min>count*3) {
            for(int j=-8;j<=8;j++) {
                if(j==0) continue;
                double a=angle*j/8;
                for(int k=0;k<count;k++){
                    int p=points[k];
                    offset[k]=(int)Math.round(a*(p%width-width*.5))*width
                            -(int)Math.round(a*(p/width-height*.5));
                }
                for(int y=dy-2;y<=dy+2;y++) for(int x=dx-2;x<=dx+2;x++){
                    int d=y*width+x,cost=0;
                    for(int k=0;k<count && cost<bestCost;k++) {
                        int p=points[k];
                        cost+=Math.min(48,Math.abs((previous[p]&255)-(image[p+d+offset[k]]&255)));
                    }
                    if(cost<bestCost){ bestCost=cost; tx=x; ty=y; spin=a; }
                }
            }
        }
        if(bestCost*10>=min*9){ tx=dx; ty=dy; spin=0; }
        roll=Math.max(-angle,Math.min(angle,(roll+spin)*.95));
        sx=limit((sx+tx)*.92,width,height);
        sy=limit((sy+ty)*.92,height,width);
    }
    private double limit(double v,int length,int across) {
        double margin=length*.03-2-Math.abs(roll)*across*.5;
        return Math.max(-margin,Math.min(margin,v));
    }
    private void warp(byte[] out,int base,int w,int h,double dx,double dy) {
        // One bilinear sample per plane. Q16 stepping folds rotation into the existing 94% crop.
        double c=.94*Math.cos(roll),s=.94*Math.sin(roll),cx=(w-1)*.5,cy=(h-1)*.5;
        int stepX=(int)Math.round(c*65536),stepY=(int)Math.round(s*65536);
        for(int y=0;y<h;y++){
            int xx=(int)Math.round(((1-c)*cx+dx-s*(y-cy))*65536);
            int yy=(int)Math.round((cy+dy+c*(y-cy)-s*cx)*65536);
            for(int x=0;x<w;x++,xx+=stepX,yy+=stepY) {
                int p=base+(yy>>16)*w+(xx>>16), a=xx>>8&255, fy=yy>>8&255;
                int top=(current[p]&255)*(256-a)+(current[p+1]&255)*a;
                int bottom=(current[p+w]&255)*(256-a)+(current[p+w+1]&255)*a;
                out[base+y*w+x]=(byte)((top*(256-fy)+bottom*fy+32768)>>16);
            }
        }
    }
}
