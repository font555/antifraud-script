package com.example.antifraud.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import com.example.antifraud.R;
import com.example.antifraud.engine.AnalysisEngine;
import com.example.antifraud.engine.SettingsStore;

/**
 * 纯 Canvas 像素六维雷达图（反诈能力分析报告的核心图）。
 *
 * <p><b>画的是什么：</b>六边形 5 环网格 + 6 条轴 + 数据多边形（半透明品牌色填充 +
 * 2dp 描边 + 方块顶点）+ 轴外名称与分数。数据来自
 * {@link AnalysisEngine.Report#dims}，直接调 {@link #setDims(AnalysisEngine.Dim[])}。
 * 样本不足（{@code dim.enough == false}）的维度分数显示「—」，数据点画在圆心。</p>
 *
 * <p><b>像素风实现要点（和项目其它 Canvas 控件保持一致）：</b></p>
 * <ul>
 *   <li>全程 {@code setAntiAlias(false)}：网格线、数据描边、方块顶点都是硬边；</li>
 *   <li>顶点画成小方块（而不是圆点），描边用 {@code border_dark} 深墨，和勋章/书本语言一致；</li>
 *   <li>颜色全部走资源 token：{@code radar_fill}（半透明填充）/ {@code radar_grid}（网格与轴）/
 *       {@code brand}（数据描边与分数）/ {@code ink}（维度名）；浅色与千禧深色两套自动切换。</li>
 * </ul>
 *
 * <p><b>自适应：</b></p>
 * <ul>
 *   <li>正方形优先：父容器给宽度、高度 WRAP_CONTENT 时，本控件自己把高度量成宽度；
 *       标签区留白在控件内部，所以文字不会被裁切；</li>
 *   <li>迷你模式：边长小于 150dp（我的页入口卡片里的预览雷达）时自动隐藏轴外文字、
 *       半径占比放大，只保留网格 + 数据形状；</li>
 *   <li>大字模式：轴外文字字号封顶 1.5 倍（和 PixelDialog 一致），配合内部留白不裁切。</li>
 * </ul>
 *
 * <p><b>出场动画：</b>{@link #playIntro()} 从圆心向外展开（半径 0→1，350ms Decelerate）。
 * 页面创建后调一次即可；迷你预览不播动画（progress 默认就是 1）。</p>
 *
 * <p><b>谁在用：</b>{@link AnalysisReportActivity}（整宽正式雷达）、
 * {@link MineTabView}（120dp 预览雷达）。</p>
 */
public class RadarChartView extends View {

    /** 六个维度（六边形六个顶点） */
    private static final int AXES = 6;
    /** 六边形网格环数（不含最外圈顶点环之外的填充） */
    private static final int RINGS = 5;
    /** 出场动画时长（毫秒） */
    private static final long INTRO_MS = 350L;
    /** 轴外文字字号封顶倍数（和 PixelDialog 的弹窗封顶策略一致） */
    private static final float MAX_TEXT_SCALE = 1.5f;
    /** 迷你模式阈值（dp）：小于它就不画轴外文字 */
    private static final float COMPACT_DP = 150f;

    /** 没有数据时用的默认维度名，保证空状态占位雷达也有轴名 */
    private static final String[] DEFAULT_NAMES = {
            "识破力", "自控力", "止损力", "处置力", "知识面", "复盘力"
    };

    // ---- 画笔：全部关抗锯齿，像素风硬边 ----
    private final Paint gridPaint = new Paint();      // 网格线 / 轴线
    private final Paint fillPaint = new Paint();      // 数据多边形填充（半透明 token）
    private final Paint strokePaint = new Paint();    // 数据多边形描边
    private final Paint nodePaint = new Paint();      // 顶点方块
    private final Paint nodeBorderPaint = new Paint();// 顶点方块深色描边
    private final Paint namePaint = new Paint();      // 轴外维度名
    private final Paint scorePaint = new Paint();     // 轴外分数
    private final Path path = new Path();             // 复用的多边形路径

    /** 六个维度的数据（null 或长度不足时按默认名 + 空数据画） */
    private AnalysisEngine.Dim[] dims;

    /** 出场动画进度 0→1（默认 1 = 直接显示） */
    private float progress = 1f;
    /** 正在播的出场动画（View 被移除时要取消） */
    private ValueAnimator animator;

    /** 圆心 x（px） */
    private float cx;
    /** 圆心 y（px） */
    private float cy;
    /** 六边形外接圆半径（px） */
    private float radius;
    /** 是否迷你模式（尺寸太小，不画轴外文字） */
    private boolean compact;
    /** playIntro 等布局的重试次数（防止极端情况下无限 post） */
    private int introRetry;
    /** 六个轴的单位方向向量 x/y（i*60° - 90°，从正上方顺时针） */
    private final float[] dirX = new float[AXES];
    private final float[] dirY = new float[AXES];

    // ---- 主题色（从资源取，随浅色/千禧深色自动切换） ----
    private int cGrid;
    private int cFill;
    private int cBrand;
    private int cInk;
    private int cHint;
    private int cBorder;

    /** 代码里 new 出来的构造器 */
    public RadarChartView(Context c) {
        super(c);
        init(c);
    }

    /** XML 里声明的构造器 */
    public RadarChartView(Context c, AttributeSet a) {
        super(c, a);
        init(c);
    }

    /** XML 带默认 style 的构造器 */
    public RadarChartView(Context c, AttributeSet a, int defStyleAttr) {
        super(c, a, defStyleAttr);
        init(c);
    }

    /**
     * 统一初始化：取主题色、配画笔、算六个轴方向。
     *
     * @param c 控件 Context（已带当前主题 Configuration）
     */
    private void init(Context c) {
        cGrid = c.getColor(R.color.radar_grid);
        cFill = c.getColor(R.color.radar_fill);
        cBrand = c.getColor(R.color.brand);
        cInk = c.getColor(R.color.ink);
        cHint = c.getColor(R.color.ink_hint);
        cBorder = c.getColor(R.color.border_dark);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setColor(cGrid);
        gridPaint.setAntiAlias(false);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(cFill);
        fillPaint.setAntiAlias(false);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setColor(cBrand);
        strokePaint.setAntiAlias(false);

        nodePaint.setStyle(Paint.Style.FILL);
        nodePaint.setColor(cBrand);
        nodePaint.setAntiAlias(false);

        nodeBorderPaint.setStyle(Paint.Style.STROKE);
        nodeBorderPaint.setColor(cBorder);
        nodeBorderPaint.setAntiAlias(false);

        // 轴外文字：套项目像素字体，关抗锯齿（和 Ui.text 的渲染参数一致）
        namePaint.setAntiAlias(false);
        namePaint.setTypeface(Typefaces.pixel(c));
        namePaint.setFakeBoldText(true);
        scorePaint.setAntiAlias(false);
        scorePaint.setTypeface(Typefaces.pixel(c));
        scorePaint.setFakeBoldText(true);

        for (int i = 0; i < AXES; i++) {
            double rad = Math.toRadians(-90 + i * 60);   // 0 号轴朝正上方，顺时针排
            dirX[i] = (float) Math.cos(rad);
            dirY[i] = (float) Math.sin(rad);
        }
    }

    /**
     * 设置六个维度的数据（约定顺序：识破/自控/止损/处置/知识/复盘，由 engine 保证）。
     * 传 null 时画「空雷达」占位（空状态页用）。
     *
     * @param dims 六维数据；可为 null
     */
    public void setDims(AnalysisEngine.Dim[] dims) {
        this.dims = dims;
        progress = 1f;    // 刷新数据时直接显示，不重播动画
        invalidate();
    }

    /**
     * 播一次「半径 0→1 展开」出场动画（350ms，Decelerate）。
     * 重播会取消上一次动画；View 还没测量出尺寸时自动延后到有宽高再播。
     */
    public void playIntro() {
        if (getWidth() <= 0 || getHeight() <= 0) {
            if (introRetry < 3) {
                // 还没布局完：下一帧再试；最多重试 3 次，避免极端情况下无限 post
                introRetry++;
                post(new Runnable() {
                    @Override
                    public void run() {
                        playIntro();
                    }
                });
            }
            return;
        }
        introRetry = 0;
        if (animator != null) {
            animator.cancel();
        }
        progress = 0f;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(INTRO_MS);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                progress = (float) a.getAnimatedValue();
                invalidate();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                progress = 1f;
                animator = null;
                invalidate();
            }
        });
        animator.start();
    }

    /**
     * 测量：父容器给了明确高度就尊重它，否则把高度量成宽度（正方形）。
     * 这样布局里只写 {@code layout_height="wrap_content"} 也能得到正方形雷达。
     */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int wMode = MeasureSpec.getMode(widthMeasureSpec);
        int hMode = MeasureSpec.getMode(heightMeasureSpec);
        int w = MeasureSpec.getSize(widthMeasureSpec);
        if (wMode == MeasureSpec.UNSPECIFIED) {
            w = Ui.dp(getContext(), 280);
        }
        int h = hMode == MeasureSpec.EXACTLY ? MeasureSpec.getSize(heightMeasureSpec) : w;
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float min = Math.min(w, h);
        cx = w / 2f;
        cy = h / 2f;

        // 先按当前字号算出轴外文字的行高，才能判断标签区够不够、要不要收半径
        float density = getResources().getDisplayMetrics().density;
        float scale = Math.min(MAX_TEXT_SCALE, SettingsStore.fontScale(getContext()));
        namePaint.setTextSize(Math.min(11f * MAX_TEXT_SCALE, 11f * scale) * density);
        scorePaint.setTextSize(Math.min(12f * MAX_TEXT_SCALE, 12f * scale) * density);
        gridPaint.setStrokeWidth(Math.max(1f, Ui.dp(getContext(), 1)));
        strokePaint.setStrokeWidth(Math.max(2f, Ui.dp(getContext(), 2)));
        nodeBorderPaint.setStrokeWidth(Math.max(1f, Ui.dp(getContext(), 1)));

        float gap = Ui.dp(getContext(), 6);
        float lineH = Math.max(namePaint.descent() - namePaint.ascent(),
                scorePaint.descent() - scorePaint.ascent()) + Ui.dp(getContext(), 2);
        // 上下标签各占 2 行，加上间隙与安全边 = 非迷你模式下六边形上方/下方必须留出的高度
        float needTop = gap + lineH * 2f + Ui.dp(getContext(), 4);
        float half = min / 2f;
        boolean tooTight = half - needTop < min * 0.20f;
        compact = min < Ui.dp(getContext(), COMPACT_DP) || tooTight;
        if (compact) {
            radius = min * 0.40f;   // 迷你模式：不画文字，六边形尽量铺满
        } else {
            radius = min * 0.30f;   // 常规：六边形占短边 60%，四周留给名称/分数
            // 标签区放不下时收小半径（宁可图小一点，也不让轴外文字被裁切）
            radius = Math.min(radius, half - needTop);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null) {
            animator.cancel();   // 页面走了就别再回调 invalidate
            animator = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        float r = radius * progress;   // 出场动画：整体半径从 0 涨到 1

        // ---------- 1) 六边形网格（5 环） ----------
        for (int ring = 1; ring <= RINGS; ring++) {
            float rr = r * ring / RINGS;
            if (rr <= 0) {
                continue;
            }
            path.reset();
            for (int i = 0; i < AXES; i++) {
                float x = cx + dirX[i] * rr;
                float y = cy + dirY[i] * rr;
                if (i == 0) {
                    path.moveTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            path.close();
            canvas.drawPath(path, gridPaint);
        }

        // ---------- 2) 六条轴线 ----------
        for (int i = 0; i < AXES; i++) {
            canvas.drawLine(cx, cy, cx + dirX[i] * r, cy + dirY[i] * r, gridPaint);
        }

        // ---------- 3) 数据多边形（填充 + 2dp 描边 + 方块顶点） ----------
        if (dims != null && dims.length > 0) {
            path.reset();
            float[] px = new float[AXES];
            float[] py = new float[AXES];
            for (int i = 0; i < AXES; i++) {
                float ratio = ratioOf(i, r);
                float rr = radius * ratio * progress;
                px[i] = cx + dirX[i] * rr;
                py[i] = cy + dirY[i] * rr;
                if (i == 0) {
                    path.moveTo(px[i], py[i]);
                } else {
                    path.lineTo(px[i], py[i]);
                }
            }
            path.close();
            canvas.drawPath(path, fillPaint);     // 半透明填充
            canvas.drawPath(path, strokePaint);   // 2dp 品牌色描边
            // 顶点：小方块 + 深墨描边（像素风，不用圆点）
            float side = Math.max(4f, Ui.dp(getContext(), 4));
            for (int i = 0; i < AXES; i++) {
                if (!enoughOf(i)) {
                    continue;   // 样本不足的维度不画顶点，只留 0 半径
                }
                float half = side / 2f;
                canvas.drawRect(px[i] - half, py[i] - half, px[i] + half, py[i] + half, nodePaint);
                canvas.drawRect(px[i] - half, py[i] - half, px[i] + half, py[i] + half, nodeBorderPaint);
            }
        }

        // ---------- 4) 轴外名称 + 分数 ----------
        if (!compact) {
            drawLabels(canvas);
        }
    }

    /**
     * 画六组轴外标签：名称一行、分数一行。
     *
     * <p>对齐规则按轴的位置决定（上/下居中、右侧靠左、左侧靠右），
     * 标签块整体放在六边形外接圆外侧，所以不会压住数据多边形。</p>
     */
    private void drawLabels(Canvas canvas) {
        Context c = getContext();
        float gap = Ui.dp(c, 6);
        float nameH = namePaint.descent() - namePaint.ascent();
        float scoreH = scorePaint.descent() - scorePaint.ascent();
        float lineH = Math.max(nameH, scoreH) + Ui.dp(c, 2);
        float blockH = lineH * 2f;

        for (int i = 0; i < AXES; i++) {
            String name = nameOf(i);
            boolean enough = enoughOf(i);
            String score = enough ? String.valueOf(scoreOf(i)) : "—";

            float x;
            float blockTop;
            if (i == 0) {
                // 正上方：名称+分数整体压在六边形上方
                x = cx;
                blockTop = cy - radius - gap - blockH;
            } else if (i == 3) {
                // 正下方
                x = cx;
                blockTop = cy + radius + gap;
            } else if ((i >= 1 && i <= 2)) {
                // 右侧两个轴：文字左对齐，从六边形右边往外排
                x = cx + Math.abs(dirX[i]) * radius + gap;
                blockTop = cy + dirY[i] * radius - blockH / 2f;
            } else {
                // 左侧两个轴：文字右对齐
                x = cx - Math.abs(dirX[i]) * radius - gap;
                blockTop = cy + dirY[i] * radius - blockH / 2f;
            }

            Paint.Align align;
            if (i == 0 || i == 3) {
                align = Paint.Align.CENTER;
            } else if (i == 1 || i == 2) {
                align = Paint.Align.LEFT;
            } else {
                align = Paint.Align.RIGHT;
            }
            namePaint.setTextAlign(align);
            scorePaint.setTextAlign(align);
            namePaint.setColor(cInk);
            scorePaint.setColor(enough ? cBrand : cHint);

            // 名称：块的第 1 行；分数：块的第 2 行（分数用品牌色，样本不足用灰色 —）
            canvas.drawText(name, x, blockTop - namePaint.ascent(), namePaint);
            canvas.drawText(score, x, blockTop + lineH - scorePaint.ascent(), scorePaint);
        }
    }

    /**
     * 第 i 维的数据比例 0..1（样本不足按 0 处理）。
     *
     * @param i 维度下标
     * @param r 当前半径（未使用，保留参数方便以后按半径做特殊布局）
     * @return 0..1
     */
    private float ratioOf(int i, float r) {
        if (dims == null || i >= dims.length || dims[i] == null || !dims[i].enough) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, dims[i].score / 100f));
    }

    /** 第 i 维是否有足够样本 */
    private boolean enoughOf(int i) {
        return dims != null && i < dims.length && dims[i] != null && dims[i].enough;
    }

    /** 第 i 维分数（无数据返回 0） */
    private int scoreOf(int i) {
        if (dims == null || i >= dims.length || dims[i] == null) {
            return 0;
        }
        return dims[i].score;
    }

    /** 第 i 维名称（无数据回退默认轴名） */
    private String nameOf(int i) {
        if (dims != null && i < dims.length && dims[i] != null
                && dims[i].name != null && !dims[i].name.isEmpty()) {
            return dims[i].name;
        }
        return DEFAULT_NAMES[i];
    }
}
