package com.example.antifraud.engine;

import android.content.Context;
import android.content.SharedPreferences;

import com.example.antifraud.model.Script;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 每局游玩历史（只给分析报告用，存最近 30 局）。
 *
 * <p><b>存哪：</b>SharedPreferences 文件 {@code antifraud_runs}，只有一个键 {@code history}，
 * 值是一段 JSON 数组字符串（旧 → 新）。最多保留 30 条，超了丢最老的。全本地、零权限、不联网。</p>
 *
 * <p><b>什么时候写：</b>{@code ReviewActivity.onCreate} 的 {@code savedInstanceState == null}
 * 分支里（和成就结算同一个守卫），一局只记一次；旋转屏幕/切主题重建不会重复记。</p>
 *
 * <p><b>为什么记录时就把 ehi/eme/etot 与 dc/dt 算好：</b>这些值依赖「这一局每一步的明细」，
 * 而明细（{@link PathRecorder}）是内存单例，App 一退就没了。历史里只存每局汇总，
 * 分析引擎以后只读汇总，不用再回放路径，既快又省空间。</p>
 *
 * <p><b>字段含义</b>（契约 §1，顺序固定）：</p>
 * <pre>
 * {"t":时间,"sid":剧本id,"cat":分类,"cost":损失,"ref":参考损失,"steps":步数,
 *  "hi"/"me"/"lo":高/中/低风险步数,
 *  "ehi"/"eme"/"etot":开局前 max(3, ceil(steps*0.3)) 步的高/中/低风险步数,
 *  "dc"/"dt":处置类选择正确数/总数,
 *  "end":结局节点id}
 * </pre>
 *
 * <p><b>异常策略：</b>JSON 写坏/读坏一律不崩——读坏时当作空历史重新开始；
 * 记录失败只打日志，不影响复盘页和成就系统。</p>
 */
public final class RunHistoryStore {

    /** SharedPreferences 文件名 */
    private static final String PREF = "antifraud_runs";
    /** 存历史 JSON 数组的键 */
    private static final String KEY_HISTORY = "history";
    /** 最多保留多少局（契约 §1） */
    private static final int MAX_RECORDS = 30;

    /**
     * 处置类关键词（契约 §1）：玩家这一步的 tag 里带这些词，就算一次「处置类选择」。
     * 意思是他意识到要报警/留证据/告诉家长/止损，而不是继续配合骗子。
     */
    private static final String[] DISPOSE_KEYWORDS = {
            "报警", "报案", "96110", "证据", "保存", "告诉", "家长", "老师",
            "家人", "挂失", "冻结", "停手", "止损", "拒绝", "挂断", "核实", "举报", "截图"
    };

    /** 私有构造：纯静态工具类，不允许 new */
    private RunHistoryStore() {
    }

    /**
     * 一条历史记录（一局）。字段全部 public final，只读。
     * UI 不直接用它（只经 {@link AnalysisEngine}），保留 public 是给引擎和排查用。
     */
    public static final class RunRecord {
        /** 完成时间（epoch 毫秒） */
        public final long t;
        /** 剧本 id */
        public final String sid;
        /** 剧本分类 id */
        public final String cat;
        /** 本局损失（元） */
        public final int cost;
        /** 该剧本真实案件参考损失（元），0 表示没写 */
        public final int ref;
        /** 本局总步数 */
        public final int steps;
        /** 高风险步数 */
        public final int hi;
        /** 中风险步数 */
        public final int me;
        /** 低风险步数 */
        public final int lo;
        /** 开局窗口的高风险步数 */
        public final int ehi;
        /** 开局窗口的中风险步数 */
        public final int eme;
        /** 开局窗口总步数 */
        public final int etot;
        /** 处置类选择里正确的次数（低风险） */
        public final int dc;
        /** 处置类选择总次数 */
        public final int dt;
        /** 结局节点 id（没走到结局时为空串） */
        public final String end;

        RunRecord(long t, String sid, String cat, int cost, int ref, int steps,
                  int hi, int me, int lo, int ehi, int eme, int etot,
                  int dc, int dt, String end) {
            this.t = t;
            this.sid = sid == null ? "" : sid;
            this.cat = cat == null ? "" : cat;
            this.cost = cost;
            this.ref = ref;
            this.steps = steps;
            this.hi = hi;
            this.me = me;
            this.lo = lo;
            this.ehi = ehi;
            this.eme = eme;
            this.etot = etot;
            this.dc = dc;
            this.dt = dt;
            this.end = end == null ? "" : end;
        }
    }

    /**
     * 记录一局（不带结局节点 id 的兼容入口）。
     *
     * <p>契约冻结的 4 参签名保留可用；结局节点 id 拿不到时 end 记空串，
     * 分析引擎的六维公式不使用 end 字段，所以不影响报告。</p>
     */
    public static void recordRun(Context c, String scriptId, Script script, PathRecorder rec) {
        recordRun(c, scriptId, script, rec, "");
    }

    /**
     * 记录一局：把这一局汇总成一条 JSON 追加进历史（最多 30 条，旧→新）。
     *
     * @param c            任意 Context
     * @param scriptId     剧本 id（可能为 null，存空串）
     * @param script       剧本对象（可能为 null，此时 ref=0、cat=""）
     * @param rec          本局路径记录器（聊天页每一步都记在这里）
     * @param endingNodeId 结局节点 id（来自 ReviewActivity 的 Intent extra，可为 null）
     */
    public static void recordRun(Context c, String scriptId, Script script,
                                 PathRecorder rec, String endingNodeId) {
        Context app = app(c);
        if (app == null || rec == null) {
            return;   // 没有上下文/没有路径：这一局无处可记，直接跳过（不崩）
        }
        JSONObject o;
        try {
            List<PathRecorder.Step> steps = rec.getSteps();
            int total = steps.size();
            int hi = 0;
            int me = 0;
            int lo = 0;
            for (PathRecorder.Step s : steps) {
                if ("high".equals(s.risk)) {
                    hi++;
                } else if ("medium".equals(s.risk)) {
                    me++;
                } else if ("low".equals(s.risk)) {
                    lo++;
                }
            }
            // 开局窗口：前 max(3, ceil(steps*0.3)) 步（至少 3 步，不足 3 步按实际步数）
            int window = Math.min(total, Math.max(3, (int) Math.ceil(total * 0.3)));
            int ehi = 0;
            int eme = 0;
            for (int i = 0; i < window; i++) {
                PathRecorder.Step s = steps.get(i);
                if ("high".equals(s.risk)) {
                    ehi++;
                } else if ("medium".equals(s.risk)) {
                    eme++;
                }
            }
            // 处置类：tag 命中关键词的步，其中低风险算「处置正确」
            int dt = 0;
            int dc = 0;
            for (PathRecorder.Step s : steps) {
                if (!isDisposeStep(s.tag)) {
                    continue;
                }
                dt++;
                if ("low".equals(s.risk)) {
                    dc++;
                }
            }
            o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("sid", scriptId == null ? "" : scriptId);
            o.put("cat", script == null || script.category == null ? "" : script.category);
            o.put("cost", Math.max(0, rec.totalCost()));
            o.put("ref", script == null ? 0 : Math.max(0, script.referenceLoss));
            o.put("steps", total);
            o.put("hi", hi);
            o.put("me", me);
            o.put("lo", lo);
            o.put("ehi", ehi);
            o.put("eme", eme);
            o.put("etot", window);
            o.put("dc", dc);
            o.put("dt", dt);
            o.put("end", endingNodeId == null ? "" : endingNodeId);
        } catch (Exception e) {
            AppLog.e("RUNS", "组装本局记录失败，跳过这一条", e);
            return;
        }
        try {
            JSONArray arr = readArray(app);
            arr.put(o);
            // 超过 30 条：从最老的开始丢（数组头部是旧记录）
            while (arr.length() > MAX_RECORDS) {
                arr.remove(0);
            }
            writeArray(app, arr);
            AppLog.i("RUNS", "记录一局 " + o.optString("sid") + " 损失 " + o.optInt("cost")
                    + " 步数 " + o.optInt("steps") + " 历史 " + arr.length() + " 条");
        } catch (Exception e) {
            AppLog.e("RUNS", "写入历史失败（分析报告少这一局，不影响游玩）", e);
        }
    }

    /**
     * 最近 max 局记录，按时间正序（旧 → 新）。
     *
     * @param max 最多取多少条；&lt;=0 时返回空列表
     * @return 记录列表；没有历史或解析失败时返回空列表（不会为 null）
     */
    public static List<RunRecord> recent(Context c, int max) {
        List<RunRecord> out = new ArrayList<>();
        Context app = app(c);
        if (app == null || max <= 0) {
            return out;
        }
        JSONArray arr = readArray(app);
        int start = Math.max(0, arr.length() - max);
        for (int i = start; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;   // 数组里混进非对象：跳过，不影响其它记录
            }
            out.add(new RunRecord(
                    o.optLong("t", 0L),
                    o.optString("sid", ""),
                    o.optString("cat", ""),
                    o.optInt("cost", 0),
                    o.optInt("ref", 0),
                    o.optInt("steps", 0),
                    o.optInt("hi", 0),
                    o.optInt("me", 0),
                    o.optInt("lo", 0),
                    o.optInt("ehi", 0),
                    o.optInt("eme", 0),
                    o.optInt("etot", 0),
                    o.optInt("dc", 0),
                    o.optInt("dt", 0),
                    o.optString("end", "")));
        }
        return out;
    }

    /** 历史里一共存了多少局（0..30） */
    public static int count(Context c) {
        Context app = app(c);
        return app == null ? 0 : readArray(app).length();
    }

    /** 清空分析历史（契约里暂未接 UI 入口；留作以后「清空分析记录」用） */
    public static void clear(Context c) {
        Context app = app(c);
        if (app != null) {
            prefs(app).edit().remove(KEY_HISTORY).apply();
        }
    }

    // ---------------- 内部实现 ----------------

    /** 这一步算不算「处置类选择」：tag 里带任一关键词即可 */
    private static boolean isDisposeStep(String tag) {
        if (tag == null || tag.isEmpty()) {
            return false;
        }
        for (String kw : DISPOSE_KEYWORDS) {
            if (tag.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    /** 读历史数组；读不到/写坏时返回空数组（同时把坏数据清掉不反复报错） */
    private static JSONArray readArray(Context c) {
        try {
            String json = prefs(c).getString(KEY_HISTORY, "");
            if (json != null && !json.isEmpty()) {
                return new JSONArray(json);
            }
        } catch (Exception e) {
            AppLog.e("RUNS", "历史 JSON 解析失败，按空历史处理", e);
        }
        return new JSONArray();
    }

    /** 把历史数组写回 SharedPreferences（apply 异步写盘，不卡界面） */
    private static void writeArray(Context c, JSONArray arr) {
        prefs(c).edit().putString(KEY_HISTORY, arr.toString()).apply();
    }

    /** 拿 SharedPreferences，每次现取，不在类里存静态 Context（避免内存泄漏） */
    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 取 ApplicationContext 做存储（拿不到就退回原 Context） */
    private static Context app(Context c) {
        if (c == null) {
            return null;
        }
        Context app = c.getApplicationContext();
        return app == null ? c : app;
    }
}
