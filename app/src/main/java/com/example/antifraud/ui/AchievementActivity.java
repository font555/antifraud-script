package com.example.antifraud.ui;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.example.antifraud.R;
import com.example.antifraud.engine.AchievementEngine;
import com.example.antifraud.engine.SettingsStore;
import com.example.antifraud.model.AchievementDef;

import java.util.ArrayList;
import java.util.List;

/**
 * 成就墙页：把 28 个成就（含 4 个隐藏）按 3 列网格铺成一整面勋章墙。
 *
 * <p><b>从哪里进来：</b>{@link MineTabView}（我的 → 成就墙 → 查看全部）。</p>
 *
 * <p><b>页面结构：</b></p>
 * <ol>
 *   <li>顶部返回 + 标题「成就墙 X/28」（X = 已解锁数，实时来自 engine）；</li>
 *   <li>像素进度条：已解锁比例（浅色=金色 / 千禧深色=薄荷）；</li>
 *   <li>3 列网格：每格 = {@link MedalView} 勋章 + 成就名 + 进度（如 {@code 12/18}）。
 *       隐藏成就未解锁时名称与进度都显示 {@code ???}，不剧透；</li>
 *   <li>稀有度图例（青铜/白银/黄金/隐藏）。</li>
 * </ol>
 *
 * <p><b>点击每格</b>弹 {@link PixelDialog}：名称 / 稀有度·分组 / 描述 / 解锁条件 / 当前进度；
 * 隐藏成就未解锁时只显示「？？？」和「隐藏成就，解锁后揭晓」。</p>
 *
 * <p><b>数据来源（契约 §2，UI 不直接读 JSON）：</b>
 * {@link AchievementEngine#all}、{@link AchievementEngine#unlocked}、
 * {@link AchievementEngine#progress}、{@link AchievementEngine#unlockedCount}、
 * {@link AchievementEngine#totalCount}。{@link #onResume()} 整页重刷，
 * 所以从弹窗/其它页面回来后看得到最新解锁状态（并保留原来的滚动位置）。</p>
 *
 * <p><b>大字号：</b>文字用 sp 让 fontScale 放大；勋章边长、格子内边距、进度条高度、
 * 行间距用 {@link SettingsStore#scaleBox} 放大（封顶 1.9 倍），成就名最多两行、超出省略，
 * 不会把 3 列网格挤变形。</p>
 */
public class AchievementActivity extends BaseActivity {

    /** 3 列网格：一行放几个成就 */
    private static final int COLUMNS = 3;

    /** 页面滚动容器：刷新重建网格后用来恢复滚动位置 */
    private ScrollView scroll;
    /** 标题「成就墙 X/28」 */
    private TextView tvTitle;
    /** 像素进度条容器（里面按权重加「已解锁」填充块） */
    private LinearLayout llProgress;
    /** 3 列网格容器 */
    private LinearLayout llGrid;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_achievements);
        Ui.insetContent(this);   // Android 15+ 边到边适配

        scroll = findViewById(R.id.sv_root);
        tvTitle = findViewById(R.id.tv_title);
        llProgress = findViewById(R.id.ll_progress);
        llGrid = findViewById(R.id.ll_grid);

        // 进度条高度随字号放大：2.1 倍字号下太细会看不见
        LinearLayout.LayoutParams plp = (LinearLayout.LayoutParams) llProgress.getLayoutParams();
        plp.height = SettingsStore.scaleBox(this, Ui.dp(this, 10));
        llProgress.setLayoutParams(plp);

        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
                overridePendingTransition(R.anim.page_in, R.anim.page_out);
            }
        });

        buildLegend();   // 图例是静态内容，页面创建时一次搭好（切主题会重建整页）
    }

    /** 回到前台就重刷一次：在别处解锁的成就要马上显示出来 */
    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    // ---------------- 刷新整页数据 ----------------

    /**
     * 读 engine 数据，重刷标题、进度条、3 列网格。
     *
     * <p>幂等：先 removeAllViews 再重建，重复调用不会叠层。网格只有 28 个格子，
     * 重建成本很低；重建前记下滚动位置、重建后还原，避免用户视线跳回顶部。</p>
     */
    private void refresh() {
        List<AchievementDef> all = loadAll();
        int total = all.size();
        if (total <= 0) {
            total = safeTotalCount();   // all() 失败时的兜底（正常情况下 equal）
        }
        int unlocked = countUnlocked(all);
        tvTitle.setText("成就墙 " + unlocked + "/" + total);
        buildProgress(unlocked, total);
        final int scrollY = scroll == null ? 0 : scroll.getScrollY();
        buildGrid(all);
        if (scroll != null) {
            // 布局完成后再滚回去，post 一帧保证子 View 已经有高度
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scroll.scrollTo(0, scrollY);
                }
            });
        }
    }

    /**
     * 一次性取全部成就定义；engine 读 assets 失败时返回空列表（页面显示提示，不崩）。
     *
     * @return 28 个成就定义（顺序 = achievements.json 的顺序）
     */
    private List<AchievementDef> loadAll() {
        try {
            List<AchievementDef> all = AchievementEngine.all(this);
            if (all != null) {
                return all;
            }
        } catch (RuntimeException e) {
            // 弹窗/页面是锦上添花，数据读失败也不能让「我的」页点进来就闪退
        }
        return new ArrayList<>();
    }

    /**
     * 数已解锁数量：优先用 engine 的 unlockedCount，异常时按每个成就逐个查。
     */
    private int countUnlocked(List<AchievementDef> all) {
        try {
            return AchievementEngine.unlockedCount(this);
        } catch (RuntimeException e) {
            int n = 0;
            for (AchievementDef d : all) {
                if (safeUnlocked(d)) {
                    n++;
                }
            }
            return n;
        }
    }

    /** engine.totalCount 兜底（正常不该走到） */
    private int safeTotalCount() {
        try {
            return AchievementEngine.totalCount(this);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** 单个成就是否已解锁；engine 异常时按未解锁显示（保守，不谎报） */
    private boolean safeUnlocked(AchievementDef d) {
        if (d == null || d.id == null) {
            return false;
        }
        try {
            return AchievementEngine.unlocked(this, d.id);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 单个成就进度；engine 异常时按 0 显示 */
    private int safeProgress(AchievementDef d) {
        if (d == null) {
            return 0;
        }
        try {
            return AchievementEngine.progress(this, d);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    // ---------------- 进度条 ----------------

    /**
     * 用两个 weight 子 View 拼「已解锁比例」：填充块 weight=unlocked、剩余空白块
     * weight=total-unlocked，两者自动按比例分宽度（和首页书架三列同一套 weight 思路）。
     *
     * @param unlocked 已解锁数量
     * @param total    总成就数
     */
    private void buildProgress(int unlocked, int total) {
        llProgress.removeAllViews();
        if (total <= 0) {
            return;
        }
        int u = Math.max(0, Math.min(unlocked, total));
        if (u > 0) {
            View fill = new View(this);
            fill.setBackgroundColor(getColor(R.color.progress));
            llProgress.addView(fill, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, u));
        }
        if (total - u > 0) {
            View rest = new View(this);
            rest.setBackgroundColor(0x00000000);   // 透明：露出轨道底色
            llProgress.addView(rest, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, total - u));
        }
    }

    // ---------------- 3 列网格 ----------------

    /**
     * 按 3 列手排网格：每行一个横向 LinearLayout，里面 3 个 weight=1 的格子。
     * 最后一行不足 3 个时用等宽空白占位，保证所有格子宽度一致（不会被拉宽）。
     *
     * @param all 全部成就定义
     */
    private void buildGrid(List<AchievementDef> all) {
        llGrid.removeAllViews();
        if (all.isEmpty()) {
            TextView tip = Ui.text(this, "成就数据读取失败，退出重进试试。", 11, R.color.ink_hint);
            llGrid.addView(tip);
            return;
        }
        int cellGap = SettingsStore.scaleBox(this, Ui.dp(this, 6));   // 格子横向间距
        int rowGap = SettingsStore.scaleBox(this, Ui.dp(this, 8));    // 行与行间距
        // 勋章边长 = 字号放大值，但不能超过格子可用宽度（2.1 倍字号下 52dp×1.9 会撑出格子）
        int cellPad = SettingsStore.scaleBox(this, Ui.dp(this, 6));
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int cellWidth = (screenW - Ui.dp(this, 32) - 2 * cellGap) / COLUMNS;   // 页面左右 16dp
        int medalSide = Math.min(SettingsStore.scaleBox(this, Ui.dp(this, 52)),
                Math.max(Ui.dp(this, 24), cellWidth - 2 * cellPad - Ui.dp(this, 4)));
        for (int start = 0; start < all.size(); start += COLUMNS) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = rowGap;
            row.setLayoutParams(rowLp);

            for (int col = 0; col < COLUMNS; col++) {
                int index = start + col;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);   // 三等分的核心写法
                if (col > 0) {
                    lp.leftMargin = cellGap;
                }
                if (index < all.size()) {
                    row.addView(buildCell(all.get(index), medalSide), lp);
                } else {
                    View filler = new View(this);   // 最后一行的空位：占宽度但不显示
                    row.addView(filler, lp);
                }
            }
            llGrid.addView(row);
        }
    }

    /**
     * 造一个成就格：勋章 + 名称 + 进度，整格可点。
     *
     * @param d         成就定义
     * @param medalSide 勋章边长（px，已按格子可用宽度封顶）
     * @return 拼好的格子（还没设置点击事件）
     */
    private View buildCell(AchievementDef d, int medalSide) {
        boolean unlocked = safeUnlocked(d);
        int progress = safeProgress(d);

        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setBackgroundResource(R.drawable.px_panel_soft);   // 淡淡的九宫格底，区分可点格子
        int p = SettingsStore.scaleBox(this, Ui.dp(this, 6));
        cell.setPadding(p, p, p, p);

        // 勋章：边长已按格子宽度封顶，保证「超大」字号下也严格 3 列
        MedalView medal = new MedalView(this);
        medal.setAchievement(d, unlocked);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(medalSide, medalSide);
        mlp.gravity = Gravity.CENTER_HORIZONTAL;
        cell.addView(medal, mlp);

        // 名称：隐藏且未解锁显示 ???；最多两行，再长就省略（超大字号也不挤破格子）
        TextView name = Ui.text(this, displayName(d, unlocked), 11, R.color.ink);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 5));
        cell.addView(name, nlp);

        // 进度：隐藏且未解锁也显示 ???（连进度也不剧透）
        TextView prog = Ui.text(this, progressText(d, unlocked, progress), 9, R.color.ink_hint);
        prog.setGravity(Gravity.CENTER);
        prog.setMaxLines(1);
        prog.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.topMargin = SettingsStore.scaleBox(this, Ui.dp(this, 2));
        cell.addView(prog, plp);

        cell.setClickable(true);
        cell.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDetail(d, safeUnlocked(d), safeProgress(d));
            }
        });
        return cell;
    }

    /**
     * 格子上的成就名：隐藏成就未解锁时显示 ???。
     *
     * @param d        成就定义
     * @param unlocked 是否已解锁
     * @return 显示用名称
     */
    private String displayName(AchievementDef d, boolean unlocked) {
        if (d == null) {
            return "???";
        }
        if (d.hidden && !unlocked) {
            return "???";
        }
        return d.name == null ? "" : d.name;
    }

    /**
     * 格子上的进度文案：如 {@code 12/18}；隐藏成就未解锁时显示 ???。
     *
     * @param d        成就定义
     * @param unlocked 是否已解锁
     * @param progress 当前进度（engine 给的值，可能超过 target）
     * @return 显示用进度
     */
    private String progressText(AchievementDef d, boolean unlocked, int progress) {
        if (d == null) {
            return "";
        }
        if (d.hidden && !unlocked) {
            return "???";
        }
        int target = Math.max(1, d.target);
        int p = Math.max(0, Math.min(progress, target));
        return p + "/" + target;
    }

    // ---------------- 成就详情弹窗 ----------------

    /**
     * 点击格子弹详情：复用全项目统一的 {@link PixelDialog}。
     *
     * <p>隐藏成就未解锁时只显示「？？？」+「隐藏成就，解锁后揭晓」，
     * 不显示描述、条件和进度——否则隐藏就没有意义了。</p>
     *
     * @param d        成就定义
     * @param unlocked 是否已解锁
     * @param progress 当前进度
     */
    private void showDetail(AchievementDef d, boolean unlocked, int progress) {
        PixelDialog dlg = PixelDialog.create(this);
        if (d == null) {
            dlg.title("成就");
            dlg.body("这条成就的数据没有找到。");
            dlg.button("知道了", true, null, 0);
            dlg.show();
            return;
        }
        if (d.hidden && !unlocked) {
            dlg.title("？？？");
            dlg.meta("隐藏成就 · 未解锁");
            dlg.body("隐藏成就，解锁后揭晓。试试和平时不一样的玩法。");
            dlg.button("知道了", true, null, 0);
            dlg.show();
            return;
        }
        dlg.title(d.name == null ? "成就" : d.name);
        StringBuilder meta = new StringBuilder(MedalView.rarityLabel(d.rarity));
        if (d.group != null && !d.group.isEmpty()) {
            meta.append(" · ").append(d.group);
        }
        meta.append(unlocked ? " · 已解锁" : " · 未解锁");
        dlg.meta(meta.toString());
        dlg.body(d.desc == null ? "" : d.desc);
        dlg.field("解锁条件", conditionText(d));
        int target = Math.max(1, d.target);
        int p = Math.max(0, Math.min(progress, target));
        dlg.field("当前进度", p + " / " + target + (unlocked ? "（已达成）" : ""));
        dlg.button("知道了", true, null, 0);
        dlg.show();
    }

    /**
     * 把成就条件（type + target）翻译成一看就懂的中文，用于详情弹窗。
     *
     * <p>文案只描述"做什么能解锁"，不读 stored 数据、不改任何状态。
     * 未知 type 给一个兜底格式，保证以后 engine 加新条件时页面不会显示空白。</p>
     *
     * @param d 成就定义
     * @return 条件描述
     */
    private String conditionText(AchievementDef d) {
        String type = d.type == null ? "" : d.type;
        int target = Math.max(1, d.target);
        switch (type) {
            case "plays_total":
                return "累计完成 " + target + " 局剧本";
            case "categories_all":
                return "六类骗局各完成至少一局（共 " + target + " 类）";
            case "builtin_scripts_all":
                return "通关全部 " + target + " 本内置剧本（任意结局）";
            case "run_zero_loss":
                return "单局 0 损失通关，一分钱都没被骗走";
            case "run_zero_loss_zero_high":
                return "单局 0 损失，且一次高风险选项都没选";
            case "zero_loss_streak":
                return "连续 " + target + " 局 0 损失通关";
            case "low_risk_total":
                return "累计做出 " + target + " 次「及时止损」的选择";
            case "script_runs":
                return "同一本剧本完成 " + target + " 次";
            case "script_endings":
                return "同一本剧本收集 " + target + " 个不同结局";
            case "script_all_endings":
                return "集齐同一本内置剧本的全部结局";
            case "sources_touch":
                return "在来源页查看或复制 " + target + " 条真实案例来源";
            case "studio_saved":
                return "在剧本工坊保存 " + target + " 本自己写的剧本";
            case "share_poster":
                return "生成一次复盘分享海报";
            case "transfer_count":
                return "导入或导出一次剧本文件";
            case "theme_switch":
                return "第一次切换到深色模式";
            case "run_huge_font":
                return "把字号调到「超大」并完成一局";
            case "guide_done":
                return "完成新手引导";
            case "settings_explore":
                return "字体样式、字号、主题三个设置各改过至少一次";
            case "daily_streak":
                return "连续 " + target + " 天各完成至少一局";
            case "weekend_run":
                return "在周末完成一局";
            case "run_high_risk":
                return "单局选择 " + target + " 次以上高风险选项，还走到了结局";
            case "run_loss_ratio":
                return "单局损失达到真实案件参考损失的 100% 以上（反向教材）";
            default:
                return "完成条件：" + type + "（" + target + "）";
        }
    }

    // ---------------- 稀有度图例 ----------------

    /**
     * 页尾稀有度图例：四个小色块 + 中文名，说明勋章颜色代表什么。
     * 用 FlowLayout 自动折行，超大字号下不会挤成一行溢出屏幕。
     */
    private void buildLegend() {
        FlowLayout legend = findViewById(R.id.ll_legend);
        if (legend == null) {
            return;
        }
        int gap = SettingsStore.scaleBox(this, Ui.dp(this, 6));
        legend.setGaps(gap, gap);
        String[] rarities = {"bronze", "silver", "gold", "hidden"};
        for (String rarity : rarities) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);

            View dot = new View(this);
            dot.setBackgroundColor(MedalView.rarityColor(this, rarity));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                    SettingsStore.scaleBox(this, Ui.dp(this, 10)),
                    SettingsStore.scaleBox(this, Ui.dp(this, 10)));
            dotLp.rightMargin = SettingsStore.scaleBox(this, Ui.dp(this, 3));
            item.addView(dot, dotLp);

            TextView label = Ui.text(this, MedalView.rarityLabel(rarity), 9, R.color.ink_hint);
            item.addView(label);

            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            itemLp.rightMargin = SettingsStore.scaleBox(this, Ui.dp(this, 6));
            legend.addView(item, itemLp);
        }
    }
}
