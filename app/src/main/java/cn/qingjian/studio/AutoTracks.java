package cn.qingjian.studio;

import android.graphics.RectF;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Associates detections in presentation order. Measurements are in upright
 * preview pixels until the final conversion into normalized Edit coordinates.
 * No Bitmaps are retained. A short ring of analysis frames allows a newly
 * discovered symbol to be matched backwards across early missed detections.
 */
final class AutoTracks {
    private static final int MAX_ACTIVE = 12, MAX_MASKS = 16;
    private final ArrayList<Long> times = new ArrayList<>();
    private final ArrayList<Track> active = new ArrayList<>(), ended = new ArrayList<>();
    private int[] previous;
    private int[][] history;
    private int width, height;
    private long frameInterval;

    /** Nominal presentation interval for frame-aligned source sampling. */
    void setFrameInterval(long frameMs) {
        frameInterval = Math.max(0, frameMs);
    }

    /**
     * One strong local contrast pair per cell. A transparent overlay tends
     * to retain the polarity of the same small edges as the scene changes.
     * Sample the strongest color channel so equal-luma colored logos work too.
     */
    private static final class Pattern {
        static final int COLS = 9, ROWS = 6, N = COLS * ROWS;
        final int[] a = new int[N], b = new int[N], channel = new int[N], gain = new int[N];
        final int w, h, stride;
        int n, total;
        final int[] weight = new int[N];

        Pattern(int[] pixels, int stride, WatermarkDetector.Hit hit) {
            this.stride = stride;
            w = hit.right-hit.left; h = hit.bottom-hit.top;
            int origin = hit.top*stride+hit.left;
            int step = Math.max(1, Math.min(4, h/8));
            int hop = Math.max(1, h/36);
            for (int k=0; k<N; k++) {
                // Visit spatially separated cells first to prune weak matches early.
                int cell=(k*23)%N, i=cell%COLS, j=cell/COLS;
                int peak=13;
                for(int y=j*h/ROWS; y<(j+1)*h/ROWS; y+=hop) {
                    for(int x=i*w/COLS; x<(i+1)*w/COLS; x+=hop) {
                        int p=y*stride+x;
                        for(int axis=0; axis<2; axis++) {
                            if(axis==0 ? x+step>=w : y+step>=h)continue;
                            int q=p+step*(axis==0?1:stride);
                            int c=pixels[origin+p], d=pixels[origin+q];
                            for(int shift=0; shift<=16; shift+=8) {
                                int diff=((c>>>shift)&255)-((d>>>shift)&255);
                                if(Math.abs(diff)<=peak) continue;
                                peak=Math.abs(diff);
                                a[n]=diff>0?p:q; b[n]=diff>0?q:p; channel[n]=shift;
                            }
                        }
                    }
                }
                if(peak>13){
                    weight[n]=6;total+=6;
                    gain[n++]=Math.max(9,Math.min(62,peak/3));
                }
            }
        }

        // Edges attached to the glyphs survive a change of background.
        // Learn their reliability without changing positions or polarity.
        void observe(int[] pixels, int origin) {
            for(int i=0;i<n;i++){
                int c=channel[i];
                int diff=((pixels[origin+a[i]]>>>c)&255)-((pixels[origin+b[i]]>>>c)&255);
                total-=weight[i];
                weight[i]=Math.max(1,Math.min(12,weight[i]+(diff>=gain[i] ? 1 : -2)));
                total+=weight[i];
            }
        }

        float similarity(int[] pixels, int origin) {
            // Saturate contrast: brighter frames should not outweigh wrong edges.
            int sum=0;
            for(int i=0;i<n;i++){
                int c=channel[i];
                int diff=((pixels[origin+a[i]]>>>c)&255)-((pixels[origin+b[i]]>>>c)&255);
                sum+=weight[i]*Math.max(-100,Math.min(100,diff*100/gain[i]));
                if(i==9 && sum<250) return 0;
            }
            return sum/(100f*total);
        }

        Point search(int[] pixels, int height, int x, int y, int rx, int ry, float required, int index) {
            int x0=Math.max(0,x-rx), x1=Math.min(stride-w,x+rx);
            int y0=Math.max(0,y-ry), y1=Math.min(height-h,y+ry);
            Point best=null;
            float top=required-.01f;
            for(int yy=y0; yy<=y1; yy++)for(int xx=x0; xx<=x1; xx++){
                float s=similarity(pixels,yy*stride+xx);
                if(s<required)continue;
                float merit=s-.06f*(Math.abs(xx-x)/(rx+1f)+Math.abs(yy-y)/(ry+1f));
                if(merit>top){
                    top=merit;
                    best=new Point(index,xx,yy,s);
                }
            }
            return best;
        }
    }

    private static final class Point {
        final int index, x, y;
        final float similarity;
        Point(int index,int x,int y,float similarity) {
            this.index=index; this.x=x; this.y=y; this.similarity=similarity;
        }
    }

    private final class Track {
        final Pattern pattern;
        final ArrayList<Point> points=new ArrayList<>();
        float votes, stability, peak;
        int detections, lastDetection, corners, captions, cameraMotion, lastStrong;
        int minX=Integer.MAX_VALUE,minY=Integer.MAX_VALUE,maxX=-1,maxY=-1;

        Track(Pattern p){pattern=p;}
        Point last(){return points.get(points.size()-1);}
        void append(Point point,float score) {
            points.add(point);
            if(score>0){votes+=score;peak=Math.max(peak,score);detections++;lastDetection=point.index;}
            if(score>0||point.similarity>=.55f)lastStrong=point.index;
            stability+=point.similarity;
            minX=Math.min(minX,point.x);maxX=Math.max(maxX,point.x);
            minY=Math.min(minY,point.y);maxY=Math.max(maxY,point.y);
            float x=(point.x+pattern.w*.5f)/width, y=(point.y+pattern.h*.5f)/height;
            if((x<.315f||x>.685f)&&(y<.30f||y>.70f))corners++;
            if(Math.abs(x-.5f)<.14f && y>.69f)captions++;
        }
        float quality() {
            int count=points.size(), total=times.size();
            float confidence=votes/detections;
            boolean corner=corners*2>=count;
            boolean moving=maxX-minX>pattern.h*.65f||maxY-minY>pattern.h*.65f;
            boolean persistent=count>=total*.72f;
            // A frozen scene can repeat an ambiguous detection forever. Keep
            // at least one independent high-confidence detector observation.
            if(peak<.72f || cameraMotion*2>=count)return 0;
            boolean clipped=minX<2||minY<2||maxX+pattern.w>width-2||maxY+pattern.h>height-2;
            if(clipped && !persistent && count<5 && peak<.84f)return 0;
            // Do not mistake a centered lower third or changing captions for a logo.
            if(captions>=.70f*count && (!persistent||confidence<.9f||pattern.w>width*.235f))return 0;
            if(total==1)return corner&&confidence>=.88f ? confidence : 0;
            if(count<2 || (count<3 && total>5 && confidence<.82f))return 0;
            if(count<(last().index-points.get(0).index+1)*.55f)return 0;
            float agreement=(stability-1)/(count-1);
            if(agreement<.47f && !(moving&&detections>=6&&agreement>.40f&&confidence>.74f))return 0;
            if(detections==1 && (confidence<.7f || agreement<.75f || !corner&&!moving))return 0;
            float threshold=corner?.65f:moving?.67f:.79f;
            if(persistent && agreement>.77f)threshold-=moving?.12f:.045f;
            if(!persistent && !moving && !corner){
                boolean repeated=count>=7 && detections>=6 && agreement>.68f && count>=total*.35f;
                threshold+=repeated?-.01f:.055f;
            }
            if(confidence<threshold)return 0;
            return confidence+.28f*agreement+.4f*count/total+(corner?.12f:0);
        }

        // Predict from short and long windows. A reversal or acceleration
        // makes the newest segment more reliable than the long-term average.
        float predictedStep(int index,boolean horizontal) {
            int n=points.size();
            if(n<2)return 0;
            Point q=last(), p=points.get(n-2), a=points.get(Math.max(0,n-4));
            float dt=times.get(index)-times.get(q.index);
            float recent=(horizontal?q.x-p.x:q.y-p.y)*dt/(times.get(q.index)-times.get(p.index));
            float mean=(horizontal?q.x-a.x:q.y-a.y)*dt/(times.get(q.index)-times.get(a.index));
            if(recent*mean<=0||Math.abs(recent-mean)>5)return recent;
            return recent*.65f+mean*.35f;
        }

        // A steady trajectory allows a small search area and a lower
        // threshold over bright scenery where contrast can briefly vanish.
        boolean coasting(int index) {
            int n=points.size();
            if(n<5||peak<.75f||detections<2||last().index+5<index||lastStrong+7<index)return false;
            Point p=points.get(n-5),q=last();
            int dx=q.x-p.x,dy=q.y-p.y;
            if(Math.abs(dx)+Math.abs(dy)<8)return false;
            float len=times.get(q.index)-times.get(p.index);
            for(int i=n-4;i<n-1;i++){
                Point z=points.get(i);
                float u=(times.get(z.index)-times.get(p.index))/len;
                if(Math.abs(p.x+dx*u-z.x)>2 || Math.abs(p.y+dy*u-z.y)>2)return false;
            }
            return true;
        }

        // Recent displacement is an upper bound even when the newest
        // pair of samples straddles a reflection and looks stationary.
        int reach(int index,boolean horizontal) {
            int n=points.size();
            float span=times.get(index)-times.get(last().index),travel=0;
            for(int i=n-1;i>=Math.max(1,n-4);i--){
                Point p=points.get(i-1),q=points.get(i);
                float delta=horizontal?q.x-p.x:q.y-p.y;
                travel=Math.max(travel,Math.abs(delta)*span/(times.get(q.index)-times.get(p.index)));
            }
            return Math.min(horizontal?110:96,14+Math.round(1.2f*travel));
        }

        // Localize a hit by its center first, then try the two ends if the
        // detector dropped or merged some glyphs on this particular frame.
        Point refine(int[] pixels, WatermarkDetector.Hit hit,int radius,int index) {
            int dx=hit.right-hit.left-pattern.w,dy=hit.bottom-hit.top-pattern.h;
            int x=hit.left+dx/2,y=hit.top+dy/2;
            Point p=pattern.search(pixels,height,x,y,radius,radius,.36f,index);
            if((p==null||p.similarity<.66f) && Math.abs(dx)>radius*2){
                for(int side=0;side<2;side++){
                    Point other=pattern.search(pixels,height,hit.left+side*dx,y,radius,radius,.50f,index);
                    if(other!=null&&(p==null||other.similarity>p.similarity))p=other;
                }
            }
            return p;
        }

        void advance(int[] pixels,int index,List<WatermarkDetector.Hit> hits,boolean[] used) {
            Point end=last();
            int size=points.size(), gap=index-end.index;
            float dx=predictedStep(index,true),dy=predictedStep(index,false);
            boolean steady=coasting(index);
            if(steady){
                Point a=points.get(size-5);
                float dt=(times.get(index)-times.get(end.index))/(float)(times.get(end.index)-times.get(a.index));
                dx=(end.x-a.x)*dt;dy=(end.y-a.y)*dt;
            }
            int x=Math.round(end.x+dx),y=Math.round(end.y+dy);
            int radius=Math.min(5,Math.max(2,pattern.h/8));
            float rangeX=Math.max(width*.16f,pattern.h*1.8f)*gap;
            float rangeY=Math.max(height*.16f,pattern.h*1.8f)*gap;
            Point best=null; int matched=-1;
            float merit=0;
            for(int i=0;i<used.length;i++){
                if(used[i])continue;
                WatermarkDetector.Hit hit=hits.get(i);
                if(!valid(hit))continue;
                int px=(hit.left+hit.right-pattern.w)/2,py=(hit.top+hit.bottom-pattern.h)/2;
                if(Math.abs(hit.right-hit.left-pattern.w)>pattern.w*.55f ||
                        Math.abs(hit.bottom-hit.top-pattern.h)>pattern.h*.52f)continue;
                // A plausible displacement from the last point is allowed
                // even if it is far from the velocity prediction (a bounce).
                float ex=Math.min(Math.abs(px-x),Math.abs(px-end.x));
                float ey=Math.min(Math.abs(py-y),Math.abs(py-end.y));
                if(ex>rangeX||ey>rangeY||Math.abs(px-end.x)>.32f*width*gap||
                        Math.abs(py-end.y)>.32f*height*gap)continue;
                // A distant reappearance of the same logo starts a new
                // track. Never draw a path across a corner-to-corner cut.
                if(gap>1 && size>=3 && (ex>reach(index,true)||ey>reach(index,false)))continue;
                Point p=refine(pixels,hit,radius,index);
                if(p==null)continue;
                float value=p.similarity+.19f*hit.score-.12f*(ex/rangeX+ey/rangeY);
                if(value>merit){best=p;matched=i;merit=value;}
            }

            // Keep the original template, never a copied patch from the
            // previous match. A weak association cannot cause template drift.
            if(best==null||best.similarity<.72f){
                int missed=index-lastDetection;
                boolean stable=size>=4&&peak>=.73f&&gap<=2;
                float floor=stable&&index-lastStrong<=3?.41f:missed>4?.70f:.62f;
                Point local=pattern.search(pixels,height,x,y,radius+1,radius+1,floor,index);
                if(local!=null&&(best==null||local.similarity>best.similarity+.07f)){
                    best=local; matched=-1;
                }
            }
            if((best==null || best.similarity<.56f&&size>=3) && gap<=2 && (size>=2||peak>=.70f)){
                // Search on both sides of the last point to handle reflections.
                // The axis perpendicular to the motion needs a smaller window.
                int rx=size==1?Math.min(96,width/6):reach(index,true);
                int ry=size==1?Math.min(79,height/5):reach(index,false);
                float threshold=size>=3&&pattern.n>=27?.66f:.76f;
                Point near=pattern.search(pixels,height,end.x,end.y,rx,ry,threshold,index);
                if(near!=null){best=near;matched=-1;}
            }
            if(best==null&&steady&&pattern.n>=25)
                best=pattern.search(pixels,height,x,y,2,2,gap<=2?.245f:.44f,index);
            if(best==null)return;
            if(gap==1 && followsCamera(previous,pixels,best.x-end.x,best.y-end.y))cameraMotion++;
            if(best.similarity>=.54f || matched>=0&&best.similarity>=.41f)
                pattern.observe(pixels,best.x+best.y*width);
            if(matched>=0)used[matched]=true;
            append(best,matched<0?0:hits.get(matched).score);
        }

        // Rewind at most a few analysis frames. This also recovers introductions
        // where a low-opacity mark only becomes clear over a later background.
        void rewind(int[] current,int index,int l,int t) {
            ArrayList<Point> reversed=new ArrayList<>(history.length);
            int dx=0,dy=0;
            int min=Math.max(0,index-history.length);
            for(int j=index-1;j>=min;j--){
                int[] old=history[j%history.length];
                if(old==null||times.get(index)-times.get(j)>1200)break;
                Point p=null;
                if(!reversed.isEmpty())p=pattern.search(old,height,l+dx,t+dy,5,5,.60f,j);
                if(p==null){
                    int rx=reversed.isEmpty()?Math.min(96,width/6):Math.min(90,14+Math.abs(dx));
                    int ry=reversed.isEmpty()?Math.min(79,height/5):Math.min(80,14+Math.abs(dy));
                    p=pattern.search(old,height,l,t,rx,ry,.77f,j);
                }
                if(p==null)break;
                if(followsCamera(old,current,l-p.x,t-p.y))cameraMotion++;
                current=old;
                reversed.add(p);dx=p.x-l;dy=p.y-t;l=p.x;t=p.y;
            }
            for(int i=reversed.size()-1;i>=0;i--)append(reversed.get(i),0);
        }

        RectF rect(float x,float y,float dx,float dy){
            // Frame-aligned sampling needs no half-frame velocity padding.
            float allowance=frameInterval==0?.025f:.003f;
            float extraX=Math.min(pattern.h*.17f,.35f+Math.abs(dx)*allowance);
            float extraY=Math.min(pattern.h*.17f,.35f+Math.abs(dy)*allowance);
            return new RectF(Math.max(0,(x-extraX)/width),Math.max(0,(y-extraY)/height),
                    Math.min(1,(x+pattern.w+extraX)/width),Math.min(1,(y+pattern.h+extraY)/height));
        }

        // Position at fraction u of a segment, using the neighboring
        // secants as velocity observations. A hard reflection is the
        // intersection of two opposite velocity rays. Elsewhere a Hermite
        // curve models acceleration without adding a large rectangular pad.
        float position(int i, float u, boolean horizontal) {
            Point p=points.get(i), q=points.get(i+1);
            float a=horizontal?p.x:p.y, b=horizontal?q.x:q.y;
            float d=b-a, incoming=d, outgoing=d;
            long ta=times.get(p.index),tb=times.get(q.index);
            float length=tb-ta;
            if(i>0){
                Point before=points.get(i-1);
                incoming=(a-(horizontal?before.x:before.y))*length/(ta-times.get(before.index));
            }
            if(i+2<points.size()){
                Point after=points.get(i+2);
                outgoing=((horizontal?after.x:after.y)-b)*length/(times.get(after.index)-tb);
            }
            float max=horizontal?width-pattern.w:height-pattern.h;
            // A partial first/last observation right against a boundary
            // can also straddle a turn. Infer the unobserved velocity.
            if(i+2==points.size()&&Math.abs(d)<Math.abs(incoming)*.72f)
                outgoing=-incoming;
            if(i==0&&Math.abs(d)<Math.abs(outgoing)*.72f)
                incoming=-outgoing;
            // Unfold a reflection into a continuous one-way movement.
            // The mean of the entry/exit velocities estimates the length
            // of the path, even when the logo changes speed as it turns.
            boolean edge=Math.min(a,b)<max*.18f || Math.max(a,b)>max*.82f;
            if(edge&&incoming*outgoing<0) {
                float sign=incoming<0?-1:1;
                float from=Math.abs(incoming), to=Math.abs(outgoing);
                float travel=(from+to)*.5f;
                float turn=(travel+d*sign)*.5f,apex=a+sign*turn;
                if(Math.min(from,to)>4 && Math.min(from,to)>.2f*Math.max(from,to) &&
                        Math.abs(d)<travel*.92f && apex>=-5 && apex<=max+5 &&
                        (sign<0?apex<max*.18f:apex>max*.82f)) {
                    float walked=u*(from+.5f*u*(to-from));
                    float v=a+sign*(turn-Math.abs(walked-turn));
                    return Math.max(0,Math.min(max,v));
                }
            }
            float m0=(incoming+d)*.5f,m1=(outgoing+d)*.5f;
            // At a turn that falls directly on the sample, use a
            // one-sided derivative. Averaging across it stalls the logo.
            if(edge&&Math.abs(d)>7){
                if(incoming*d<=0&&outgoing*d>0)m0=2*d-m1;
                if(outgoing*d<=0&&incoming*d>0)m1=2*d-m0;
                if(Math.abs(incoming-d)<2 && Math.abs(outgoing-d)>7)m1=d;
                if(Math.abs(outgoing-d)<2 && Math.abs(incoming-d)>7)m0=d;
            }
            if(m0*d<=0)m0=0;
            if(m1*d<=0)m1=0;
            float v=a+u*d+u*(1-u)*((m0-d)*(1-u)-(m1-d)*u);
            return Math.max(Math.min(a,b),Math.min(Math.max(a,b),v));
        }

        Edit.Mask mask(Edit edit) {
            Edit.Mask mask=new Edit.Mask();
            mask.repair=1;
            mask.traceInk=true;
            Point first=points.get(0), end=last();
            mask.startMs=first.index==0?edit.startMs:Math.max(edit.startMs,midpoint(first.index));
            mask.endMs=end.index==times.size()-1?edit.endMs:Math.min(edit.endMs,midpoint(end.index+1));
            if(maxX-minX<=2&&maxY-minY<=2) {
                mask.rect.set(Math.max(0,(minX-1f)/width),Math.max(0,(minY-1f)/height),
                        Math.min(1,(maxX+pattern.w+1f)/width),Math.min(1,(maxY+pattern.h+1f)/height));
                return mask;
            }
            for(int i=0;i<points.size();i++){
                Point p=points.get(i), prev=points.get(Math.max(0,i-1)),next=points.get(Math.min(points.size()-1,i+1));
                long t=times.get(p.index);
                float dt=(times.get(next.index)-times.get(prev.index))*.001f;
                float vx=(next.x-prev.x)/dt, vy=(next.y-prev.y)/dt;
                mask.keys.put(t,rect(p.x,p.y,vx,vy));
                long span=times.get(next.index)-t;
                int steps=frameInterval>0?(int)Math.min(6,Math.round((double)span/frameInterval)):3;
                if(span>1 && steps>1){
                    for(int k=1;k<steps;k++){
                        float u=k/(float)steps;
                        float x=position(i,u,true),y=position(i,u,false);
                        // Mask.at already interpolates straight segments.
                        if(Math.abs(x-p.x-(next.x-p.x)*u)>.28f||Math.abs(y-p.y-(next.y-p.y)*u)>.28f)
                            mask.keys.put(t+Math.round(span*u),rect(x,y,vx,vy));
                    }
                }
                if(i==0||i==points.size()-1) {
                    long boundary=i==0?mask.startMs:mask.endMs;
                    float extrapolate=Math.max(-.25f,Math.min(.25f,(boundary-t)*.001f));
                    float ex=Math.max(0,Math.min(width-pattern.w,p.x+extrapolate*vx));
                    float ey=Math.max(0,Math.min(height-pattern.h,p.y+extrapolate*vy));
                    mask.keys.put(boundary,rect(ex,ey,vx,vy));
                }
            }
            mask.rect.set(mask.keys.firstEntry().getValue());
            return mask;
        }
    }

    // A texture that moves along with the camera (e.g. a passing sign)
    // is not screen-fixed artwork. Compare its displacement to independent
    // probes across the picture. Use clipped costs to ignore local motion.
    private boolean followsCamera(int[] previous,int[] current,int dx,int dy) {
        if(previous==null || Math.abs(dx)+Math.abs(dy)<2)return false;
        // Rounding by the detector and decoder may differ by one pixel.
        int sx=Math.max(1,width/16), sy=Math.max(1,height/10);
        for(int oy=dy-1;oy<=dy+1;oy++)for(int ox=dx-1;ox<=dx+1;ox++){
            int still=0, moved=0, count=0;
            for(int y=sy;y<height;y+=sy) {
                if(y+oy<0||y+oy>=height)continue;
                for(int x=sx;x<width;x+=sx) {
                    if(x+ox<0||x+ox>=width)continue;
                    int i=y*width+x;
                    int base=(previous[i]>>>8)&255;
                    still+=Math.min(32,Math.abs(base-((current[i]>>>8)&255)));
                    moved+=Math.min(32,Math.abs(base-((current[i+ox+oy*width]>>>8)&255)));
                    count++;
                }
            }
            if(count>=48 && still>count*4 && moved*1.5f<still)return true;
        }
        return false;
    }

    private long midpoint(int after){
        long before=times.get(after-1);
        return before+(times.get(after)-before+1)/2;
    }

    private boolean valid(WatermarkDetector.Hit hit) {
        if(hit==null||!(hit.score>=.50f)||hit.left<0||hit.top<0||hit.right>width||hit.bottom>height)return false;
        int w=hit.right-hit.left,h=hit.bottom-hit.top;
        return w>=6&&h>=5&&w<.62f*width&&h<.26f*height&&(long)w*h<.082f*width*height;
    }

    void add(long timeMs,int[] argb,int w,int h,List<WatermarkDetector.Hit> hits) {
        if(argb==null||w<16||h<16||(long)w*h>argb.length||timeMs<0)return;
        int index=times.size();
        if(index>0&&(times.get(index-1)>=timeMs||width!=w||height!=h))return;
        width=w;height=h;
        if(history==null)history=new int[Math.max(1,Math.min(4,1200000/(w*h)))][];
        times.add(timeMs);
        if(hits==null)hits=Collections.emptyList();
        boolean[] used=new boolean[Math.min(hits.size(),24)];
        for(int i=0;i<active.size();){
            Track t=active.get(i);
            t.advance(argb,index,hits,used);
            int missed=index-t.last().index;
            boolean reliable=t.points.size()>=7&&t.peak>=.78f&&t.detections>=3&&
                    times.get(index)-times.get(t.last().index)<810;
            if(missed>=(reliable?5:3)){
                if(t.points.size()>=2)ended.add(t);
                active.remove(i);
            }else i++;
        }
        for(int i=0;i<used.length&&active.size()<MAX_ACTIVE;i++){
            WatermarkDetector.Hit hit=hits.get(i);
            if(used[i]||!valid(hit))continue;
            boolean duplicate=false;
            for(Track t:active){
                Point p=t.last();
                if(p.index!=index)continue;
                int dx=Math.min(p.x+t.pattern.w,hit.right)-Math.max(p.x,hit.left);
                int dy=Math.min(p.y+t.pattern.h,hit.bottom)-Math.max(p.y,hit.top);
                if(dx>0&&dy>0&&dx*dy>.45f*Math.min(t.pattern.w*t.pattern.h,(hit.right-hit.left)*(hit.bottom-hit.top))){
                    duplicate=true;break;
                }
            }
            if(duplicate)continue;
            Pattern p=new Pattern(argb,w,hit);
            if(p.n<10)continue;
            Track t=new Track(p);
            if(previous!=null&&hit.score>=.7f)t.rewind(argb,index,hit.left,hit.top);
            t.append(new Point(index,hit.left,hit.top,1),hit.score);
            active.add(t);
        }
        int slot=index%history.length;
        if(history[slot]==null)history[slot]=new int[w*h];
        previous=history[slot];
        System.arraycopy(argb,0,previous,0,w*h);
    }

    // A detector can split a word on one frame, then rediscover its full
    // width. Prefer a longer track over a nested, shorter duplicate.
    private boolean redundant(Edit edit, Track track,Edit.Mask mask) {
        for(Edit.Mask other:edit.masks){
            if(other.repair==0 || other.startMs>=mask.endMs || other.endMs<=mask.startMs)continue;
            int matches=0;
            for(Point p:track.points){
                long ms=times.get(p.index);
                if(other.startMs>ms || other.endMs<=ms)continue;
                RectF a=mask.at(ms), b=other.at(ms);
                float x=Math.min(a.right,b.right)-Math.max(a.left,b.left);
                float y=Math.min(a.bottom,b.bottom)-Math.max(a.top,b.top);
                if(x>0 && y>0 && x*y>.62f*a.width()*a.height())matches++;
            }
            if(matches>=.70f*track.points.size())return true;
        }
        return false;
    }

    int finish(Edit edit) {
        previous=null;
        history=null;
        ended.addAll(active);active.clear();
        ended.sort((a,b)->Float.compare(b.quality(),a.quality()));
        int count=0;
        for(Track t:ended){
            if(edit.masks.size()>=MAX_MASKS||t.quality()<=0)break;
            Edit.Mask mask=t.mask(edit);
            if(mask.endMs<=mask.startMs||redundant(edit,t,mask))continue;
            edit.masks.add(mask);count++;
        }
        ended.clear();
        return count;
    }
}
