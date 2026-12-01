package com.example.antifraud.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.util.TypedValue;

import com.example.antifraud.R;
import com.example.antifraud.engine.AchievementEngine;
import com.example.antifraud.engine.SettingsStore;
import com.example.antifraud.model.AchievementDef;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 成就解锁提示：一次把「刚解锁的成就 id 队列」逐个播完。
 *
 * <p><b>调用方式（签名未变，调用方无需改）：</b></p>
 * <pre>
 * List&lt;String&gt; ids = AchievementEngine.drainPendingUnlocks(this);
 * if (!ids.isEmpty()) AchievementUnlockPresenter.show(this, ids);
 * </pre>
 *
 * <p><b>为什么从「居中弹窗」改成「顶部横幅」：</b></p>
 * <p>旧版用全屏半透明遮罩 + 居中面板，解锁一个成就就要用户点一次「太棒了」才能继续。
 * 实测问题很明显——切个深色模式立刻挡住整个首页、完成引导立刻挡住书架；
 * 一局游戏里若连解锁 3 个，就要连点 3 次，非常打断操作。</p>
 * <p>现在改成「系统通知条」那种形态：</p>
 * <ul>
 *   <li><b>不再遮挡</b>：横幅只占顶部一条，下方页面照常可点、可滑、可返回；</li>
 *   <li><b>自动消失</b>：{@value #AUTO_NEXT_MS} 毫秒后自己走，不需要用户点；</li>
 *   <li><b>可以忽略</b>：不拦截任何触摸，用户不看也不影响玩游戏；</li>
 *   <li><b>排队不叠层</b>：多个成就依次从上滑入，同一时刻只显示一条。</li>
 * </ul>
 *
 * <p><b>界面结构：</b>贴在 DecorView 顶部（状态栏下方）的一张横向卡片：
 * 左 {@link MedalView} 勋章 + 右侧三行（成就名 / 稀有度·分组 / 描述）+ 顶部强调色条。
 * 浅色米色 / 千禧深色炭灰随主题自动切换。</p>
 *
 * <p><b>播放时序（每个成就）：</b></p>
 * <ol>
 *   <li>横幅从屏幕上方 40dp 滑入并淡入（{@value #IN_DURATION}ms Decelerate）；</li>
 *   <li>勋章 0.6 → 1 放大（{@value #MEDAL_DURATION}ms Overshoot，像素弹跳感）；</li>
 *   <li>停留 {@value #AUTO_NEXT_MS} 毫秒；点横幅可立即跳过这一个；</li>
 *   <li>下一个：当前横幅 140ms 向上淡出 → 换内容 → 再滑入；</li>
 *   <li>全部播完：从 DecorView 上摘掉，不留视图引用。</li>
 * </ol>
 *
 * <p><b>兼容：</b>minSdk 24，零第三方库；Activity 已销毁时直接放弃播放，
 * 不影响成就数据本身（数据早在 engine 里落盘）。</p>
 */
public final class AchievementUnlockPresenter {

    /** 每条横幅自动停留时长：2.2s，够看清名称与描述，又不至于连解锁时拖太久 */
    private static final long AUTO_NEXT_MS = 2200L;
    /** 横幅滑入时长 */
    private static final long IN_DURATION = 240L;
    /** 切到下一个时横幅快速上滑淡出时长 */
    private static final long OUT_DURATION = 140L;
    /** 勋章弹跳时长 */
    private static final long MEDAL_DURATION = 300L;
    /** 横幅内字号封顶倍数：和 PixelDialog 一致，超大字号下文字不会被压扁 */
    private static final float MAX_TEXT_SCALE = 1.5f;

    /** 当前正在播放的实例（弱引用，避免静态字段把 Activity 泄漏到进程结束） */
    private static WeakReference<AchievementUnlockPresenter> active = new WeakReference<>(null);

    /** 宿主页面：取主题色、资源、decor root、判断是否已销毁都用它 */
    private final Activity activity;
    /** 挂横幅的根容器（DecorView） */
    private final FrameLayout host;
    /** 横幅的「槽位」：只占顶部一条，高度自适应，且不拦截触摸 */
    private final FrameLayout slot;
    /** 横向卡片本体：勋章 + 文字，点它可跳过当前这条 */
    private final LinearLayout card;
    /** 勋章 */
    private final MedalView medal;
    /** 成就名 */
    private final TextView tvName;
    /** 稀有度 · 分组 */
    private final TextView tvMeta;
    /** 描述 */
    private final TextView tvDesc;

    /** 待播队列 */
    private final List<AchievementDef> items = new ArrayList<>();
    /** 已入队 id（去重第二道保险） */
    private final Set<String> queuedIds = new HashSet<>();

    /** 当前播到第几条（-1 = 还没开始） */
    private int index = -1;
    /** 是否已结束（结束后不再接受 advance / 不再重复摘视图） */
    private boolean finished;

    /** 2.2 秒自动进下一条的定时任务 */
    private final Runnable autoNext = new Runnable() {
        @Override
        public void run() {
            advance();
        }
    };

    /**
     * 私有构造：统一走 {@link #show(Activity, List)}，避免调用方漏传数据/漏挂载。
     * 构造只建界面，不挂载（没成就定义时连挂都不挂）。
     */
    private AchievementUnlockPresenter(Activity a) {
        activity = a;
        host = findHost(a);

        // ---------- 槽位：顶部一条，不拦截触摸 ----------
        slot = new FrameLayout(a);
        // 关键：不可点击、不可聚焦 —— 这样触摸会穿透到下面的页面，
        // 用户在横幅显示期间依然能正常点书架、点 Tab、滑轮播。
        slot.setClickable(false);
        slot.setFocusable(false);
        slot.setFocusableInTouchMode(false);

        // ---------- 横向卡片 ----------
        card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackgroundResource(R.drawable.px_panel);   // 浅色米色 / 深色千禧炭灰
        int pad = SettingsStore.scaleBox(a, Ui.dp(a, 12));
        card.setPadding(pad, pad, pad, pad);
        card.setClickable(true);   // 点横幅 = 跳过当前这条（不穿透，避免误触下面）
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                advance();
            }
        });

        // 勋章：尺寸随字号放大但封顶 1.5 倍，横幅才不会太胖
        medal = new MedalView(a);
        int medalSide = Math.round(Ui.dp(a, 52) * Math.min(MAX_TEXT_SCALE, SettingsStore.fontScale(a)));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(medalSide, medalSide);
        mlp.rightMargin = SettingsStore.scaleBox(a, Ui.dp(a, 12));
        card.addView(medal, mlp);

        // 右侧三行文字
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvName = Ui.text(a, "", 14, R.color.ink);
        tvName.setTypeface(Typeface.DEFAULT_BOLD);
        capText(tvName, 14f, 20f);
        tvName.setMaxLines(1);
        texts.addView(tvName, wrapParams());

        tvMeta = Ui.text(a, "", 9, R.color.ink_hint);
        capText(tvMeta, 9f, 13f);
        tvMeta.setMaxLines(1);
        LinearLayout.LayoutParams mlp2 = wrapParams();
        mlp2.topMargin = Ui.dp(a, 2);
        texts.addView(tvMeta, mlp2);

        tvDesc = Ui.text(a, "", 10, R.color.ink_secondary);
        capText(tvDesc, 10f, 14f);
        tvDesc.setMaxLines(2);
        tvDesc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dlp = wrapParams();
        dlp.topMargin = Ui.dp(a, 3);
        texts.addView(tvDesc, dlp);

        card.addView(texts);

        // 卡片放进槽位：左右留白 + 底部留白（顶部留白由槽位自身 topMargin 处理）
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        int side = SettingsStore.scaleBox(a, Ui.dp(a, 12));
        clp.leftMargin = side;
        clp.rightMargin = side;
        slot.addView(card, clp);
    }

    // ---------------- 对外入口 ----------------

    /**
     * 播放一组刚解锁的成就。随时可调；同一页面重复调用会把新成就追加到当前队列。
     *
     * @param activity 宿主页面（横幅挂在它的 decor root 上）
     * @param ids      {@link AchievementEngine#drainPendingUnlocks(Context)} 返回的成就 id
     */
    public static void show(Activity activity, List<String> ids) {
        if (activity == null || ids == null || ids.isEmpty()) {
            return;   // 没东西可播，直接返回
        }
        if (activity.isFinishing()) {
            return;   // 页面正在关闭：不挂横幅（数据已落盘，不播不影响成就）
        }
        if (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) {
            return;
        }
        // 已有实例在播（同一页面）：只追加队列，避免叠出两条
        AchievementUnlockPresenter cur = active.get();
        if (cur != null && cur.activity == activity && !cur.finished) {
            cur.enqueue(ids);
            return;
        }
        AchievementUnlockPresenter p = new AchievementUnlockPresenter(activity);
        p.enqueue(ids);
        if (p.items.isEmpty()) {
            return;   // 引擎里找不到这些 id（数据损坏/版本不匹配）：静默放弃，不崩
        }
        active = new WeakReference<>(p);
        p.start();
    }

    /**
     * 把 id 翻译成成就定义并追加到队列（去重：已入队的、已播过的都跳过）。
     *
     * @param ids 成就 id 列表
     */
    private void enqueue(List<String> ids) {
        for (AchievementDef d : loadDefs(activity, ids)) {
            if (d.id == null || queuedIds.contains(d.id)) {
                continue;
            }
            if (played(d.id)) {
                continue;   // 同一页面上重复 show 时，前面已播过的 id 不再重播
            }
            queuedIds.add(d.id);
            items.add(d);
        }
    }

    /** 这个 id 是否已经在当前播放进度里播过（含正在播的） */
    private boolean played(String id) {
        int last = Math.min(index, items.size() - 1);
        for (int i = 0; i <= last; i++) {
            if (id.equals(items.get(i).id)) {
                return true;
            }
        }
        return false;
    }

    // ---------------- 播放控制 ----------------

    /** 挂上横幅并开始播第一个 */
    private void start() {
        if (host == null) {
            finished = true;
            return;
        }
        // 顶部留出状态栏高度 + 8dp，横幅不会压在时间/电量上
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        slp.gravity = Gravity.TOP;
        slp.topMargin = statusBarHeight() + Ui.dp(activity, 8);
        host.addView(slot, slp);

        index = 0;
        bind(items.get(0));
        animateIn();
    }

    /** 进下一条；没有下一条就结束（可能是定时到，也可能是用户点了横幅） */
    private void advance() {
        if (finished) {
            return;
        }
        if (activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) {
            finish();   // 页面已经没了：直接收尾
            return;
        }
        cancelTimer();
        if (index + 1 >= items.size()) {
            finish();
            return;
        }
        final int next = index + 1;
        card.animate().cancel();
        card.animate().alpha(0f).translationY(-Ui.dp(activity, 14)).setDuration(OUT_DURATION)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (finished) {
                            return;
                        }
                        index = next;
                        bind(items.get(index));
                        animateIn();
                    }
                }).start();
    }

    /** 把第 index 个成就的内容填进控件 */
    private void bind(AchievementDef d) {
        medal.setAchievement(d, true);   // 出现的必然是刚解锁的成就
        tvName.setText(d.name == null ? "" : "解锁：" + d.name);
        String rarity = MedalView.rarityLabel(d.rarity);
        String group = d.group == null ? "" : d.group;
        tvMeta.setText(group.isEmpty() ? rarity : rarity + " · " + group);
        tvDesc.setText(d.desc == null ? "" : d.desc);
    }

    /** 横幅从上滑入 + 勋章弹跳，并预约 2.2s 后自动进下一条 */
    private void animateIn() {
        card.setAlpha(0f);
        card.setTranslationY(-Ui.dp(activity, 40));
        card.animate().alpha(1f).translationY(0f)
                .setDuration(IN_DURATION)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();

        medal.setScaleX(0.6f);
        medal.setScaleY(0.6f);
        medal.animate().scaleX(1f).scaleY(1f)
                .setDuration(MEDAL_DURATION)
                .setInterpolator(new OvershootInterpolator(1.6f))
                .start();

        card.postDelayed(autoNext, AUTO_NEXT_MS);
    }

    /** 结束播放：上滑淡出 → 从 decor 上摘掉 */
    private void finish() {
        if (finished) {
            return;
        }
        finished = true;
        cancelTimer();
        if (active.get() == this) {
            active = new WeakReference<>(null);
        }
        card.animate().cancel();
        medal.animate().cancel();
        card.animate().alpha(0f).translationY(-Ui.dp(activity, 24))
                .setDuration(OUT_DURATION).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        ViewGroup parent = (ViewGroup) slot.getParent();
                        if (parent != null) {
                            parent.removeView(slot);   // 摘掉后不留视图引用
                        }
                    }
                }).start();
    }

    /** 取消自动计时（避免用户已经点过、计时器又跳一次） */
    private void cancelTimer() {
        card.removeCallbacks(autoNext);
    }

    // ---------------- 小工具 ----------------

    /** 状态栏高度（px）：横幅挂在 DecorView 上会盖住状态栏区域，要往下让开 */
    private int statusBarHeight() {
        int id = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) {
            return activity.getResources().getDimensionPixelSize(id);
        }
        return Ui.dp(activity, 24);   // 拿不到就按 24dp 估算
    }

    /**
     * 找挂横幅的根容器：优先 DecorView（FrameLayout，能盖满整个窗口含系统栏区域），
     * 拿不到时退回 android.R.id.content。
     */
    private static FrameLayout findHost(Activity a) {
        View decor = a.getWindow() == null ? null : a.getWindow().getDecorView();
        if (decor instanceof FrameLayout) {
            return (FrameLayout) decor;
        }
        View content = a.findViewById(android.R.id.content);
        return content instanceof FrameLayout ? (FrameLayout) content : null;
    }

    /**
     * 从 engine 取成就定义，按传入 id 顺序返回（找不到的 id 直接跳过）。
     * 全程 try/catch：提示是"锦上添花"，绝不能因为读数据失败把结算页搞崩。
     */
    private static List<AchievementDef> loadDefs(Context c, List<String> ids) {
        List<AchievementDef> out = new ArrayList<>();
        try {
            List<AchievementDef> all = AchievementEngine.all(c);
            if (all == null) {
                return out;
            }
            for (String id : ids) {
                if (id == null) {
                    continue;
                }
                for (AchievementDef d : all) {
                    if (d != null && id.equals(d.id)) {
                        out.add(d);
                        break;
                    }
                }
            }
        } catch (RuntimeException e) {
            return out;   // 定义读不出来就不播（成就本身已经解锁落盘）
        }
        return out;
    }

    /** 横幅内字号封顶：sp → px 直接设置，避免 BaseActivity 的 fontScale 再乘一次 */
    private void capText(TextView tv, float baseSp, float maxSp) {
        float scale = Math.min(MAX_TEXT_SCALE, SettingsStore.fontScale(activity));
        float sp = Math.min(maxSp, baseSp * scale);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                sp * activity.getResources().getDisplayMetrics().density);
    }

    /** 宽度撑满、高度自适应的 LayoutParams */
    private static LinearLayout.LayoutParams wrapParams() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }
}
