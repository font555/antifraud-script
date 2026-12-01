package com.example.antifraud.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import com.example.antifraud.R;
import com.example.antifraud.engine.SettingsStore;

/**
 * 太阳 / 月亮主题切换按钮：纯 Canvas 手绘的像素小按钮，点一下「太阳落下、月亮升起」，
 * 动画播完再真正切主题。
 *
 * <p><b>外观：</b>外圈是一块像素小面板（0 圆角 + 2dp 深色描边 + 左上 bevel 高光），
 * 里面用像素格子画太阳（中心方块 + 8 根射线）或月亮（缺角月牙 + 小星星）。
 * 面板底保证按钮放在首页轮播图这种复杂背景上也看得清（和千禧 millennium 的键帽语言一致）。</p>
 *
 * <p><b>状态：</b>读 {@link Ui#isNight(Context)}：浅色画太阳、深色画月亮。
 * 「跟随系统」模式下显示的就是当前实际外观；点一下会变成明确的「深色 / 浅色」模式
 * （由宿主的 toggleTheme() 写入 SettingsStore）。</p>
 *
 * <p><b>点击时序（零延时）：</b>点击的<b>同一帧</b>立刻回调宿主切主题（截旧页面快照 + recreate），
 * 同时做 120ms 的按压反馈与图标快速淡变。旧版是"先播 380ms 图标动画、结束才切主题"，
 * 体感固定慢半秒；现在把真正的工作提前到点击瞬间，扩散动画尽早开始。</p>
 *
 * <p><b>谁在用：</b>{@link HomeTabView}（首页右上角）和 {@link MineTabView}（个人卡右侧）。
 * 按钮尺寸由 {@link #sizePx(Context)} 按字号放大（封顶 1.4 倍），避免超大字号下挤爆布局。</p>
 *
 * <p><b>零依赖：</b>不用图片、不用矢量图、不引第三方库；所有像素都是 Canvas 画的矩形。</p>
 */
public class ThemeToggleView extends View {

    /**
     * 图标淡变时长（毫秒）：只做"视觉上立刻切换"的快速交叉淡变。
     *
     * <p>主题切换以点击瞬间的圆形扩散为主，太阳/月亮图标本身不等动画播完——
     * 页面马上就会 recreate，所以这里 120ms 只是按下后的兜底视觉。</p>
     */
    private static final long ICON_FADE_DURATION = 120L;
    /** 按钮跟随字号放大的上限：超过 1.4 倍会把首页/个人卡挤变形 */
    private static final float MAX_SCALE = 1.4f;
    /** 像素图标是 9×9 的格子（u = 一格边长），和头像/书本的像素单位思路一致 */
    private static final int GRID = 9;

    /** 像素太阳图案：中心 3×3 方块 + 上下左右 + 4 条斜向短射线（'#' = 像素格） */
    private static final String[] SUN = {
            "....#....",
            ".#..#..#.",
            "..#...#..",
            "...###...",
            "##.###.##",
            "...###...",
            "..#...#..",
            ".#..#..#.",
            "....#...."
    };

    /** 像素月亮图案：左半圆的月牙（开口朝右），下面再单独点一颗小星星 */
    private static final String[] MOON = {
            "..######.",
            ".####....",
            "###......",
            "###......",
            "###......",
            "###......",
            "###......",
            ".####....",
            "..######."
    };

    /** 月牙旁边的小星星：5 个像素拼成"＋"形（相对 9×9 格子的坐标） */
    private static final int[][] STAR = {{6, 1}, {5, 2}, {6, 2}, {7, 2}, {6, 3}};

    private final Paint paint = new Paint();   // 像素风：全程关抗锯齿，保留硬边
    /** 当前主题是不是深色（决定画太阳还是月亮；跟随系统时按系统实际外观） */
    private boolean night;
    /** 是否正在播过渡动画（播放期间忽略点击，防重复触发） */
    private boolean animating;
    /** 是否已经触发过切换（防连点；页面马上 recreate，通常只会置位一次） */
    private boolean switching;
    /** 动画进度 0→1（0 = 旧图标，1 = 新图标） */
    private float progress;

    /** 动画结束后要通知宿主做什么 + 按钮圆心（用于圆形扩散过渡） */
    private OnToggleListener onToggleListener;
    /** 当前正在播的过渡动画（View 被销毁/摘下时要取消，避免回调到已销毁的页面） */
    private ValueAnimator animator;

    // 下面这些颜色都在构造/状态刷新时从资源取（不缓存 static），跟随主题切换
    private int panelFill;    // 面板底色（浅色 = 卡片米色；深色 = 千禧炭灰 panel）
    private int panelBorder;  // 2dp 描边（border_dark）
    private int panelHi;      // 左上 bevel 高光（line）
    private int sunColor;     // 太阳（gold）
    private int moonColor;    // 月亮（ink：浅色下深褐、深色下羊皮纸白）
    private int starColor;    // 星星（gold）

    /**
     * 代码里 new 出来的构造器（首页/我的页都用它）。
     *
     * @param c 任意 Context（Activity 的 Context，能拿到当前主题的资源）
     */
    public ThemeToggleView(Context c) {
        super(c);
        init();
    }

    /** XML 里声明的构造器（本项目暂未在布局里用，保留完整三构造避免以后踩坑） */
    public ThemeToggleView(Context c, AttributeSet a) {
        super(c, a);
        init();
    }

    /** XML 带默认 style 的构造器 */
    public ThemeToggleView(Context c, AttributeSet a, int defStyleAttr) {
        super(c, a, defStyleAttr);
        init();
    }

    /** 统一初始化：像素画笔 + 可点 + 从主题取色 + 无障碍文案 */
    private void init() {
        setClickable(true);
        setFocusable(true);
        paint.setAntiAlias(false);   // 关抗锯齿：像素块边缘要硬
        paint.setStyle(Paint.Style.FILL);
        // 点击：立刻回调宿主切主题（同一帧），图标只做 120ms 快速淡变
        setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                handleClick();
            }
        });
        refreshState();
    }

    /**
     * 按钮的标准尺寸：44dp 起，按用户字号档位放大，但封顶 1.4 倍。
     *
     * <p>为什么不用 SettingsStore.scaleBox（封顶 1.9）：这个按钮要放在首页右上角和
     * 个人卡右侧，1.9 倍会挤占内容；1.4 倍已经能保证「超大」字号下手指点得到。</p>
     *
     * @param c 任意 Context
     * @return 按钮边长（像素）
     */
    public static int sizePx(Context c) {
        return sizePx(c, 44);
    }

    /**
     * 指定标准字号下的基准边长的尺寸计算（首页书架标题行用 38dp 的小一号）。
     *
     * @param c      任意 Context
     * @param baseDp 标准字号下的边长（dp）
     * @return 按字号放大、封顶 1.4 倍后的像素边长
     */
    public static int sizePx(Context c, float baseDp) {
        float scale = Math.max(1f, Math.min(MAX_SCALE, SettingsStore.fontScale(c)));
        return Math.round(Ui.dp(c, baseDp) * scale);
    }

    /**
     * 动画结束回调：把按钮中心在<b>窗口坐标</b>里的位置交给宿主。
     *
     * <p>坐标用 {@link #getLocationInWindow(int[])}（window 与 decor 同原点），
     * 而不是 {@code getLocationOnScreen}，这样和整屏截图的坐标系一致，不会因为状态栏高度偏掉。</p>
     */
    public interface OnToggleListener {
        /**
         * @param centerX 按钮中心 x（窗口坐标 = 快照/decor 坐标）
         * @param centerY 按钮中心 y
         */
        void onToggle(float centerX, float centerY);
    }

    /** 设置动画结束后的回调（宿主用它切主题，并把圆心交给圆形扩散过渡） */
    public void setOnToggleListener(OnToggleListener listener) {
        this.onToggleListener = listener;
    }

    /**
     * 取按钮中心在窗口中的坐标；量不到（0/0，例如按钮还没上屏）时退化为屏幕中心。
     *
     * @return 长度 2 的数组：[0]=x，[1]=y
     */
    private float[] centerInWindow() {
        int[] loc = new int[2];
        getLocationInWindow(loc);
        float cx = loc[0] + getWidth() / 2f;
        float cy = loc[1] + getHeight() / 2f;
        if (cx <= 0f && cy <= 0f) {
            // 还没有窗口坐标：退化成屏幕中心，至少保证扩散动画从屏幕中间开始
            cx = getResources().getDisplayMetrics().widthPixels / 2f;
            cy = getResources().getDisplayMetrics().heightPixels / 2f;
        }
        return new float[]{cx, cy};
    }

    /**
     * 重新读一次当前主题状态：刷新图标、颜色、无障碍描述并重画。
     * 宿主在页面重建/回到前台时调用（本类也会在 onAttachedToWindow 自动调一次）。
     */
    public void refreshState() {
        Context c = getContext();
        night = Ui.isNight(c);                         // 跟随系统时按系统实际外观
        panelFill = c.getColor(R.color.card);          // 浅色米色面板 / 深色千禧 panel
        panelBorder = c.getColor(R.color.border_dark); // 2dp 深色描边（深色下是 mil_line 黑边）
        panelHi = c.getColor(R.color.line);            // 左上高光（深色下是 mil_hi 亮线）
        sunColor = c.getColor(R.color.gold);           // 太阳：农场金/千禧琥珀
        moonColor = c.getColor(R.color.ink);           // 月亮：墨色/羊皮纸白
        starColor = c.getColor(R.color.gold);
        // 无障碍：读屏用户听到的是"点一下会发生什么"，不是图标本身
        setContentDescription(night ? "切换到浅色模式" : "切换到深色模式");
        invalidate();
    }

    /** 页面挂到窗口时自动同步一次状态（主题重建后新实例也能显示正确图标） */
    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refreshState();
    }

    /**
     * 画整个按钮：面板底 → 图标（动画中同时画旧/新两个图标）。
     */
    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        paint.setAlpha(255);   // 每次重画先复位透明度（上一次动画可能把它改小）

        // 面板做一次轻微按压反馈：动画中段缩到 95%，结束回 100%（0 圆角、不模糊）
        float pulse = animating ? (1f - 0.05f * (float) Math.sin(Math.PI * progress)) : 1f;
        int save = canvas.save();
        canvas.scale(pulse, pulse, w / 2f, h / 2f);
        drawPanel(canvas, w, h);
        canvas.restoreToCount(save);

        // 图标区：扣掉面板描边和内边距后剩下的正方形
        float density = getResources().getDisplayMetrics().density;
        float border = Math.max(2f, density * 2f);       // 2dp 描边（至少 2px）
        float pad = Math.max(2f, density * 3f);          // 图标与面板边之间的留白
        float side = Math.min(w, h) - 2f * (border + pad);
        if (side <= 0) {
            return;
        }
        float u = side / GRID;                            // 一个像素格的边长
        float ox = (w - u * GRID) / 2f;                   // 图案左上角（水平居中）
        float oy = (h - u * GRID) / 2f;

        if (!animating) {
            // 静止态：浅色画太阳、深色画月亮
            paint.setAlpha(255);
            drawPattern(canvas, night ? MOON : SUN, night ? moonColor : sunColor, ox, oy, u, 255);
            if (night) {
                drawStar(canvas, ox, oy, u, 255);
            }
            return;
        }

        // 动画态（120ms 快速交叉淡变）：旧图标淡出、新图标淡入；不再做大幅位移/缩放，
        // 因为真正的"扩散"由新页面上的圆形过渡负责，图标动画只做点击瞬间的即时反馈。
        String[] out = night ? MOON : SUN;                // 旧的（当前显示）
        String[] in = night ? SUN : MOON;                 // 新的（即将切换成）
        int outColor = night ? moonColor : sunColor;
        int inColor = night ? sunColor : moonColor;
        drawIcon(canvas, out, outColor, 1f - progress, 1f, ox, oy, u, 0f, 0f);
        drawIcon(canvas, in, inColor, progress, 1f, ox, oy, u, 0f, 0f);
    }

    /**
     * 画像素面板底：实色面 + 2dp 深色描边 + 左上 1 格 bevel 高光。
     * 全部是实心矩形（0 圆角、无阴影模糊），和千禧键帽语言一致。
     */
    private void drawPanel(Canvas canvas, int w, int h) {
        float density = getResources().getDisplayMetrics().density;
        float border = Math.max(2f, density * 2f);
        float inset = 0f;
        // 面板面
        paint.setColor(panelFill);
        canvas.drawRect(inset, inset, w - inset, h - inset, paint);
        // 2dp 描边
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(border);
        paint.setColor(panelBorder);
        canvas.drawRect(border / 2f, border / 2f, w - border / 2f, h - border / 2f, paint);
        paint.setStyle(Paint.Style.FILL);
        // 左上 bevel 高光：1 格高/宽的两条短亮线，模拟光从左上打过来
        paint.setColor(panelHi);
        float t = Math.max(1f, border);
        canvas.drawRect(border, border, w - border, border + t, paint);
        canvas.drawRect(border, border, border + t, h - border, paint);
    }

    /**
     * 画一个图标图案，可带透明度 / 缩放 / 上下位移（动画用）。
     */
    private void drawIcon(Canvas canvas, String[] pattern, int color,
                          float alpha, float scale, float ox, float oy, float u,
                          float dx, float dy) {
        if (alpha <= 0f) {
            return;   // 完全透明就不画，省得白跑一遍格子
        }
        int a = Math.round(Math.max(0f, Math.min(1f, alpha)) * 255f);
        float cx = ox + u * GRID / 2f;
        float cy = oy + u * GRID / 2f;
        int save = canvas.save();
        canvas.translate(dx, dy);
        canvas.scale(scale, scale, cx, cy);
        drawPattern(canvas, pattern, color, ox, oy, u, a);
        // 动画里的月亮升起时，星星也跟着一起画（同一个透明度/缩放）
        if (pattern == MOON) {
            drawStar(canvas, ox, oy, u, a);
        }
        canvas.restoreToCount(save);
    }

    /**
     * 把 9×9 的字符串图案画成一格一格的实心方块。
     *
     * @param canvas  画布
     * @param pattern 9 行、每行 9 个字符（'#' = 画，其它 = 空）
     * @param color   像素颜色
     * @param ox      图案左上角 x
     * @param oy      图案左上角 y
     * @param u       一格边长
     */
    private void drawPattern(Canvas canvas, String[] pattern, int color,
                             float ox, float oy, float u, int alpha) {
        paint.setColor(color);
        paint.setAlpha(alpha);   // 注意：setColor 会把 alpha 重置为 255，所以顺序必须是先色后 alpha
        for (int row = 0; row < pattern.length; row++) {
            String line = pattern[row];
            for (int col = 0; col < line.length(); col++) {
                if (line.charAt(col) == '#') {
                    float x = ox + col * u;
                    float y = oy + row * u;
                    canvas.drawRect(x, y, x + u, y + u, paint);
                }
            }
        }
    }

    /** 画月牙旁边的小星星（金色 "＋" 形 5 格） */
    private void drawStar(Canvas canvas, float ox, float oy, float u, int alpha) {
        paint.setColor(starColor);
        paint.setAlpha(alpha);
        for (int[] p : STAR) {
            float x = ox + p[0] * u;
            float y = oy + p[1] * u;
            canvas.drawRect(x, y, x + u, y + u, paint);
        }
    }

    /**
     * 点击处理：<b>同一帧立刻</b>把圆心交给宿主去切主题，图标只做 120ms 快速淡变。
     *
     * <p><b>为什么不等动画（旧版 380ms 是体感延迟的主因）：</b>主题切换真正的工作
     * （截快照 + Activity recreate + 新页面圆形扩散）越早开始，用户体感越快；
     * 旧版要先播完太阳/月亮的退场动画才回调，等于固定白等 380ms。现在：</p>
     * <ol>
     *   <li>点击 → 先量圆心（此时按钮还在窗口里，晚了就量不到）；</li>
     *   <li>立刻做按压反馈（0.92 → 1，约 120ms，纯视觉；页面通常马上就重建了）；</li>
     *   <li>立刻回调宿主：截图 + recreate 从这一帧就开始，不再等任何动画；</li>
     *   <li>同时启动 120ms 图标淡变：如果重建比预期慢，用户至少能看到图标的即时变化。</li>
     * </ol>
     * <p>防连点：{@code switching} 置位后忽略后续点击（页面马上重建，通常只有一次）。</p>
     */
    private void handleClick() {
        if (switching) {
            return;   // 已经在切主题，忽略重复点击
        }
        switching = true;

        // 1) 先量圆心：这时候按钮还挂在窗口里；回调里会立刻截旧页面快照
        float[] center = centerInWindow();

        // 2) 立刻按压反馈（仅视觉，60ms 按下 + 60ms 弹回，共约 120ms）
        animate().cancel();
        animate().scaleX(0.92f).scaleY(0.92f).setDuration(60)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        animate().scaleX(1f).scaleY(1f).setDuration(60).start();
                    }
                }).start();

        // 3) 立刻回调宿主：从点击这一帧开始截图 + recreate，不再白等 380ms
        if (onToggleListener != null) {
            onToggleListener.onToggle(center[0], center[1]);
        }

        // 4) 图标 120ms 快速交叉淡变（页面重建通常比这更快，作为兜底视觉）
        animating = true;
        progress = 0f;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(ICON_FADE_DURATION);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                progress = (float) animation.getAnimatedValue();
                invalidate();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                animating = false;
                progress = 0f;
                night = !night;
                setContentDescription(night ? "切换到浅色模式" : "切换到深色模式");
                invalidate();
            }
        });
        animator.start();
    }

    /** View 被销毁/移出窗口：取消动画，避免动画结束后回调到已经销毁的页面 */
    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();     // cancel 会走 onAnimationCancel → 结束时不切主题
            animator = null;
        }
        animating = false;
        progress = 0f;
        super.onDetachedFromWindow();
    }
}
