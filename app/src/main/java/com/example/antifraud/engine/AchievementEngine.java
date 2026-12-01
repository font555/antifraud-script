package com.example.antifraud.engine;

import android.content.Context;

import com.example.antifraud.model.AchievementDef;
import com.example.antifraud.model.Script;
import com.example.antifraud.model.StoryNode;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 成就引擎：判定 28 个成就的解锁条件、维护唯一解锁记录、给 UI 提供只读查询。
 *
 * <p><b>谁在用：</b>UI 只能调本类的公开方法（契约 §2 冻结）；
 * 具体存储细节全部藏在 {@link AchievementStore} 里，UI 不接触 SharedPreferences。</p>
 *
 * <p><b>一次解锁的完整链路：</b>埋点（如 {@link #countSourceTouch}）或每局结算
 * （{@link #onRunFinished}）更新统计 → {@link #evaluate} 遍历全部成就算当前进度 →
 * 达标的调 {@link #unlock} 写进 unlocked 集合并放进 pending 队列 →
 * UI 在复盘结算后或回到首页时 {@link #drainPendingUnlocks} 取走 id 播放弹窗。</p>
 *
 * <p><b>三道防重复：</b></p>
 * <ol>
 *   <li>ReviewActivity 只在 {@code savedInstanceState == null} 时结算，旋转屏幕不会重复计一局；</li>
 *   <li>{@link AchievementStore#addUnlocked} 返回 false 表示早就解锁过，不会重复入队、不会重复弹窗；</li>
 *   <li>pending 用 StringSet 存，本身就去重；drain 时清空队列，同一批成就只弹一次。</li>
 * </ol>
 *
 * <p><b>数据来源：</b>成就定义读 {@code assets/data/achievements.json}（解析一次后缓存）；
 * 如果资产被误删或 JSON 写坏，会退到 {@link #fallbackDefs()} 的内置兜底表，保证成就墙不空、App 不崩。</p>
 *
 * <p><b>minSdk 24 注意：</b>连续天数、周末判断全部用 {@link Calendar} + {@link SimpleDateFormat}
 * 实现（不要用 java.time，Android 8.0 以下默认没有）。</p>
 */
public final class AchievementEngine {

    /** 成就定义资产路径（assets 根目录下） */
    private static final String ASSET_DEFS = "data/achievements.json";

    /**
     * 「超大」字号阈值：和 SettingsStore.fontScaleLabel() 的 1.9f 口径保持一致
     * （2.1 档算超大，1.7 档不算）。存成常量是为了判定和展示用同一个门槛。
     */
    private static final float HUGE_FONT_SCALE = 1.9f;

    /** 每局结算结果的入参（由 ReviewActivity 按契约 §2 组装） */
    public static final class RunResult {
        /** 剧本 id */
        public String scriptId;
        /** 剧本所属骗局分类 id（Script.category） */
        public String categoryId;
        /** 结局标题（没走到结局时为空串） */
        public String endingTitle;
        /** 结局节点 id（用于 per-script 结局收集；没走到结局时为空串） */
        public String endingNodeId;
        /** 真实案件参考损失（元） */
        public int referenceLoss;
        /** 本局实际损失（元） */
        public int cost;
        /** 本局步数 */
        public int steps;
        /** 本局高风险选择次数 */
        public int highRisk;
        /** 本局「及时止损」（低风险）选择次数 */
        public int lowRisk;
        /** 是否内置剧本（内置才计入 all_scripts / all_endings） */
        public boolean builtin;
    }

    /** 单局事件型成就 id（只在 onRunFinished 里判定，达标即解锁） */
    private static final String ID_FIRST_ZERO_LOSS = "first_zero_loss";
    private static final String ID_CLEAN_RUN = "clean_run";
    private static final String ID_HEADSTRONG = "headstrong";
    private static final String ID_REVERSE_TEXTBOOK = "reverse_textbook";
    private static final String ID_HUGE_FONT_RUN = "huge_font_run";

    /** 成就定义缓存：assets 只读，解析一次后整个进程复用 */
    private static List<AchievementDef> defs;

    /** 私有构造：纯静态工具类，不允许 new */
    private AchievementEngine() {
    }

    /**
     * 初始化引擎（幂等）：预读成就定义并缓存，让后续查询/弹窗不再读 assets。
     * 在 BaseActivity.onCreate 里调用一次即可，重复调没有副作用。
     */
    public static void init(Context c) {
        if (c == null) {
            return;
        }
        all(c);   // all() 内部有缓存与兜底，失败也不会抛出
    }

    /**
     * 全部成就定义（顺序 = achievements.json 里的书写顺序，UI 成就墙按它排列）。
     * 结果缓存在内存里，返回的列表不可修改。
     */
    public static synchronized List<AchievementDef> all(Context c) {
        if (defs == null) {
            if (c == null) {
                // 没有 Context 时先给兜底表，但不写缓存——等真正有 Context 时再读 assets，
                // 免得 App 早期某次 null 调用把兜底表永久钉死，导致成就墙丢描述文案
                return fallbackDefs();
            }
            defs = loadDefs(c);
        }
        return defs;
    }

    /**
     * 每局结算：更新全部统计，判定单局事件型成就，再统一评估累计型成就。
     *
     * <p><b>调用点只有一个：</b>ReviewActivity.onCreate 的 {@code savedInstanceState == null} 分支。
     * 旋转屏幕重建时不会再调，否则同一局会被算成两局（plays_total / script_runs 都会虚高）。</p>
     */
    public static void onRunFinished(Context c, RunResult r) {
        Context app = app(c);
        if (app == null || r == null) {
            return;
        }
        // 1) 基础统计
        AchievementStore.addInt(app, AchievementStore.K_RUNS, 1);
        AchievementStore.addInt(app, AchievementStore.K_LOW_RISK_TOTAL, Math.max(0, r.lowRisk));

        // 2) 剧本 / 分类 / 结局进度（用户剧本也计入 runs / endings，但只有内置才计入通关书库）
        if (notEmpty(r.scriptId)) {
            AchievementStore.addScriptRun(app, r.scriptId);
            if (r.builtin) {
                AchievementStore.addToSet(app, AchievementStore.K_COMPLETED_BUILTIN, r.scriptId);
            }
            if (notEmpty(r.endingNodeId)) {
                AchievementStore.addEnding(app, r.scriptId, r.endingNodeId);
            }
        }
        if (notEmpty(r.categoryId)) {
            AchievementStore.addToSet(app, AchievementStore.K_COMPLETED_CATEGORIES, r.categoryId);
        }

        // 3) 连续 0 损失局数：本局没花钱就 +1 并记历史最大值，亏了就从 0 重新数
        if (r.cost <= 0) {
            int streak = AchievementStore.addInt(app, AchievementStore.K_ZERO_LOSS_STREAK, 1);
            if (streak > AchievementStore.getInt(app, AchievementStore.K_MAX_ZERO_LOSS_STREAK)) {
                AchievementStore.setInt(app, AchievementStore.K_MAX_ZERO_LOSS_STREAK, streak);
            }
        } else {
            AchievementStore.setInt(app, AchievementStore.K_ZERO_LOSS_STREAK, 0);
        }

        // 4) 日期相关：连续游玩天数 + 是否周末
        updateDailyAndWeekend(app);

        // 5) 「超大」字号并完成一局
        boolean hugeFont = SettingsStore.fontScale(app) >= HUGE_FONT_SCALE;
        if (hugeFont) {
            AchievementStore.setBool(app, AchievementStore.K_HUGE_FONT_RUN, true);
        }

        // 6) 单局事件型成就：本局数据达标就直接解锁（progress 为 0/1，不走累计进度）
        if (r.cost <= 0) {
            unlock(app, ID_FIRST_ZERO_LOSS);                  // 火眼金睛：单局 0 损失
        }
        if (r.cost <= 0 && r.highRisk == 0) {
            unlock(app, ID_CLEAN_RUN);                        // 全身而退：0 损失 + 0 高风险
        }
        if (r.highRisk >= 5) {
            unlock(app, ID_HEADSTRONG);                       // 头铁：单局 ≥5 次高风险
        }
        if (r.referenceLoss > 0 && r.cost >= r.referenceLoss) {
            unlock(app, ID_REVERSE_TEXTBOOK);                 // 反向教材：损失 ≥ 真实参考损失
        }
        if (hugeFont) {
            unlock(app, ID_HUGE_FONT_RUN);                    // 大字阅读
        }

        // 7) 累计型条件统一评估
        evaluate(app);
        AppLog.i("ACHV", "结算剧本 " + r.scriptId + " 损失 ￥" + r.cost
                + " 高风险 " + r.highRisk + " 止损 " + r.lowRisk);
    }

    /**
     * 取走待弹窗的成就 id（取完清空队列，返回顺序 = 成就定义顺序）。
     *
     * <p>取之前会补评估一次：新手引导完成（guide_done）、来源页复制、设置改动等条件
     * 不一定走 onRunFinished，借这一次评估把"已经达成但还没入队"的成就补上，
     * 保证回到首页时不会漏弹。</p>
     *
     * @return 待弹窗 id 列表，可能为空（没有新解锁）
     */
    public static List<String> drainPendingUnlocks(Context c) {
        List<String> ordered = new ArrayList<>();
        Context app = app(c);
        if (app == null) {
            return ordered;
        }
        evaluate(app);   // 补评：覆盖不在埋点链路上的条件（如新手引导完成）
        Set<String> pending = AchievementStore.pendingIds(app);
        if (pending.isEmpty()) {
            return ordered;
        }
        // 按定义顺序排，弹窗顺序稳定（同批解锁时先弹靠前的成就）
        final Map<String, Integer> order = new HashMap<>();
        List<AchievementDef> list = all(app);
        for (int i = 0; i < list.size(); i++) {
            order.put(list.get(i).id, i);
        }
        ordered.addAll(pending);
        Collections.sort(ordered, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int ia = order.containsKey(a) ? order.get(a) : Integer.MAX_VALUE;
                int ib = order.containsKey(b) ? order.get(b) : Integer.MAX_VALUE;
                if (ia != ib) {
                    return ia - ib;
                }
                return a.compareTo(b);
            }
        });
        AchievementStore.clearPending(app);
        return ordered;
    }

    // ---------------- 只读查询（UI 调用） ----------------

    /** 某个成就是否已解锁；id 非法时返回 false */
    public static boolean unlocked(Context c, String id) {
        Context app = app(c);
        if (app == null || id == null || id.isEmpty()) {
            return false;
        }
        return AchievementStore.isUnlocked(app, id);
    }

    /**
     * 某成就的当前进度（0..target，已解锁固定返回 target）。
     * 成就墙的「12/18」这类文字就来自这里。
     */
    public static int progress(Context c, AchievementDef d) {
        Context app = app(c);
        if (app == null || d == null) {
            return 0;
        }
        if (AchievementStore.isUnlocked(app, d.id)) {
            return d.target;
        }
        int value = currentValue(app, d);
        if (value < 0) {
            value = 0;
        }
        return Math.min(value, d.target);
    }

    /** 已解锁成就数量（成就墙分子） */
    public static int unlockedCount(Context c) {
        Context app = app(c);
        return app == null ? 0 : AchievementStore.unlockedCount(app);
    }

    /** 成就总数（成就墙分母，正常是 28） */
    public static int totalCount(Context c) {
        return all(c).size();
    }

    // ---------------- 埋点（立即评估 + 入队） ----------------

    /** 来源页复制/点击一条来源 */
    public static void countSourceTouch(Context c) {
        Context app = app(c);
        if (app == null) {
            return;
        }
        AchievementStore.addInt(app, AchievementStore.K_SOURCES_TOUCH, 1);
        evaluate(app);
    }

    /** 复盘页生成一次分享海报 */
    public static void countSharePoster(Context c) {
        Context app = app(c);
        if (app == null) {
            return;
        }
        AchievementStore.addInt(app, AchievementStore.K_SHARE_POSTER, 1);
        evaluate(app);
    }

    /** 切换一次深色/浅色主题（首页或我的页的太阳月亮按钮） */
    public static void countThemeSwitch(Context c) {
        Context app = app(c);
        if (app == null) {
            return;
        }
        AchievementStore.addInt(app, AchievementStore.K_THEME_SWITCH, 1);
        evaluate(app);
    }

    /**
     * 设置改动埋点。
     *
     * @param kind "font_style"（字体样式）/ "font_scale"（字号）/ "theme"（主题）
     *             —— 主题那次同时计入 theme_switch（护眼模式成就）
     */
    public static void countSettingChange(Context c, String kind) {
        Context app = app(c);
        if (app == null) {
            return;
        }
        if ("font_style".equals(kind)) {
            AchievementStore.addInt(app, AchievementStore.K_FONT_STYLE_CHANGES, 1);
        } else if ("font_scale".equals(kind)) {
            AchievementStore.addInt(app, AchievementStore.K_FONT_SCALE_CHANGES, 1);
        } else if ("theme".equals(kind)) {
            AchievementStore.addInt(app, AchievementStore.K_THEME_CHANGES, 1);
            AchievementStore.addInt(app, AchievementStore.K_THEME_SWITCH, 1);
        } else {
            return;   // 未知 kind 不记，防止日后写错参数把统计搞脏
        }
        evaluate(app);
    }

    /**
     * 保存了一本用户剧本（新建 / 编辑器保存 / 导入共用）。
     * 同一个剧本 id 只算一次（studio_saved 的语义是"保存过几本"，不是"按了几次保存"）。
     */
    public static void countStudioSave(Context c, String scriptId) {
        Context app = app(c);
        if (app == null) {
            return;
        }
        if (notEmpty(scriptId)
                && AchievementStore.addToSet(app, AchievementStore.K_SAVED_USER_SCRIPTS, scriptId)) {
            AchievementStore.addInt(app, AchievementStore.K_STUDIO_SAVED, 1);
        }
        evaluate(app);
    }

    /** 导入或导出一次剧本文件 */
    public static void countTransfer(Context c) {
        Context app = app(c);
        if (app == null) {
            return;
        }
        AchievementStore.addInt(app, AchievementStore.K_TRANSFER_COUNT, 1);
        evaluate(app);
    }

    // ---------------- 内部实现 ----------------

    /**
     * 评估所有累计型成就：算当前进度，达到 target 且没解锁过就解锁入队。
     * 单局事件型成就的当前进度只有 0/1，且只在 onRunFinished 里直接解锁，这里不会误判。
     */
    private static void evaluate(Context c) {
        if (c == null) {
            return;
        }
        List<AchievementDef> list = all(c);
        for (int i = 0; i < list.size(); i++) {
            AchievementDef d = list.get(i);
            if (AchievementStore.isUnlocked(c, d.id)) {
                continue;   // 已解锁：唯一性由 unlocked 集合保证，不再重复判定
            }
            if (currentValue(c, d) >= d.target) {
                unlock(c, d.id);
            }
        }
    }

    /** 解锁一个成就：唯一性检查 → 写 unlocked → 放进 pending 队列（集合去重） */
    private static void unlock(Context c, String id) {
        if (!AchievementStore.addUnlocked(c, id)) {
            return;   // 之前已经解锁过，不重复入队（保证同一成就只弹一次）
        }
        AchievementStore.addPending(c, id);
        AppLog.i("ACHV", "解锁成就 " + id);
    }

    /**
     * 算某成就的"原始进度值"（未截断）。
     * 单局事件型返回 0：它们不靠累计进度解锁，只在 {@link #onRunFinished} 里直接判定。
     */
    private static int currentValue(Context c, AchievementDef d) {
        switch (d.type) {
            case "plays_total":              // 累计完成局数（UserStore 现成的）
                return UserStore.plays(c);
            case "categories_all":           // 完成过的分类数
                return AchievementStore.getSetSize(c, AchievementStore.K_COMPLETED_CATEGORIES);
            case "builtin_scripts_all":      // 通关过的内置剧本数
                return AchievementStore.getSetSize(c, AchievementStore.K_COMPLETED_BUILTIN);
            case "zero_loss_streak":         // 当前连续 0 损失局数
                return AchievementStore.getInt(c, AchievementStore.K_ZERO_LOSS_STREAK);
            case "low_risk_total":           // 累计止损选择次数
                return AchievementStore.getInt(c, AchievementStore.K_LOW_RISK_TOTAL);
            case "script_runs":              // 任一剧本完成次数最大值
                return AchievementStore.maxRunCount(c);
            case "script_endings":           // 任一剧本收集结局数最大值
                return AchievementStore.maxEndingsCount(c);
            case "script_all_endings":       // 是否有内置剧本集齐全部结局
                return anyBuiltinAllEndings(c) ? 1 : 0;
            case "sources_touch":
                return AchievementStore.getInt(c, AchievementStore.K_SOURCES_TOUCH);
            case "share_poster":
                return AchievementStore.getInt(c, AchievementStore.K_SHARE_POSTER);
            case "theme_switch":
                return AchievementStore.getInt(c, AchievementStore.K_THEME_SWITCH);
            case "studio_saved":
                return AchievementStore.getInt(c, AchievementStore.K_STUDIO_SAVED);
            case "transfer_count":
                return AchievementStore.getInt(c, AchievementStore.K_TRANSFER_COUNT);
            case "settings_explore":         // 字体样式 / 字号 / 主题三项都改过
                return (AchievementStore.getInt(c, AchievementStore.K_FONT_STYLE_CHANGES) > 0
                        && AchievementStore.getInt(c, AchievementStore.K_FONT_SCALE_CHANGES) > 0
                        && AchievementStore.getInt(c, AchievementStore.K_THEME_CHANGES) > 0) ? 1 : 0;
            case "guide_done":               // 新手引导完成
                return SettingsStore.guideDone(c) ? 1 : 0;
            case "daily_streak":             // 连续游玩天数
                return AchievementStore.getInt(c, AchievementStore.K_DAILY_STREAK);
            case "weekend_run":              // 周末完成过一局
                return AchievementStore.getBool(c, AchievementStore.K_WEEKEND_RUN_SEEN) ? 1 : 0;
            case "run_huge_font":            // 超大字号完成过一局（事件型，兼作兜底）
                return AchievementStore.getBool(c, AchievementStore.K_HUGE_FONT_RUN) ? 1 : 0;
            // run_zero_loss / run_zero_loss_zero_high / run_high_risk / run_loss_ratio
            // 都是单局事件型，只在 onRunFinished 判定
            default:
                return 0;
        }
    }

    /**
     * 是否有内置剧本已经集齐它自己的全部结局。
     *
     * <p>只遍历"确实收集过结局"的剧本（prefs 里存在 endings_&lt;id&gt; 键），
     * 不用户剧本、也不每次解析 18 本，避免首页 onResume 触发评估时拖慢首帧。
     * 结局总数从剧本节点的 isEnd 数量得出（和 UI 判定结局同一个口径）。</p>
     */
    private static boolean anyBuiltinAllEndings(Context c) {
        for (String scriptId : AchievementStore.scriptIdsWithEndings(c)) {
            if (ScriptStore.isUserScript(c, scriptId)) {
                continue;   // 只对内置剧本判定
            }
            int total = endNodeCount(c, scriptId);
            if (total <= 0) {
                continue;   // 剧本读不到 / 没有结局节点：跳过
            }
            if (AchievementStore.getSetSize(c, AchievementStore.endingsKey(scriptId)) >= total) {
                return true;
            }
        }
        return false;
    }

    /** 数一本剧本里 isEnd=true 的结局节点数量；剧本读不到返回 0 */
    private static int endNodeCount(Context c, String scriptId) {
        Script script = ScriptRepository.load(c, scriptId);
        if (script == null) {
            return 0;
        }
        int count = 0;
        for (StoryNode node : script.nodes.values()) {
            if (node.isEnd) {
                count++;
            }
        }
        return count;
    }

    /**
     * 更新「连续游玩天数」和「周末游玩」两个日期相关统计。
     *
     * <p>规则：上次游玩是今天 → 天数不变（一天玩多局不重复加）；
     * 上次是昨天 → +1；更早或第一次 → 重置为 1。
     * 用字符串比较判断"昨天"：把今天减一天再格式化，不用解析日期，跨月跨年都不会错。</p>
     */
    private static void updateDailyAndWeekend(Context c) {
        Calendar now = Calendar.getInstance();
        String today = day(now);
        String last = AchievementStore.getString(c, AchievementStore.K_LAST_PLAY_DAY);
        int streak;
        if (today.equals(last)) {
            streak = Math.max(1, AchievementStore.getInt(c, AchievementStore.K_DAILY_STREAK));
        } else {
            Calendar yesterday = (Calendar) now.clone();
            yesterday.add(Calendar.DAY_OF_YEAR, -1);
            streak = day(yesterday).equals(last)
                    ? AchievementStore.getInt(c, AchievementStore.K_DAILY_STREAK) + 1 : 1;
        }
        AchievementStore.setString(c, AchievementStore.K_LAST_PLAY_DAY, today);
        AchievementStore.setInt(c, AchievementStore.K_DAILY_STREAK, streak);

        int dayOfWeek = now.get(Calendar.DAY_OF_WEEK);
        boolean weekend = dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY;
        AchievementStore.setInt(c, AchievementStore.K_LAST_PLAY_WEEKEND, weekend ? 1 : 0);
        if (weekend) {
            AchievementStore.setBool(c, AchievementStore.K_WEEKEND_RUN_SEEN, true);
        }
    }

    /** 把 Calendar 格式化成 yyyy-MM-dd（daily_streak 的日期口径） */
    private static String day(Calendar cal) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(cal.getTime());
    }

    /** 取 ApplicationContext 做存储（避免把 Activity 泄漏进静态缓存）；拿不到就退回原 Context */
    private static Context app(Context c) {
        if (c == null) {
            return null;
        }
        Context app = c.getApplicationContext();
        return app == null ? c : app;
    }

    /** 字符串非空判断（剧本 id / 结局 id 可能来自 Intent，null 和空串都当没有） */
    private static boolean notEmpty(String s) {
        return s != null && !s.isEmpty();
    }

    // ---------------- 定义加载 ----------------

    /**
     * 读 assets/data/achievements.json 并解析成定义列表（只成功时覆盖缓存）。
     * 解析失败（文件缺失 / JSON 语法错 / 数组为空）→ 打日志并退到内置兜底表，绝不抛出。
     */
    private static List<AchievementDef> loadDefs(Context c) {
        if (c == null) {
            return fallbackDefs();
        }
        try {
            String json = readAsset(c, ASSET_DEFS);
            JSONArray arr = new JSONObject(json).optJSONArray("achievements");
            if (arr == null || arr.length() == 0) {
                throw new Exception("achievements 数组缺失或为空");
            }
            List<AchievementDef> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;   // 数组里的非法项跳过，不影响其它成就
                }
                JSONObject cond = o.optJSONObject("condition");
                AchievementDef d = new AchievementDef(
                        o.optString("id"),
                        o.optString("name"),
                        o.optString("desc"),
                        o.optString("group", "其他"),
                        o.optString("icon", "book"),
                        o.optString("rarity", "bronze"),
                        o.optBoolean("hidden", false),
                        cond == null ? "" : cond.optString("type"),
                        cond == null ? 1 : cond.optInt("target", 1));
                if (d.id.isEmpty() || d.type.isEmpty()) {
                    AppLog.i("ACHV", "跳过不完整的成就定义 #" + i);
                    continue;
                }
                list.add(d);
            }
            if (!list.isEmpty()) {
                AppLog.i("ACHV", "成就定义加载完成 " + list.size() + " 条");
                return Collections.unmodifiableList(list);
            }
        } catch (Exception e) {
            AppLog.e("ACHV", "成就定义读取失败，改用内置兜底表", e);
        }
        return fallbackDefs();
    }

    /** 把 assets 里的文件整个读成 UTF-8 字符串（和 ScriptRepository 一样的朴素读法，不引依赖） */
    private static String readAsset(Context c, String path) throws Exception {
        InputStream in = c.getAssets().open(path);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        in.close();
        return new String(out.toByteArray(), "UTF-8");
    }

    /**
     * 内置兜底定义表：一行一个成就，字段顺序
     * {@code id|名称|分组|图标|稀有度|是否隐藏(0/1)|条件类型|目标值}。
     *
     * <p>只在 assets 里的 achievements.json 读不出来时使用（正常打包不会走到）。
     * 没有描述文案（desc 用名称兜底），但 id / 条件全对，能保证成就墙和解锁逻辑不崩、不空白。</p>
     */
    private static final String[] FALLBACK_ROWS = {
            "first_play|初次翻书|入门|book|bronze|0|plays_total|1",
            "plays_6|入门六局|入门|books|bronze|0|plays_total|6",
            "plays_12|书虫|入门|shelf|silver|0|plays_total|12",
            "all_categories|六类通读|进度|six|silver|0|categories_all|6",
            "all_scripts|通关书库|进度|shelf|gold|0|builtin_scripts_all|18",
            "first_zero_loss|火眼金睛|安全|eye|silver|0|run_zero_loss|1",
            "clean_run|全身而退|安全|shield|gold|0|run_zero_loss_zero_high|1",
            "zero_loss_3|三连零损|安全|flame|silver|0|zero_loss_streak|3",
            "low_risk_50|止损达人|安全|hand|silver|0|low_risk_total|50",
            "script_3_times|又是我|收集|repeat|bronze|0|script_runs|3",
            "endings_3|结局收藏家|收集|cards|silver|0|script_endings|3",
            "all_endings|全结局收藏|收集|crown|gold|0|script_all_endings|1",
            "sources_5|追根溯源|溯源|magnifier|bronze|0|sources_touch|5",
            "sources_20|案例精读|溯源|book_mag|silver|0|sources_touch|20",
            "studio_1|小小编剧|创作|quill|bronze|0|studio_saved|1",
            "share_1|分享有礼|创作|share|bronze|0|share_poster|1",
            "studio_3|工坊达人|创作|workshop|silver|0|studio_saved|3",
            "transfer_1|搬运工|创作|box|bronze|0|transfer_count|1",
            "first_night|护眼模式|工具|moon|bronze|0|theme_switch|1",
            "huge_font_run|大字阅读|工具|font|silver|0|run_huge_font|1",
            "guide_done|新手毕业|工具|flag|bronze|0|guide_done|1",
            "settings_explore|设置探索者|工具|gear|bronze|0|settings_explore|1",
            "daily_3|每日反诈|习惯|calendar|silver|0|daily_streak|3",
            "weekend_1|周末也不忘|习惯|weekend|bronze|0|weekend_run|1",
            "headstrong|头铁|隐藏|horn|silver|1|run_high_risk|5",
            "reverse_textbook|反向教材|隐藏|skull|silver|1|run_loss_ratio|1",
            "same_script_5|老熟人|隐藏|mask|bronze|1|script_runs|5",
            "zero_loss_5|零损五连|隐藏|chain|gold|1|zero_loss_streak|5"
    };

    /** 把 {@link #FALLBACK_ROWS} 解析成定义列表（desc 用名称兜底，避免成就墙出现空描述） */
    private static List<AchievementDef> fallbackDefs() {
        List<AchievementDef> list = new ArrayList<>();
        for (String row : FALLBACK_ROWS) {
            String[] f = row.split("\\|");
            if (f.length < 8) {
                continue;
            }
            int target = 1;
            try {
                target = Integer.parseInt(f[7]);
            } catch (Exception ignore) {
                // target 写坏时按 1 处理：宁可条件宽松，也不能让进度计算抛异常
            }
            list.add(new AchievementDef(f[0], f[1], f[1], f[2], f[3], f[4],
                    "1".equals(f[5]), f[6], target));
        }
        return Collections.unmodifiableList(list);
    }
}
