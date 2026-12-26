package org.phoenixpersonal.gr.capture;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/** One baseline JPEG and one trailing ISO-BMFF clip. Keep unrelated XMP and padding byte-for-byte. */
final class MotionEnvelope {
    private static final byte[] XMP = "http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.US_ASCII);
    private static final String CAMERA="http://ns.google.com/photos/1.0/camera/";
    private static final String DIRECTORY="http://ns.google.com/photos/1.0/container/";
    private static final String ITEM=DIRECTORY+"item/";
    private static final Pattern LENGTH=Pattern.compile(":[^:<>\\s]*?(?:Length|MicroVideoOffset)\\s*=\\s*['\"]([0-9]+)['\"]");
    final byte[] source;
    final int video;
    final long coverUs;
    private final int start, end, padding, digits, digitEnd;
    private final String xml;

    static MotionEnvelope parse(byte[] data) throws IOException {
        check(data.length>12 && u16(data,0)==0xffd8,"JPEG missing");
        int start=-1,end=-1;
        for(int i=2; i<=data.length-4;) {
            int marker=u16(data,i), size=u16(data,i+2);
            check((marker>>>8)==255 && size>=2 && size<=data.length-i-2,"JPEG header");
            if(marker==0xffda) break;
            if(marker==0xffe1 && JpegEnvelope.prefix(data,i+4,i+2+size,XMP)) {
                check(start<0,"Duplicate XMP");
                start=i; end=i+2+size;
            }
            i+=2+size;
        }
        check(start>=0,"No standard motion metadata");
        try { return new MotionEnvelope(data,start,end); }
        catch (SAXException | ParserConfigurationException | NumberFormatException invalid) {
            throw new IOException("Invalid motion metadata",invalid);
        }
    }

    private MotionEnvelope(byte[] data,int start,int end) throws IOException,SAXException,ParserConfigurationException {
        this.source=data; this.start=start; this.end=end;
        int offset=start+4+XMP.length;
        xml=new String(data,offset,end-offset,StandardCharsets.UTF_8);
        check(!xml.contains("<!") && !xml.contains("\ufffd") && xml.indexOf('\0')<0
                && !xml.contains("hdr-gain-map") && !xml.contains("HasExtendedXMP"),"Unsupported XMP");
        DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setExpandEntityReferences(false);
        Element root=factory.newDocumentBuilder().parse(new ByteArrayInputStream(
                xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
        NodeList descriptions=root.getElementsByTagNameNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#","Description");
        Element camera=null;
        for(int i=0;i<descriptions.getLength();i++) {
            Element d=(Element)descriptions.item(i);
            if(d.hasAttributeNS(CAMERA,"MotionPhoto") || d.hasAttributeNS(CAMERA,"MicroVideo")) {
                check(camera==null,"Multiple motion descriptions");
                camera=d;
            }
        }
        check(camera!=null,"Missing camera XMP");
        boolean modern=camera.hasAttributeNS(CAMERA,"MotionPhoto");
        String key=modern?"MotionPhoto":"MicroVideo";
        check("1".equals(camera.getAttributeNS(CAMERA,key)) && "1".equals(camera.getAttributeNS(CAMERA,key+"Version")),
                "Unsupported Motion Photo version");
        String stamp=camera.getAttributeNS(CAMERA,key+"PresentationTimestampUs");
        coverUs=stamp.isEmpty() ? -1 : Long.parseLong(stamp);
        check(coverUs>=-1,"Invalid cover timestamp");
        NodeList items=root.getElementsByTagNameNS(DIRECTORY,"Item");
        int length;
        if(modern) {
            check(!camera.hasAttributeNS(CAMERA,"MicroVideoOffset") && items.getLength()==2 &&
                    root.getElementsByTagNameNS(DIRECTORY,"Directory").getLength()==1,"Unsupported auxiliary image");
            Element still=(Element)items.item(0),clip=(Element)items.item(1);
            check("Primary".equals(still.getAttributeNS(ITEM,"Semantic")) && "image/jpeg".equals(still.getAttributeNS(ITEM,"Mime"))
                    && "MotionPhoto".equals(clip.getAttributeNS(ITEM,"Semantic")) && "video/mp4".equals(clip.getAttributeNS(ITEM,"Mime"))
                    && number(still,"Length")==0 && number(clip,"Padding")==0, "Unsupported directory");
            padding=number(still,"Padding");
            length=number(clip,"Length");
        } else {
            check(items.getLength()==0,"Mixed motion formats");
            padding=0;
            length=Integer.parseInt(camera.getAttributeNS(CAMERA,"MicroVideoOffset"));
        }
        check(length>=16 && length<data.length-end-2 && padding>=0 && padding<=data.length-length-end-2,"Clip length");
        video=data.length-length;
        check(u16(data,video-padding-2)==0xffd9 && u16(data,video+4)==0x6674 && u16(data,video+6)==0x7970,"JPEG/MP4 boundary");
        for(int i=video-padding;i<video;i++) check(data[i]==0,"Nonzero image padding");
        Matcher m=LENGTH.matcher(xml);
        int lo=-1, hi=-1;
        while(m.find()) {
            if(Integer.parseInt(m.group(1))!=length) continue;
            check(lo<0 && m.group().startsWith(modern?":Length":":MicroVideoOffset"),"Ambiguous length");
            lo=m.start(1); hi=m.end(1);
        }
        check(lo>=0,"No writable length");
        digits=lo; digitEnd=hi;
    }

    byte[] jpeg() {
        byte[] photo=new byte[video-padding-(end-start)];
        System.arraycopy(source,0,photo,0,start);
        System.arraycopy(source,end,photo,start,photo.length-start);
        return photo;
    }

    byte[] join(byte[] jpeg,byte[] clip,int limit) throws IOException {
        byte[] text=(xml.substring(0,digits)+clip.length+xml.substring(digitEnd)).getBytes(StandardCharsets.UTF_8);
        int size=2+XMP.length+text.length;
        long length=(long)jpeg.length+size+2+padding+clip.length;
        check(size<=65535 && length<=limit,"Motion copy budget exceeded");
        // Keep JFIF and EXIF first when present.
        int pos=2;
        while(u16(jpeg,pos)==0xffe0 || u16(jpeg,pos)==0xffe1) pos+=2+u16(jpeg,pos+2);
        byte[] out=new byte[(int)length];
        System.arraycopy(jpeg,0,out,0,pos);
        out[pos]=(byte)255; out[pos+1]=(byte)225; out[pos+2]=(byte)(size>>>8); out[pos+3]=(byte)size;
        System.arraycopy(XMP,0,out,pos+4,XMP.length);
        System.arraycopy(text,0,out,pos+4+XMP.length,text.length);
        System.arraycopy(jpeg,pos,out,pos+2+size,jpeg.length-pos);
        System.arraycopy(clip,0,out,out.length-clip.length,clip.length);
        MotionEnvelope saved=parse(out);
        check(saved.video==out.length-clip.length && saved.coverUs==coverUs,"Output metadata mismatch");
        return out;
    }

    private static int u16(byte[] b,int i) { return (b[i]&255)*256+(b[i+1]&255); }
    private static int number(Element e,String key) {
        return e.hasAttributeNS(ITEM,key)?Integer.parseInt(e.getAttributeNS(ITEM,key)):0;
    }
    private static void check(boolean ok,String message) throws IOException { if(!ok) throw new IOException(message); }
}
