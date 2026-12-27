package cn.qingjian.studio;

import android.graphics.RectF;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Associates detections in presentation order. Measurements are in upright
 * preview pixels until the final conversion into normalized Edit coordinates.
 * No Bitmaps are retained. The matcher reuses one previous, scaled ARGB frame.
 */
final class AutoTracks {
    private static final int MAX_ACTIVE = 12, MAX_MASKS = 16;
    private final ArrayList<Long> times = new ArrayList<>();
    private final ArrayList<Track> active = new ArrayList<>(), ended = new ArrayList<>();
    private int[] previous;
    private int width, height;

    /**
     * One strong local contrast pair per cell. A transparent overlay tends
     * to retain the polarity of the same small edges as the scene changes.
     * Sample the strongest color channel so equal-luma colored logos work too.
     */
    private static final class Pattern {
        static final int COLS = 9, ROWS = 6, N = COLS * ROWS;
        final int[] a = new int[N], b = new int[N], channel = new int[N], gain = new int[N];
        final int w, h, stride;
        int n;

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
                if(peak>13)gain[n++]=Math.max(12,(peak*3)/4);
            }
        }

        float similarity(int[] pixels, int origin) {
            // Saturate contrast: brighter frames should not outweigh wrong edges.
            int sum=0;
            for(int i=0;i<n;i++){
                int c=channel[i];
                int diff=((pixels[origin+a[i]]>>>c)&255)-((pixels[origin+b[i]]>>>c)&255);
                sum+=Math.max(-100,Math.min(100,diff*100/gain[i]));
                if(i==9 && sum<170) return 0;
            }
            return sum/(100f*n);
        }

        Point search(int[] pixels, int height, int x, int y, int rx, int ry, float required, int index) {
            int x0=Math.max(0,x-rx), x1=Math.min(stride-w,x+rx);
            int y0=Math.max(0,y-ry), y1=Math.min(height-h,y+ry);
            Point best=null;
            float top=required;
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
        int detections, lastDetection, corners, captions, cameraMotion;
        int minX=Integer.MAX_VALUE,minY=Integer.MAX_VALUE,maxX=-1,maxY=-1;

        Track(Pattern p){pattern=p;}
        Point last(){return points.get(points.size()-1);}
        void append(Point point,float score) {
            points.add(point);
            if(score>0){votes+=score;peak=Math.max(peak,score);detections++;lastDetection=point.index;}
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
            if(agreement<.48f)return 0;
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

        // Nearby detections compete using both expected position and texture.
        // Never interpolate a leap between corners as a sweep across the picture.
        void advance(int[] pixels,int index,List<WatermarkDetector.Hit> hits,boolean[] used) {
            Point end=last();
            int size=points.size();
            float dx=0,dy=0;
            if(size>=2){
                Point p=points.get(Math.max(0,size-4));
                float dt=(times.get(index)-times.get(end.index))/(float)(times.get(end.index)-times.get(p.index));
                dx=(end.x-p.x)*dt;dy=(end.y-p.y)*dt;
            }
            int x=Math.round(end.x+dx), y=Math.round(end.y+dy);
            int radius=Math.min(5,Math.max(2,pattern.h/8));
            int gap=index-end.index;
            int rangeX=Math.round(Math.min(.235f*width,Math.max(width*.105f,pattern.h*2.4f))*gap);
            int rangeY=Math.round(Math.min(.235f*height,Math.max(height*.105f,pattern.h*1.8f))*gap);
            Point best=null; int matched=-1;
            float merit=0;
            for(int i=0;i<used.length;i++){
                if(used[i])continue;
                WatermarkDetector.Hit hit=hits.get(i);
                if(!valid(hit))continue;
                int px=(hit.left+hit.right-pattern.w)/2, py=(hit.top+hit.bottom-pattern.h)/2;
                if(Math.abs(hit.right-hit.left-pattern.w)>pattern.w*.36f ||
                        Math.abs(hit.bottom-hit.top-pattern.h)>pattern.h*.46f)continue;
                if(Math.abs(px-x)>rangeX||Math.abs(py-y)>rangeY)continue;
                Point p=pattern.search(pixels,height,px,py,radius,radius,.36f,index);
                if(p==null)continue;
                float value=p.similarity+.19f*hit.score-.16f*(Math.abs(p.x-x)/(float)rangeX+Math.abs(p.y-y)/(float)rangeY);
                if(value>merit){best=p;matched=i;merit=value;}
            }
            // The detector can miss an overlaid word over a busy frame.
            // Extend only while the original pattern itself still matches.
            if(best==null){
                float floor=index-lastDetection>3?.78f:.65f;
                if (size>=4 && detections>=3 && peak>.83f && gap==1 && index-lastDetection<=4)
                    floor=.48f;
                best=pattern.search(pixels,height,x,y,radius,radius,floor,index);
                if(best==null && gap<=2 && (size>=2||votes>=.70f)) {
                    int rx=Math.min(size==1?68:28,rangeX), ry=Math.min(size==1?52:24,rangeY);
                    best=pattern.search(pixels,height,x,y,rx,ry,.77f,index);
                }
            }
            if(best==null)return;
            if(gap==1 && followsCamera(pixels,best.x-end.x,best.y-end.y))cameraMotion++;
            if(matched>=0)used[matched]=true;
            append(best,matched<0?0:hits.get(matched).score);
        }

        RectF rect(float x,float y,float dx,float dy){
            // Account for nearest-frame decoding and sub-pixel registration.
            float extraX=1+Math.min(pattern.h*.21f,Math.abs(dx)*.04f);
            float extraY=1+Math.min(pattern.h*.21f,Math.abs(dy)*.04f);
            return new RectF(Math.max(0,(x-extraX)/width),Math.max(0,(y-extraY)/height),
                    Math.min(1,(x+pattern.w+extraX)/width),Math.min(1,(y+pattern.h+extraY)/height));
        }

        Edit.Mask mask(Edit edit) {
            Edit.Mask mask=new Edit.Mask();
            mask.repair=1;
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
    private boolean followsCamera(int[] current,int dx,int dy) {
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
        times.add(timeMs);
        if(hits==null)hits=Collections.emptyList();
        boolean[] used=new boolean[Math.min(hits.size(),24)];
        for(int i=0;i<active.size();){
            Track t=active.get(i);
            t.advance(argb,index,hits,used);
            if(index-t.last().index>=3){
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
            if(previous!=null&&hit.score>=.65f){
                Point back=p.search(previous,h,hit.left,hit.top,Math.min(60,w/7),Math.min(45,h/7),.8f,index-1);
                if(back!=null)t.append(back,0);
            }
            t.append(new Point(index,hit.left,hit.top,1),hit.score);
            active.add(t);
        }
        if(previous==null)previous=new int[w*h];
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
