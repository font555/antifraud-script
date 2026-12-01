package com.example.antifraud.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.os.SystemClock;
import android.view.animation.DecelerateInterpolator;

import com.example.antifraud.engine.AppLog;

/**
 * 主题切换「圆形扩散」过渡视图：把旧主题截图盖在新页面上，然后以按钮为圆心、
 * 半径从 0 涨到屏幕对角线，圆内露出真实的新页面，圆外仍是旧截图——视觉上就是
 * 「新主题从按钮位置向四周晕开」。
 *
 * <p><b>怎么画的：</b>{@code Path} 先加一整块矩形、再加一个半径不断变大的圆，
 * {@link Path.FillType#EVEN_ODD} 让「圆内」被挖空（奇偶填充：矩形 1 次 + 圆 1 次 = 2 次，
 * 重叠区域算偶数 = 不填充），然后 {@code canvas.clipPath(path)} 只把旧截图画在圆外。
 * 这样圆内直接透出新 Activity 已经绘制好的内容，不需要额外图层做 mask。</p>
 *
 * <p><b>为什么强制软件层：</b>「矩形减圆」是凹多边形，硬件加速下的 {@code clipPath}
 * 在不同 API/OEM 上支持不一致；一次性过渡（不到半秒）用
 * {@link View#LAYER_TYPE_SOFTWARE} 换兼容性，所有机型表现一致。像素风本来就不要抗锯齿，
 * 圆边是硬边的，软件绘制也够快。</p>
 *
 * <p><b>生命周期：</b>由 {@link #show(Activity, Bitmap, float, float)} 挂到 decor root 最上层；
 * 动画结束/视图被移除时 {@code removeView + recycle}，不留内存泄漏。</p>
 */
public class ThemeRevealView extends View {

    /** 扩散时长（毫秒）：零延时优化后压到 400ms，够看清又不拖沓 */
    private static final long DURATION = 400L;

    /** 旧主题整屏截图（由 {@link ThemeTransition} 交过来，本类负责回收） */
    private final Bitmap snapshot;
    /** 圆心 x（窗口坐标；快照与 View 都在 decor 坐标系里，原点一致） */
    private final float centerX;
    /** 圆心 y */
    private final float centerY;
    /** 填充旧截图的画笔（像素风：关抗锯齿、关位图过滤） */
    private final Paint paint = new Paint();
    /** 裁剪用路径：矩形 + 圆，EVEN_ODD 挖洞 */
    private final Path clipPath = new Path();
    /** 旧截图缩放到的目标矩形（整块 View） */
    private final RectF dstRect = new RectF();

    /** 当前扩散半径（像素） */
    private float radius;
    /** 实际生效的圆心（已做 0/0 兜底与边界夹取，onDraw 与 maxRadius 共用同一份） */
    private float drawCenterX = -1f;
    private float drawCenterY = -1f;
    /** 最大半径 = 圆心到最远角的距离（画到这时整个屏幕都是新页面） */
    private float maxRadius;
    /** 是否已经启动动画（避免 onSizeChanged 多次触发） */
    private boolean started;
    /** 正在播的动画；页面销毁时要取消 */
    private ValueAnimator animator;

    /**
     * 在 Activity 的 decor root 最上层播放一次圆形扩散。
     *
     * <p>只应由新页面在 {@code onCreate/setContentView} 之后调用；快照为空、
     * 页面已销毁、或者宽度为 0 等情况直接放弃（不影响主题切换本身）。</p>
     *
     * @param activity 新主题的页面（用来取 decor root）
     * @param snapshot 旧主题整屏截图（本方法接管所有权，最终会被 recycle）
     * @param cx       圆心 x（窗口坐标；0/0 时退化为屏幕中心）
     * @param cy       圆心 y
     */
    public static void show(Activity activity, Bitmap snapshot, float cx, float cy) {
        if (activity == null || snapshot == null || snapshot.isRecycled()) {
            if (snapshot != null && !snapshot.isRecycled()) {
                snapshot.recycle();
            }
            return;
        }
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) {
            snapshot.recycle();   // 拿不到 decor root（极少见），放弃动画，不影响功能
            return;
        }
        ThemeRevealView reveal = new ThemeRevealView(activity, snapshot, cx, cy);
        // DecorView 本身就是 FrameLayout：用 FrameLayout.LayoutParams 保证任何 OEM 都能正确铺满
        ((ViewGroup) decor).addView(reveal, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // 不在这里立刻开动画：decor 还没量出尺寸，等 onSizeChanged 拿到宽高后按对角线算半径
    }

    /** 私有构造：统一走 {@link #show(Activity, Bitmap, float, float)}，避免调用方忘记回收 */
    private ThemeRevealView(Context c, Bitmap snapshot, float cx, float cy) {
        super(c);
        this.snapshot = snapshot;
        this.centerX = cx;
        this.centerY = cy;
        paint.setAntiAlias(false);       // 像素风硬边圆
        paint.setFilterBitmap(false);    // 不插值，截图原样贴回来
        setWillNotDraw(false);
        // 过渡的 460ms 内吞掉触摸：防止用户连点按钮/点开新页面，导致动画叠加或状态错乱
        setClickable(true);
        // 强制软件层：保证「矩形减圆」的 clipPath 在所有 API/OEM 上都能正确裁剪
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
    }

    /**
     * 尺寸确定后启动动画：先算最大半径（圆心到四个角的最大距离），再让半径 0→max。
     */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (started || w <= 0 || h <= 0) {
            return;
        }
        started = true;
        startReveal(w, h);
    }

    /** 启动半径扩散动画 */
    private void startReveal(int w, int h) {
        // 圆心兜底：坐标是 0/0 或超出屏幕时，退化成屏幕中心（例如按钮被滚出可视区）
        float cx = centerX;
        float cy = centerY;
        if (cx <= 0f && cy <= 0f) {
            cx = w / 2f;
            cy = h / 2f;
        }
        cx = Math.max(0f, Math.min(w, cx));
        cy = Math.max(0f, Math.min(h, cy));
        drawCenterX = cx;
        drawCenterY = cy;
        // 到四个角的最大距离：保证动画结束时整屏都被"新主题"覆盖
        maxRadius = (float) Math.hypot(Math.max(cx, w - cx), Math.max(cy, h - cy));

        // 打点：从"点击"到"扩散真正开始"的总耗时（用于验证 ≤150ms 目标）
        long clickedAt = ThemeTransition.getPutAt();
        if (clickedAt > 0L) {
            AppLog.i("THEME", "圆形扩散开始：点击后 " + (SystemClock.uptimeMillis() - clickedAt) + "ms");
        }
        animator = ValueAnimator.ofFloat(0f, maxRadius);
        animator.setDuration(DURATION);
        animator.setInterpolator(new DecelerateInterpolator());   // 先快后慢，扩散感更自然
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                radius = (float) animation.getAnimatedValue();
                invalidate();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                finishAndRemove();
            }
        });
        animator.start();
    }

    /**
     * 画旧截图：只有「圆外」部分可见，圆内是透明的 → 露出下面真实的新主题页面。
     */
    @Override
    protected void onDraw(Canvas canvas) {
        if (snapshot == null || snapshot.isRecycled()) {
            return;
        }
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        // 半径已经超过对角线：整屏都是新页面，旧截图不用再画（也就不用每帧裁剪了）
        if (radius >= maxRadius) {
            return;
        }
        // 矩形 + 圆，EVEN_ODD：矩形算 1 次、圆内算 2 次（偶数）→ 圆内被挖空
        clipPath.reset();
        clipPath.setFillType(Path.FillType.EVEN_ODD);
        clipPath.addRect(0f, 0f, w, h, Path.Direction.CW);
        float cx = drawCenterX < 0f ? Math.max(0f, Math.min(w, centerX)) : drawCenterX;
        float cy = drawCenterY < 0f ? Math.max(0f, Math.min(h, centerY)) : drawCenterY;
        clipPath.addCircle(cx, cy, Math.max(0.01f, radius), Path.Direction.CW);

        int save = canvas.save();
        canvas.clipPath(clipPath);
        // 快照按 View 尺寸等比贴满（正常情况窗口尺寸不变，1:1 贴回；个别机型有误差也不会露白）
        dstRect.set(0f, 0f, w, h);
        canvas.drawBitmap(snapshot, null, dstRect, paint);
        canvas.restoreToCount(save);
    }

    /**
     * 动画结束：从 decor 上摘掉自己并回收整屏 Bitmap（越早回收越好，整屏 10MB 左右）。
     */
    private void finishAndRemove() {
        animator = null;
        android.view.ViewParent parent = getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(this);   // removeView 会触发 onDetachedFromWindow
        }
        recycleSnapshot();
    }

    /** 回收截图（幂等，避免重复 recycle 抛异常） */
    private void recycleSnapshot() {
        if (snapshot != null && !snapshot.isRecycled()) {
            snapshot.recycle();
        }
    }

    /**
     * 页面销毁 / 被移除时兜底：取消动画、回收 Bitmap，避免内存泄漏和回调到已销毁页面。
     */
    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        recycleSnapshot();
        super.onDetachedFromWindow();
    }
}
