package com.example.antifraud.ui;

import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.antifraud.R;
import com.example.antifraud.engine.AnalysisEngine;
import com.example.antifraud.engine.SettingsStore;

import java.util.Calendar;
import java.util.List;

/**
 * 反诈能力分析报告页：把 {@link AnalysisEngine#compute} 的六维报告渲染成一张可视化报告。
 *
 * <p><b>从哪里进来：</b>{@link MineTabView}（我的 → 反诈分析报告 → 查看全部）。</p>
 *
 * <p><b>页面结构（从上到下，契约 §3）：</b></p>
 * <ol>
 *   <li><b>综合卡</b>：大分数 + 等级方块徽章（S/A/B/C）+ 类型 + summary + 「基于 N 局 · 更新于今天」；</li>
 *   <li><b>能力雷达</b>：整宽正方形 {@link RadarChartView}，首次进入播 350ms 展开动画；</li>
 *   <li><b>六维明细</b>：每行「名称 / 进度条 / 分数 / 一句点评」，样本不足的维度分数显示
 *       「样本不足」、进度条为空；</li>
 *   <li><b>最近 5 局趋势</b>：高风险次数柱 + 本局损失柱（像素方块柱状图，旧→新）；</li>
 *   <li><b>下一步建议</b>：逐条编号的建议文案；</li>
 *   <li><b>隐私说明</b>：数据只存本机、不联网、零权限。</li>
 * </ol>
 *
 * <p><b>空状态（0 局）</b>：只显示占位雷达（五环六轴 + 默认维度名 + 「—」）+
 * 「先完成一局，报告就会长出来」+ 「去玩一局」按钮（点后 finish 回「我的」页，
 * 由用户自己切到剧本页选一本）。</p>
 *
 * <p><b>数据来源：</b>只调冻结的 {@link AnalysisEngine#compute}，
 * 不直接读 SharedPreferences / RunHistoryStore；本页只读展示，不改任何数据。
 * engine 出任何异常都降级成空状态，绝不让「我的」页点进来就崩。</p>
 *
 * <p><b>大字号：</b>文字用 sp 交给 fontScale；卡片内边距、进度条高度、徽章边长、
 * 趋势柱高度都用 {@link SettingsStore#scaleBox} 放大（封顶 1.9 倍）；
 * 排名/分数等大数字用 px 封顶（1.5 倍）避免把综合卡撑破。</p>
 */
public class AnalysisReportActivity extends BaseActivity {

    /** 综合分大数字的基础字号（sp）：一眼能看见但不会挤爆卡片 */
    private static final float SCORE_BASE_SP = 40f;
    /** 综合分大数字的字号上限（sp）：超大字号档下也不撑破综合卡 */
    private static final float SCORE_MAX_SP = 54f;
    /** 页面内普通文字的字号封顶倍数（和 PixelDialog/弹窗保持一致） */
    private static final float MAX_TEXT_SCALE = 1.5f;
    /** 趋势图每根柱子最多叠几块像素块 */
    private static final int TREND_MAX_BLOCKS = 6;

    /** 有数据时的内容容器（综合卡/雷达/明细/趋势/建议都 add 到这里） */
    private LinearLayout llContent;
    /** 空状态容器（0 局） */
    private LinearLayout llEmpty;
    /** 顶部副标题「基于已完成的 N 局剧本 · 更新于今天」 */
    private TextView tvSubtitle;
    /** 空状态里的占位雷达 */
    private RadarChartView radarEmpty;
    /** 有数据时的正式雷达（首次创建时播展开动画） */
    private RadarChartView radarMain;
    /** 雷达出场动画是否已经播过（切回前台刷新数据不再重播） */
    private boolean introPlayed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_analysis);
        Ui.insetContent(this);   // Android 15+ 边到边适配

        llContent = findViewById(R.id.ll_content);
        llEmpty = findViewById(R.id.ll_empty);
        tvSubtitle = findViewById(R.id.tv_subtitle);
        radarEmpty = findViewById(R.id.radar_empty);

        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
                overridePendingTransition(R.anim.page_in, R.anim.page_out);
            }
        });
        // 空状态「去玩一局」：返回「我的」页（用户从底部 Tab 切到剧本页自己挑一本）
        findViewById(R.id.btn_play).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
                overridePendingTransition(R.anim.page_in, R.anim.page_out);
            }
        });
    }

    /** 回到前台重算一次：可能刚打完一局、刚解锁成就，报告数字要更新 */
    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    // ---------------- 数据 → 页面 ----------------

    /**
     * 算报告并渲染：空数据显示空状态，有数据显示完整报告。
     * engine 抛任何 RuntimeException 都按空状态处理（报告页不能崩）。
     */
    private void refresh() {
        AnalysisEngine.Report report;
        try {
            report = AnalysisEngine.compute(this);
        } catch (RuntimeException e) {
            report = null;
        }
        if (report == null || report.empty || report.runCount <= 0) {
            showEmpty();
            return;
        }
        showReport(report);
    }

    /** 渲染完整报告：综合卡 → 雷达 → 六维明细 → 最近 5 局趋势 → 下一步建议 */
    private void showReport(AnalysisEngine.Report report) {
        llEmpty.setVisibility(View.GONE);
        llContent.setVisibility(View.VISIBLE);
        tvSubtitle.setText("基于已完成的 " + report.runCount + " 局剧本" + updatedText(report.updatedAt));

        llContent.removeAllViews();   // 幂等：重复刷新不叠层
        addCompositeCard(report);
        addRadar(report);
        addDims(report);
        addTrend(report);
        addSuggestions(report);
    }

    /** 空状态：占位雷达 + 引导文案 + 去玩一局 */
    private void showEmpty() {
        llContent.removeAllViews();
        llContent.setVisibility(View.GONE);
        llEmpty.setVisibility(View.VISIBLE);
        tvSubtitle.setText("还没有对局记录 · 完成一局后自动生成");
        radarEmpty.setDims(null);   // null = 画空网格（五环六轴 + 默认轴名 + —）
        if (!introPlayed) {
            introPlayed = true;
            radarEmpty.post(new Runnable() {
                @Override
                public void run() {
                    radarEmpty.playIntro();
                }
            });
        }
    }

    /**
     * 最近一局的日期文案：今天显示「更新于今天」，更早显示「更新于 M月d日」。
     *
     * @param updatedAt 最近一局时间戳（毫秒）；0 表示没有
     * @return 拼接用的副标题后缀（含前导分隔符）；无时间返回空串
     */
    private String updatedText(long updatedAt) {
        if (updatedAt <= 0) {
            return "";
        }
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(updatedAt);
        boolean today = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR);
        if (today) {
            return " · 更新于今天";
        }
        return " · 更新于 " + (then.get(Calendar.MONTH) + 1) + "月"
                + then.get(Calendar.DAY_OF_MONTH) + "日";
    }

    // ---------------- ① 综合卡 ----------------

    /**
     * 综合卡：大分数 + 等级方块徽章 + 类型 + summary + 基于 N 局。
     * 竖排布局，超大字号下会自动换行（不会把徽章挤出卡片）。
     *
     * @param report 报告
     */
    private void addCompositeCard(AnalysisEngine.Report report) {
        LinearLayout card = sectionCard();

        // 第一行：左「综合评分 + 大分数」，右「等级方块徽章」
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.BOTTOM);

        LinearLayout scoreCol = new LinearLayout(this);
        scoreCol.setOrientation(LinearLayout.VERTICAL);
        scoreCol.addView(Ui.text(this, "综合评分", 10, R.color.ink_hint));

        LinearLayout scoreRow = new LinearLayout(this);
        scoreRow.setOrientation(LinearLayout.HORIZONTAL);
        scoreRow.setGravity(Gravity.BOTTOM);
        TextView score = Ui.text(this, String.valueOf(clamp(report.overall)), SCORE_BASE_SP, R.color.brand);
        capText(score, SCORE_BASE_SP, SCORE_MAX_SP);   // 大数字封顶，超大字号下不撑破卡片
        scoreRow.addView(score);
        TextView total = Ui.text(this, "/100", 10, R.color.ink_hint);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Ui.dp(this, 2);
        tlp.bottomMargin = SettingsStore.scaleBox(this, Ui.dp(this, 5));
        scoreRow.addView(total, tlp);
        scoreCol.addView(scoreRow);
        row.addView(scoreCol, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 中间吃空白的弹簧，把等级徽章顶到最右
        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // 等级方块徽章：px_button 底（浅色品牌红 / 深色千禧暖橙键帽）+ on_brand 字
        TextView badge = new TextView(this);
        Ui.pixel(badge);
        badge.setText(safe(report.grade));
        badge.setGravity(Gravity.CENTER);
        badge.setMaxLines(1);
        badge.setTextColor(getColor(R.color.on_brand));
        badge.setBackgroundResource(R.drawable.px_button);
        int badgeSide = Math.round(Ui.dp(this, 52) * Math.min(1.4f, SettingsStore.fontScale(this)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(badgeSide, badgeSide);
        row.addView(badge, blp);
        card.addView(row);

        // 类型
        TextView type = Ui.text(this, "类型：" + safe(report.typeLabel), 12, R.color.ink);
        LinearLayout.LayoutParams typeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        typeLp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 8));
        card.addView(type, typeLp);

        // 分隔线 + summary
        View line = new View(this);
        line.setBackgroundColor(getColor(R.color.divider));
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(2, Ui.dp(this, 2)));
        lineLp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 10));
        lineLp.bottomMargin = SettingsStore.scaleBox(this, Ui.dp(this, 8));
        card.addView(line, lineLp);

        TextView summary = Ui.text(this, safe(report.summary), 11, R.color.ink_secondary);
        summary.setLineSpacing(SettingsStore.scaleBox(this, Ui.dp(this, 4)), 1f);
        card.addView(summary);

        // 底部 meta：基于 N 局 + 更新时间
        TextView meta = Ui.text(this, "基于 " + report.runCount + " 局剧本" + updatedText(report.updatedAt),
                9, R.color.ink_hint);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 6));
        card.addView(meta, metaLp);

        addToContent(card, 0, 14);
    }

    // ---------------- ② 能力雷达 ----------------

    /**
     * 能力雷达：整宽正方形，首次进入播 350ms 展开动画。
     *
     * @param report 报告
     */
    private void addRadar(AnalysisEngine.Report report) {
        addToContent(sectionTitle("能力雷达"), 0, 6);
        radarMain = new RadarChartView(this);
        radarMain.setDims(report.dims);
        addToContent(radarMain, 0, 14);
        if (!introPlayed) {
            introPlayed = true;
            radarMain.post(new Runnable() {
                @Override
                public void run() {
                    radarMain.playIntro();
                }
            });
        }
    }

    // ---------------- ③ 六维明细 ----------------

    /**
     * 六维明细：每行 = 名称 + 进度条 + 分数 + 点评；样本不足的维度：
     * 分数位置显示「样本不足」，进度条留空。
     *
     * @param report 报告
     */
    private void addDims(AnalysisEngine.Report report) {
        addToContent(sectionTitle("六维明细"), 0, 8);
        AnalysisEngine.Dim[] dims = report.dims;
        if (dims == null || dims.length == 0) {
            addToContent(Ui.text(this, "暂无维度数据", 10, R.color.ink_hint), 0, 8);
            return;
        }
        int nameWidth = SettingsStore.scaleBox(this, Ui.dp(this, 62));   // 三字维度名对齐用
        int barHeight = Math.max(6, SettingsStore.scaleBox(this, Ui.dp(this, 10)));
        for (AnalysisEngine.Dim dim : dims) {
            if (dim == null) {
                continue;
            }
            boolean enough = dim.enough;
            int score = clamp(dim.score);

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);

            // 第一行：名称 / 进度条 / 分数
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView name = Ui.text(this, safe(dim.name), 12, R.color.ink);
            name.setMaxLines(1);
            name.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(name, new LinearLayout.LayoutParams(
                    nameWidth, LinearLayout.LayoutParams.WRAP_CONTENT));

            // 像素进度条：轨道 + 按分数比例的两个 weight 子 View
            LinearLayout bar = new LinearLayout(this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setBackgroundColor(getColor(R.color.progress_track));
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    0, barHeight, 1f);
            barLp.leftMargin = SettingsStore.scaleBox(this, Ui.dp(this, 6));
            head.addView(bar, barLp);
            int fill = enough ? score : 0;
            if (fill > 0) {
                View fillView = new View(this);
                fillView.setBackgroundColor(getColor(R.color.brand));
                bar.addView(fillView, new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, fill));
            }
            if (fill < 100) {
                View rest = new View(this);
                rest.setBackgroundColor(0x00000000);   // 透明：露出轨道底
                bar.addView(rest, new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 100 - fill));
            }

            TextView scoreTv;
            if (enough) {
                scoreTv = Ui.text(this, String.valueOf(score), 12, R.color.ink);
                scoreTv.setGravity(Gravity.END);
            } else {
                scoreTv = Ui.text(this, "样本不足", 9, R.color.ink_hint);
                scoreTv.setGravity(Gravity.END);
            }
            LinearLayout.LayoutParams scoreLp = new LinearLayout.LayoutParams(
                    SettingsStore.scaleBox(this, Ui.dp(this, 46)),
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            scoreLp.leftMargin = SettingsStore.scaleBox(this, Ui.dp(this, 8));
            head.addView(scoreTv, scoreLp);
            box.addView(head);

            // 第二行：一句点评（样本不足也保留点评，帮用户知道怎么补）
            TextView comment = Ui.text(this, safe(dim.comment), 10, R.color.ink_hint);
            comment.setLineSpacing(SettingsStore.scaleBox(this, Ui.dp(this, 3)), 1f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 4));
            box.addView(comment, clp);

            addToContent(box, 0, 10);
        }
    }

    // ---------------- ④ 最近 5 局趋势 ----------------

    /**
     * 最近 5 局趋势：两行像素方块柱状图（高风险次数 / 本局损失），旧→新从左往右。
     *
     * @param report 报告
     */
    private void addTrend(AnalysisEngine.Report report) {
        addToContent(sectionTitle("最近 5 局趋势"), 0, 8);
        LinearLayout card = sectionCard();

        // 图例：品牌色 = 高风险次数，金色 = 本局损失；FlowLayout 超大字号下自动折行
        FlowLayout legend = new FlowLayout(this);
        legend.setGaps(SettingsStore.scaleBox(this, Ui.dp(this, 12)),
                SettingsStore.scaleBox(this, Ui.dp(this, 4)));
        legend.addView(legendItem(R.color.brand, "高风险次数"));
        legend.addView(legendItem(R.color.gold, "本局损失（元）"));
        card.addView(legend);

        List<Integer> highs = report.recentHigh;
        List<Integer> losses = report.recentLoss;
        boolean noData = (highs == null || highs.isEmpty()) && (losses == null || losses.isEmpty());
        if (noData) {
            TextView tip = Ui.text(this, "还没有对局记录，玩一局后这里会出现趋势柱。", 10, R.color.ink_hint);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 10));
            card.addView(tip, lp);
        } else {
            int maxHigh = Math.max(1, maxOf(highs));
            int maxLoss = Math.max(1, maxOf(losses));
            card.addView(buildTrendRow("高风险", highs, maxHigh, R.color.brand, false));
            card.addView(buildTrendRow("损失", losses, maxLoss, R.color.gold, true));
        }
        addToContent(card, 0, 14);
    }

    /**
     * 造一行趋势：左侧固定小标签 + 5 根等宽像素方块柱（每根下方带数值）。
     *
     * @param label   行首标签（「高风险」/「损失」）
     * @param values  最近 5 局的值（旧→新，可能不足 5 条）
     * @param max     本行最大值（用于算柱高，至少 1）
     * @param colorRes 柱子颜色资源
     * @param money   true = 数值是金额，需要用「万」压缩展示
     * @return 组装好的一行
     */
    private LinearLayout buildTrendRow(String label, List<Integer> values, int max,
                                       int colorRes, boolean money) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 10));
        row.setLayoutParams(rowLp);

        TextView lab = Ui.text(this, label, 9, R.color.ink_hint);
        lab.setMaxLines(1);
        lab.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(lab, new LinearLayout.LayoutParams(
                SettingsStore.scaleBox(this, Ui.dp(this, 44)),
                LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout bars = new LinearLayout(this);
        bars.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams barsLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bars.setLayoutParams(barsLp);

        int barAreaH = SettingsStore.scaleBox(this, Ui.dp(this, 54));   // 柱区固定高度，柱子贴底
        int blockW = Math.max(4, SettingsStore.scaleBox(this, Ui.dp(this, 12)));
        int blockH = Math.max(3, SettingsStore.scaleBox(this, Ui.dp(this, 6)));
        int barColor = getColor(colorRes);
        for (int i = 0; i < 5; i++) {
            int value = values != null && i < values.size() && values.get(i) != null
                    ? Math.max(0, values.get(i)) : 0;

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);

            // 柱区：底部对齐，方块从下往上叠（像素方块柱）
            LinearLayout barArea = new LinearLayout(this);
            barArea.setOrientation(LinearLayout.VERTICAL);
            barArea.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            barArea.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, barAreaH));
            int blocks = value <= 0 ? 0
                    : Math.max(1, Math.round(value * TREND_MAX_BLOCKS / (float) max));
            for (int b = 0; b < blocks; b++) {
                View block = new View(this);
                block.setBackgroundColor(barColor);
                barArea.addView(block, new LinearLayout.LayoutParams(blockW, blockH));
            }
            if (blocks == 0) {
                // 0 值：画一条 2dp 的短横线当「零柱」，保证 5 根柱子位置对齐
                View zero = new View(this);
                zero.setBackgroundColor(getColor(R.color.radar_grid));
                barArea.addView(zero, new LinearLayout.LayoutParams(blockW, Math.max(2, Ui.dp(this, 2))));
            }
            col.addView(barArea);

            // 柱下方数值：金额用「万」压缩，避免 5 位数字在窄列里被省略
            String text = money && value >= 10000 ? (value / 10000) + "万" : String.valueOf(value);
            TextView num = Ui.text(this, text, 8, R.color.ink_hint);
            capText(num, 8f, 12f);   // 柱下方数字封顶，窄列里 5 位金额也不省略
            num.setGravity(Gravity.CENTER);
            num.setMaxLines(1);
            num.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(num, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            bars.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        row.addView(bars);
        return row;
    }

    /**
     * 图例条目：一个 10dp 像素色块 + 9sp 灰色文字（色块与文字成组，折行时不会拆开）。
     *
     * @param colorRes 色块颜色资源（brand / gold）
     * @param text     图例文字
     * @return 组装好的图例条目
     */
    private LinearLayout legendItem(int colorRes, String text) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        dot.setBackgroundColor(getColor(colorRes));
        int side = SettingsStore.scaleBox(this, Ui.dp(this, 10));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(side, side);
        dotLp.rightMargin = SettingsStore.scaleBox(this, Ui.dp(this, 4));
        item.addView(dot, dotLp);
        item.addView(Ui.text(this, text, 9, R.color.ink_hint));
        return item;
    }

    /** 列表最大值（空/全 null 返回 0） */
    private int maxOf(List<Integer> list) {
        int max = 0;
        if (list == null) {
            return 0;
        }
        for (Integer v : list) {
            if (v != null && v > max) {
                max = v;
            }
        }
        return max;
    }

    // ---------------- ⑤ 下一步建议 ----------------

    /**
     * 下一步建议：engine 给的 2~3 条建议，逐条编号展示。
     *
     * @param report 报告
     */
    private void addSuggestions(AnalysisEngine.Report report) {
        addToContent(sectionTitle("下一步建议"), 0, 8);
        LinearLayout card = sectionCard();
        List<String> list = report.suggestions;
        if (list == null || list.isEmpty()) {
            TextView tv = Ui.text(this, "继续按现在的节奏玩下去，能力会越来越稳。", 11, R.color.ink_secondary);
            tv.setLineSpacing(SettingsStore.scaleBox(this, Ui.dp(this, 4)), 1f);
            card.addView(tv);
        } else {
            for (int i = 0; i < list.size(); i++) {
                TextView tv = Ui.text(this, (i + 1) + "  " + safe(list.get(i)), 11, R.color.ink);
                tv.setLineSpacing(SettingsStore.scaleBox(this, Ui.dp(this, 4)), 1f);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (i > 0) {
                    lp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 8));
                }
                card.addView(tv, lp);
            }
        }
        addToContent(card, 0, 8);
    }

    // ---------------- 通用小工具 ----------------

    /**
     * 造一张像素卡片（px_panel 底 + 随字号放大的内边距，不含外边距）。
     * 外边距统一交给 {@link #addToContent}，这样不同卡片之间的间距好统一。
     */
    private LinearLayout sectionCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.px_panel);
        int p = SettingsStore.scaleBox(this, Ui.dp(this, 14));
        card.setPadding(p, SettingsStore.scaleBox(this, Ui.dp(this, 12)),
                p, SettingsStore.scaleBox(this, Ui.dp(this, 12)));
        return card;
    }

    /** 页面小节标题（14sp 主色，和「我的」页 sectionTitle 一致） */
    private TextView sectionTitle(String s) {
        return Ui.text(this, s, 14, R.color.ink);
    }

    /** 往内容容器追加一个 View，并设置随字号放大的上下外边距 */
    private void addToContent(View v, float topDp, float bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, topDp));
        lp.bottomMargin = SettingsStore.scaleBox(this, Ui.dp(this, bottomDp));
        llContent.addView(v, lp);
    }

    /**
     * 字号封顶（px 直接设置，绕开 BaseActivity 的 fontScale 二次放大）。
     * 和 PixelDialog 里 applyText 的算法一致。
     *
     * @param tv     要设置字号的 TextView
     * @param baseSp 标准字号（sp）
     * @param maxSp  允许的最大字号（sp）
     */
    private void capText(TextView tv, float baseSp, float maxSp) {
        float scale = Math.min(MAX_TEXT_SCALE, SettingsStore.fontScale(this));
        float sp = Math.min(maxSp, baseSp * scale);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp * getResources().getDisplayMetrics().density);
    }

    /** 分数夹到 0..100 */
    private int clamp(int v) {
        return Math.max(0, Math.min(100, v));
    }

    /** null 安全的字符串（engine 数据缺字段时不让页面显示 "null"） */
    private String safe(String s) {
        return s == null ? "" : s;
    }
}
