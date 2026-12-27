package cn.qingjian.studio;

import android.graphics.RectF;

/** Preflight the source rectangle, including endpoints of every linear motion segment. */
final class RepairCheck {
    static final String PRIVATE_SAMPLE="橙色取样框包含打码内容。请将它移到没有隐私信息的位置，或改用自然填充。";
    private RepairCheck() {}

    static String check(Edit edit, long first, long end) {
        for (Edit.Mask mask : edit.masks) {
            long a = Math.max(first, mask.startMs), b = Math.min(end, mask.endMs) - 1;
            if (mask.repair == 0 || a>b) continue;
            if (edit.donorRedacted(mask,a)||edit.donorRedacted(mask,b))return PRIVATE_SAMPLE;
            if (invalid(mask, a, edit) || invalid(mask, b, edit))
                return problem(mask);
            for (Long k : mask.keys.subMap(a, true, b, true).keySet()){
                if(edit.donorRedacted(mask,k))return PRIVATE_SAMPLE;
                if (invalid(mask, k, edit)) return problem(mask);
            }
        }
        return null;
    }

    private static String problem(Edit.Mask m) {
        return m.repair==1 ? "选框盖住了整个画面。请缩小修复范围，至少留出一侧干净的背景。"
                : "橙色取样框与绿框重叠，可能带回水印。请拖动橙框避开水印，或改用「自然填充」。移动水印需检查每个关键帧。";
    }

    private static boolean invalid(Edit.Mask mask, long ms, Edit e) {
        RectF r=mask.at(ms);
        if (!RectF.intersects(r,e.crop)) return false;
        if (mask.repair==1)
            return r.left*e.width < 1 && r.top*e.height < 1 &&
                r.right*e.width > e.width-1 && r.bottom*e.height > e.height-1;
        RectF sample=mask.sourceAt(ms);
        return sample.intersect(r) && sample.width()*e.width>.5f && sample.height()*e.height>.5f;
    }
}
