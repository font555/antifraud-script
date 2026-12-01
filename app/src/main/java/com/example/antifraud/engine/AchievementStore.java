package com.example.antifraud.engine;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 成就系统的本地存储（<b>只给 {@link AchievementEngine} 内部使用</b>，UI 一律走引擎的公开 API）。
 *
 * <p>存一个 SharedPreferences 文件 {@code antifraud_achv}，不联网、不上传、不需要权限。
 * 内容一共四类：</p>
 * <ol>
 *   <li><b>解锁状态</b>：{@code unlocked}（已解锁成就 id）、{@code pending}（待弹窗的 id 队列）；
 *       pending 用集合存，天然去重——同一成就不会在队列里出现两次；</li>
 *   <li><b>计数器</b>：runs / sources_touch / share_poster / theme_switch / studio_saved_count /
 *       transfer_count / font_style_changes / font_scale_changes / theme_changes / low_risk_total /
 *       zero_loss_streak / max_zero_loss_streak / daily_streak；</li>
 *   <li><b>字符串与布尔</b>：last_play_day（yyyy-MM-dd）、last_play_weekend（0/1）、
 *       huge_font_run、weekend_run_seen；</li>
 *   <li><b>按剧本的进度</b>：{@code run_<剧本id>} 完成次数、{@code endings_<剧本id>} 已收集结局 id 集合；
 *       另有 completed_builtin（通关过的内置剧本）、completed_categories（完成的分类）、
 *       saved_user_scripts（保存过的用户剧本 id，用于 studio_saved 去重）。</li>
 * </ol>
 *
 * <p><b>为什么键名做成 public 常量：</b>所有计数器都由引擎"读-改-写"，
 * 每个都写一对 get/set 方法会有几十个几乎一样的方法。这里只留一套通用读写方法，
 * 键名集中在本类声明（存储结构一目了然），既省代码也避免两边把键名写串。</p>
 *
 * <p><b>异常策略：</b>SharedPreferences 的读写不会抛受检异常；所有方法都做了 null / 空串兜底，
 * 存储文件损坏时最坏效果是"成就进度归零"，不会让 App 崩。</p>
 */
public final class AchievementStore {

    /** SharedPreferences 文件名；和用户数据/设置分开，方便单独排查或清空 */
    private static final String PREF = "antifraud_achv";

    // ---------------- 集合型键：解锁状态与"去重"用 ----------------

    /** 已解锁成就 id 集合（StringSet） */
    public static final String K_UNLOCKED = "unlocked";
    /** 待弹窗成就 id 集合（StringSet，天然去重；被 drainPendingUnlocks 取走后清空） */
    public static final String K_PENDING = "pending";
    /** 完成过的内置剧本 id（StringSet）——all_scripts 进度 */
    public static final String K_COMPLETED_BUILTIN = "completed_builtin";
    /** 完成过的骗局分类 id（StringSet）——all_categories 进度 */
    public static final String K_COMPLETED_CATEGORIES = "completed_categories";
    /** 保存过的用户剧本 id（StringSet）——studio_saved 按 id 去重 */
    public static final String K_SAVED_USER_SCRIPTS = "saved_user_scripts";

    // ---------------- 计数器键 ----------------

    /** 累计完成局数（和 UserStore.plays 同步增加；plays_total 判定以 UserStore 为准，这里留作统计） */
    public static final String K_RUNS = "runs";
    /** 来源页查看/复制次数 */
    public static final String K_SOURCES_TOUCH = "sources_touch";
    /** 生成分享海报次数 */
    public static final String K_SHARE_POSTER = "share_poster";
    /** 深色模式切换次数（护眼模式成就） */
    public static final String K_THEME_SWITCH = "theme_switch";
    /** 保存过的用户剧本数量（按 id 去重后累加） */
    public static final String K_STUDIO_SAVED = "studio_saved_count";
    /** 剧本导入/导出次数 */
    public static final String K_TRANSFER_COUNT = "transfer_count";
    /** 字体样式修改次数 */
    public static final String K_FONT_STYLE_CHANGES = "font_style_changes";
    /** 字号修改次数 */
    public static final String K_FONT_SCALE_CHANGES = "font_scale_changes";
    /** 主题设置修改次数 */
    public static final String K_THEME_CHANGES = "theme_changes";
    /** 累计「及时止损」（低风险）选择次数 */
    public static final String K_LOW_RISK_TOTAL = "low_risk_total";
    /** 当前连续 0 损失局数（有一局亏损就清零） */
    public static final String K_ZERO_LOSS_STREAK = "zero_loss_streak";
    /** 历史最长连续 0 损失局数（断连后仍保留，供成就墙展示） */
    public static final String K_MAX_ZERO_LOSS_STREAK = "max_zero_loss_streak";
    /** 连续登录游玩天数 */
    public static final String K_DAILY_STREAK = "daily_streak";

    // ---------------- 字符串 / 布尔键 ----------------

    /** 最后一次完成游戏的日期，格式 yyyy-MM-dd（daily_streak 用） */
    public static final String K_LAST_PLAY_DAY = "last_play_day";
    /** 最后一次完成游戏是否在周末（int 0/1，契约要求保留） */
    public static final String K_LAST_PLAY_WEEKEND = "last_play_weekend";
    /** 是否在「超大」字号下完成过一局 */
    public static final String K_HUGE_FONT_RUN = "huge_font_run";
    /** 是否在周末完成过一局 */
    public static final String K_WEEKEND_RUN_SEEN = "weekend_run_seen";

    /** 单剧本完成次数键前缀：run_&lt;剧本id&gt; → int */
    private static final String PREFIX_RUN = "run_";
    /** 单剧本已收集结局键前缀：endings_&lt;剧本id&gt; → StringSet */
    private static final String PREFIX_ENDINGS = "endings_";

    /** 私有构造：纯静态工具类，不允许 new */
    private AchievementStore() {
    }

    /**
     * 拿 SharedPreferences 对象，每次现取（系统有缓存，开销极小），
     * 不在类里存静态 Context，避免内存泄漏。
     */
    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    // ---------------- 通用读写 ----------------

    /** 读一个 int 计数器，没写过时返回 0（成就进度天然从 0 开始） */
    public static int getInt(Context c, String key) {
        return prefs(c).getInt(key, 0);
    }

    /**
     * 计数器加 delta 并落盘，返回加完之后的新值。
     * 用 apply() 异步写盘，不阻塞界面线程。
     */
    public static int addInt(Context c, String key, int delta) {
        SharedPreferences p = prefs(c);
        int now = p.getInt(key, 0) + delta;
        p.edit().putInt(key, now).apply();
        return now;
    }

    /** 直接写一个 int（用于"清零"或"记录最大值"这类场景） */
    public static void setInt(Context c, String key, int value) {
        prefs(c).edit().putInt(key, value).apply();
    }

    /** 读一个布尔开关，没写过时 false */
    public static boolean getBool(Context c, String key) {
        return prefs(c).getBoolean(key, false);
    }

    /** 写一个布尔开关 */
    public static void setBool(Context c, String key, boolean value) {
        prefs(c).edit().putBoolean(key, value).apply();
    }

    /** 读一个字符串，没写过时返回空串（避免上层到处判 null） */
    public static String getString(Context c, String key) {
        String v = prefs(c).getString(key, "");
        return v == null ? "" : v;
    }

    /** 写一个字符串（null 一律存空串，避免存出 "null" 文本） */
    public static void setString(Context c, String key, String value) {
        prefs(c).edit().putString(key, value == null ? "" : value).apply();
    }

    /**
     * 读一个 StringSet 的副本。
     * 一定要复制：SharedPreferences 返回的集合不允许被就地修改，否则会抛 UnsupportedOperationException。
     */
    public static Set<String> getSet(Context c, String key) {
        return new HashSet<>(prefs(c).getStringSet(key, Collections.<String>emptySet()));
    }

    /** 集合大小（不复制，直接读 size，开销小） */
    public static int getSetSize(Context c, String key) {
        return prefs(c).getStringSet(key, Collections.<String>emptySet()).size();
    }

    /** 集合里是否包含某个值 */
    public static boolean setContains(Context c, String key, String value) {
        return value != null && prefs(c).getStringSet(key, Collections.<String>emptySet()).contains(value);
    }

    /**
     * 往集合里加一个值（去重），返回 true 表示这次是新加进去的。
     * 读-改-写是"复制 → 修改 → 整个集合写回"，这是 SharedPreferences 存 StringSet 的标准做法。
     */
    public static boolean addToSet(Context c, String key, String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        SharedPreferences p = prefs(c);
        Set<String> now = new HashSet<>(p.getStringSet(key, Collections.<String>emptySet()));
        if (!now.add(value)) {
            return false;   // 已经在里面，不用写盘
        }
        p.edit().putStringSet(key, now).apply();
        return true;
    }

    /** 清空一个集合（用于取走待弹窗队列） */
    public static void clearSet(Context c, String key) {
        prefs(c).edit().remove(key).apply();
    }

    // ---------------- 解锁状态与待弹窗队列 ----------------

    /** 某个成就是否已解锁 */
    public static boolean isUnlocked(Context c, String id) {
        return setContains(c, K_UNLOCKED, id);
    }

    /** 标记成就是否已解锁，返回 true 表示这是首次解锁（用于只入队一次） */
    public static boolean addUnlocked(Context c, String id) {
        return addToSet(c, K_UNLOCKED, id);
    }

    /** 已解锁成就数量（成就墙 X/28 的分子） */
    public static int unlockedCount(Context c) {
        return getSetSize(c, K_UNLOCKED);
    }

    /** 把成就加入待弹窗队列（集合去重，重复加不会出现两次弹窗） */
    public static void addPending(Context c, String id) {
        addToSet(c, K_PENDING, id);
    }

    /** 当前待弹窗的成就 id（副本，按集合无序） */
    public static Set<String> pendingIds(Context c) {
        return getSet(c, K_PENDING);
    }

    /** 清空待弹窗队列（引擎按定义顺序排好队后调用） */
    public static void clearPending(Context c) {
        clearSet(c, K_PENDING);
    }

    // ---------------- 每本剧本的进度 ----------------

    /** 单剧本完成次数键：run_&lt;剧本id&gt; */
    public static String runKey(String scriptId) {
        return PREFIX_RUN + scriptId;
    }

    /** 单剧本已收集结局键：endings_&lt;剧本id&gt; */
    public static String endingsKey(String scriptId) {
        return PREFIX_ENDINGS + scriptId;
    }

    /** 某本剧本累计完成次数 */
    public static int scriptRunCount(Context c, String scriptId) {
        if (scriptId == null || scriptId.isEmpty()) {
            return 0;
        }
        return getInt(c, runKey(scriptId));
    }

    /** 某本剧本完成次数 +1，返回新值 */
    public static int addScriptRun(Context c, String scriptId) {
        if (scriptId == null || scriptId.isEmpty()) {
            return 0;
        }
        return addInt(c, runKey(scriptId), 1);
    }

    /**
     * 记录某本剧本收集到一个结局节点 id，返回 true 表示这是新结局。
     * 同一个结局重复走（比如重玩又选到同一结局）不会重复计数。
     */
    public static boolean addEnding(Context c, String scriptId, String endingNodeId) {
        if (scriptId == null || scriptId.isEmpty()) {
            return false;
        }
        return addToSet(c, endingsKey(scriptId), endingNodeId);
    }

    /** 所有剧本里完成次数的最大值（script_runs 进度：任一剧本达到 3/5 次） */
    public static int maxRunCount(Context c) {
        int max = 0;
        for (String key : prefs(c).getAll().keySet()) {
            if (!key.startsWith(PREFIX_RUN)) {
                continue;
            }
            int v = prefs(c).getInt(key, 0);
            if (v > max) {
                max = v;
            }
        }
        return max;
    }

    /** 所有剧本里已收集结局数量的最大值（script_endings 进度：任一剧本收集到 3 个） */
    public static int maxEndingsCount(Context c) {
        int max = 0;
        for (String key : prefs(c).getAll().keySet()) {
            if (!key.startsWith(PREFIX_ENDINGS)) {
                continue;
            }
            int v = prefs(c).getStringSet(key, Collections.<String>emptySet()).size();
            if (v > max) {
                max = v;
            }
        }
        return max;
    }

    /**
     * 有收集过结局的剧本 id 列表（按 id 排序）。
     * script_all_endings 只遍历这些剧本，避免每次都把 18 本内置剧本全部解析一遍。
     */
    public static List<String> scriptIdsWithEndings(Context c) {
        List<String> ids = new ArrayList<>();
        for (String key : prefs(c).getAll().keySet()) {
            if (!key.startsWith(PREFIX_ENDINGS)) {
                continue;
            }
            String id = key.substring(PREFIX_ENDINGS.length());
            if (!id.isEmpty()) {
                ids.add(id);
            }
        }
        Collections.sort(ids);
        return ids;
    }
}
