package com.example.antifraud.engine;

import android.content.Context;

import com.example.antifraud.model.Category;
import com.example.antifraud.model.Script;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 反诈能力分析引擎：把 {@link RunHistoryStore} 的历史对局 + 成就数据，聚合成一份六维报告。
 *
 * <p><b>只读：</b>本类不写任何存储，UI 只调 {@link #compute(Context)} 拿 {@link Report} 渲染。
 * 数据来源两路：①最近 30 局对局汇总（{@link RunHistoryStore}）；
 * ②成就系统的累计数据（{@link AchievementStore} 的公开计数器/集合 + {@link AchievementEngine#unlockedCount}）。</p>
 *
 * <p><b>六维（0..100）：</b></p>
 * <ol>
 *   <li>识破力 insight：开局（前 max(3,ceil(steps*0.3)) 步）低风险占比，medium 算 0.5，按 etot 加权；</li>
 *   <li>自控力 control：100*(1-hi/max(1,steps))，按 steps 加权；</li>
 *   <li>止损力 stoploss：100*(1-min(1,cost/ref))，按 ref 加权（ref 为 0 的局不参与加权）；</li>
 *   <li>处置力 dispose：100*Σdc/Σdt（报警/留证据/告诉家长这类处置选择的正确率）；</li>
 *   <li>知识面 breadth：60*min(1,覆盖分类/6) + 40*min(1,通关内置剧本/18)；</li>
 *   <li>复盘力 review：来源页 35 + 分享海报 25 + 成就解锁 25 + 连续天数 15 的加权和。</li>
 * </ol>
 *
 * <p><b>综合分：</b>权重 20/20/20/15/15/10，只对 {@code enough=true} 的维度做加权归一
 * ——样本不够的维度不拖分，也不会被当成 0 分误伤。</p>
 *
 * <p><b>空历史：</b>一局都没玩也安全——返回 empty=true 的报告（6 个维度齐全、分数 0、enough=false），
 * UI 据此显示空状态，其余字段都给安全默认值。</p>
 */
public final class AnalysisEngine {

    /** 维度 id（顺序即 Report.dims 的顺序） */
    private static final String[] DIM_IDS = {"insight", "control", "stoploss", "dispose", "breadth", "review"};
    /** 维度中文名 */
    private static final String[] DIM_NAMES = {"识破力", "自控力", "止损力", "处置力", "知识面", "复盘力"};
    /** 六维权重（合计 100），综合分只用 enough=true 的部分归一 */
    private static final int[] DIM_WEIGHTS = {20, 20, 20, 15, 15, 10};

    /** 知识面公式里的分类总数 / 内置剧本总数（契约固定值） */
    private static final int CATEGORY_TOTAL = 6;
    private static final int BUILTIN_TOTAL = 18;
    /** 复盘力公式里的目标值 */
    private static final int SOURCES_GOAL = 20;
    private static final int SHARES_GOAL = 3;
    private static final int ACHV_GOAL = 28;
    private static final int STREAK_GOAL = 3;
    /** 样本门槛：开局总步数 / 高风险样本 / 处置选择数 */
    private static final int INSIGHT_MIN_ETOT = 3;
    private static final int CONTROL_MIN_STEPS = 3;
    private static final int STOPLOSS_MIN_REF_RUNS = 1;
    private static final int DISPOSE_MIN_DT = 2;
    /** 最近趋势条数 */
    private static final int RECENT_LIMIT = 5;
    /** 「无短板」判定：最低两维都 ≥ 这个分就不再硬推建议 */
    private static final int NO_WEAK_SCORE = 80;

    /** 私有构造：纯静态工具类，不允许 new */
    private AnalysisEngine() {
    }

    /** 六维之一。UI 只读，用来画雷达图和明细行。 */
    public static final class Dim {
        /** 维度 id：insight/control/stoploss/dispose/breadth/review */
        public final String id;
        /** 维度名：识破力/自控力/止损力/处置力/知识面/复盘力 */
        public final String name;
        /** 一句点评（样本不足时也给出提示文案） */
        public final String comment;
        /** 分数 0..100 */
        public final int score;
        /** 样本是否足够；false 时 UI 显示「样本不足」，综合分不计这一维 */
        public final boolean enough;

        public Dim(String id, String name, int score, boolean enough, String comment) {
            this.id = id;
            this.name = name;
            this.score = score;
            this.enough = enough;
            this.comment = comment == null ? "" : comment;
        }
    }

    /** 一份完整报告。所有字段 public final，UI 只读。 */
    public static final class Report {
        /** 综合分 0..100（只对有样本的维度按权重归一） */
        public final int overall;
        /** 等级 S/A/B/C */
        public final String grade;
        /** 类型标签：洞察型/稳健型/学习型/新芽型/冲动型/成长型 */
        public final String typeLabel;
        /** 一两句总结（最高维 + 最低两维拼接） */
        public final String summary;
        /** 固定 6 个：识破/自控/止损/处置/知识/复盘 */
        public final Dim[] dims;
        /** 历史局数（0..30） */
        public final int runCount;
        /** 是否没有历史（UI 显示空状态） */
        public final boolean empty;
        /** 最近 5 局高风险次数（旧 → 新） */
        public final List<Integer> recentHigh;
        /** 最近 5 局损失金额（旧 → 新） */
        public final List<Integer> recentLoss;
        /** 2~3 条下一步建议 */
        public final List<String> suggestions;
        /** 最近一局时间（epoch 毫秒）；没有历史时为 0 */
        public final long updatedAt;

        public Report(int overall, String grade, String typeLabel, String summary, Dim[] dims,
                      int runCount, boolean empty, List<Integer> recentHigh, List<Integer> recentLoss,
                      List<String> suggestions, long updatedAt) {
            this.overall = overall;
            this.grade = grade;
            this.typeLabel = typeLabel;
            this.summary = summary;
            this.dims = dims;
            this.runCount = runCount;
            this.empty = empty;
            this.recentHigh = recentHigh;
            this.recentLoss = recentLoss;
            this.suggestions = suggestions;
            this.updatedAt = updatedAt;
        }
    }

    /**
     * 计算当前分析报告（只读，可在任意页面随时调）。
     *
     * <p>耗时点只有读 30 条历史的 JSON 和一次成就计数器读取；建议推荐会调
     * {@link ScriptRepository#loadAll(Context)}（内置剧本有内存缓存），首页 onResume 调一次无压力。</p>
     */
    public static Report compute(Context c) {
        if (c == null) {
            return emptyReport();
        }
        List<RunHistoryStore.RunRecord> runs = RunHistoryStore.recent(c, 30);
        int runCount = RunHistoryStore.count(c);
        if (runCount <= 0 || runs.isEmpty()) {
            return emptyReport();
        }
        if (runCount > runs.size()) {
            runCount = runs.size();   // 防御：极端坏数据下以真正参与计算的条数为准
        }

        // ---------------- 逐局累加 ----------------
        double insightSum = 0;      // Σ 单局识破率 × etot
        double insightW = 0;        // Σ etot
        int insightEtot = 0;        // 全部记录 etot 合计（样本判定）
        double controlSum = 0;      // Σ 单局自控分 × steps
        double controlW = 0;        // Σ steps
        int controlSteps = 0;       // 全部记录 steps 合计
        double stopSum = 0;         // Σ 单局止损分 × ref
        double stopW = 0;           // Σ ref
        int refRuns = 0;            // 有参考损失的局数
        int disposeDc = 0;
        int disposeDt = 0;
        long updatedAt = 0L;
        for (RunHistoryStore.RunRecord r : runs) {
            if (r.t > updatedAt) {
                updatedAt = r.t;
            }
            // 识破力：开局窗口里 (低风险 + 0.5*中风险) 占比
            if (r.etot > 0) {
                double ratio = (r.etot - r.ehi - r.eme + 0.5 * r.eme) / (double) r.etot;
                ratio = clamp01(ratio);   // 极端坏数据时也把比例夹在 0..1
                insightSum += ratio * r.etot;
                insightW += r.etot;
                insightEtot += r.etot;
            }
            // 自控力：高风险步数占比越低分越高，按总步数加权
            if (r.steps > 0) {
                double s = 100.0 * (1.0 - r.hi / (double) Math.max(1, r.steps));
                controlSum += clampScore(s) * r.steps;
                controlW += r.steps;
                controlSteps += r.steps;
            }
            // 止损力：损失 / 参考损失，0 损失=100；按参考损失加权（ref=0 的局算不进加权）
            if (r.ref > 0) {
                double s = 100.0 * (1.0 - Math.min(1.0, r.cost / (double) r.ref));
                stopSum += clampScore(s) * r.ref;
                stopW += r.ref;
                refRuns++;
            }
            disposeDc += Math.max(0, r.dc);
            disposeDt += Math.max(0, r.dt);
        }

        // ---------------- 六个维度的分数与样本判定 ----------------
        int insightScore = insightW > 0 ? clampScore(100.0 * insightSum / insightW) : 0;
        boolean insightEnough = insightEtot >= INSIGHT_MIN_ETOT;

        int controlScore = controlW > 0 ? clampScore(controlSum / controlW) : 0;
        boolean controlEnough = controlSteps >= CONTROL_MIN_STEPS;

        int stoplossScore = stopW > 0 ? clampScore(stopSum / stopW) : 0;
        boolean stoplossEnough = refRuns >= STOPLOSS_MIN_REF_RUNS;

        int disposeScore = disposeDt > 0 ? clampScore(100.0 * disposeDc / disposeDt) : 0;
        boolean disposeEnough = disposeDt >= DISPOSE_MIN_DT;

        int breadthScore = breadthScore(c);
        int reviewScore = reviewScore(c);
        // 知识面 / 复盘力靠累计数据，始终算「样本足够」（契约 §2 第 5、6 条）

        Dim[] dims = new Dim[6];
        dims[0] = new Dim(DIM_IDS[0], DIM_NAMES[0], insightScore, insightEnough, commentFor(0, insightScore, insightEnough));
        dims[1] = new Dim(DIM_IDS[1], DIM_NAMES[1], controlScore, controlEnough, commentFor(1, controlScore, controlEnough));
        dims[2] = new Dim(DIM_IDS[2], DIM_NAMES[2], stoplossScore, stoplossEnough, commentFor(2, stoplossScore, stoplossEnough));
        dims[3] = new Dim(DIM_IDS[3], DIM_NAMES[3], disposeScore, disposeEnough, commentFor(3, disposeScore, disposeEnough));
        dims[4] = new Dim(DIM_IDS[4], DIM_NAMES[4], breadthScore, true, commentFor(4, breadthScore, true));
        dims[5] = new Dim(DIM_IDS[5], DIM_NAMES[5], reviewScore, true, commentFor(5, reviewScore, true));

        // ---------------- 综合分：只对 enough 的维度按权重归一 ----------------
        int weightSum = 0;
        int weighted = 0;
        for (int i = 0; i < dims.length; i++) {
            if (dims[i].enough) {
                weightSum += DIM_WEIGHTS[i];
                weighted += DIM_WEIGHTS[i] * dims[i].score;
            }
        }
        int overall = weightSum > 0 ? clampScore(weighted / (double) weightSum) : 0;

        // ---------------- 趋势：最近 5 局（旧 → 新） ----------------
        List<Integer> recentHigh = new ArrayList<>();
        List<Integer> recentLoss = new ArrayList<>();
        int start = Math.max(0, runs.size() - RECENT_LIMIT);
        for (int i = start; i < runs.size(); i++) {
            recentHigh.add(runs.get(i).hi);
            recentLoss.add(runs.get(i).cost);
        }

        // ---------------- 最低两维：summary 与 suggestions 共用 ----------------
        int[] lowest = lowestTwo(dims);
        String summary = summaryOf(dims, lowest);
        List<String> suggestions = suggestionsOf(c, dims, lowest, runCount);

        return new Report(overall, gradeOf(overall), typeLabelOf(dims), summary, dims,
                runCount, false, recentHigh, recentLoss, suggestions, updatedAt);
    }

    // ---------------- 各维度计算 ----------------

    /** 知识面：覆盖分类数（60 分）+ 通关内置剧本数（40 分） */
    private static int breadthScore(Context c) {
        int cats = AchievementStore.getSetSize(c, AchievementStore.K_COMPLETED_CATEGORIES);
        int builtin = AchievementStore.getSetSize(c, AchievementStore.K_COMPLETED_BUILTIN);
        double v = 60.0 * Math.min(1.0, cats / (double) CATEGORY_TOTAL)
                + 40.0 * Math.min(1.0, builtin / (double) BUILTIN_TOTAL);
        return clampScore(Math.min(100.0, Math.round(v)));
    }

    /** 复盘力：来源页 / 分享海报 / 成就解锁 / 连续游玩天数 四项加权 */
    private static int reviewScore(Context c) {
        int sources = AchievementStore.getInt(c, AchievementStore.K_SOURCES_TOUCH);
        int shares = AchievementStore.getInt(c, AchievementStore.K_SHARE_POSTER);
        int unlocked = AchievementEngine.unlockedCount(c);
        int streak = AchievementStore.getInt(c, AchievementStore.K_DAILY_STREAK);
        int achvTotal = AchievementEngine.totalCount(c);
        if (achvTotal <= 0) {
            achvTotal = ACHV_GOAL;   // 成就算不出来时按契约定值 28，绝不让除零
        }
        double v = 35.0 * Math.min(1.0, sources / (double) SOURCES_GOAL)
                + 25.0 * Math.min(1.0, shares / (double) SHARES_GOAL)
                + 25.0 * Math.min(1.0, unlocked / (double) achvTotal)
                + 15.0 * Math.min(1.0, streak / (double) STREAK_GOAL);
        return clampScore(Math.min(100.0, Math.round(v)));
    }

    // ---------------- 文案：维度点评 / 等级 / 类型 / 总结 / 建议 ----------------

    /** 每个维度的一句点评（按分数档位），样本不足时给提示 */
    private static String commentFor(int index, int score, boolean enough) {
        if (!enough) {
            return "样本还不够，多玩几局这项更准。";
        }
        switch (index) {
            case 0:
                return score >= 85 ? "开局非常警惕，诱饵很难骗到你。"
                        : score >= 65 ? "大多数开局能看出不对劲。"
                        : score >= 40 ? "开局偶尔会跟着对方节奏走。"
                        : "开局容易被小利带走，先把前 3 步当警报。";
            case 1:
                return score >= 85 ? "几乎不选高风险操作，自控很稳。"
                        : score >= 65 ? "偶尔冒险，但总体稳得住。"
                        : score >= 40 ? "容易在催促下做冒险决定。"
                        : "高风险选项点得太多，先挂断再想。";
            case 2:
                return score >= 85 ? "损失控制得很好，基本能及时收手。"
                        : score >= 65 ? "整体损失可控，偶尔小亏。"
                        : score >= 40 ? "有几次损失偏大，止损不够果断。"
                        : "损失接近参考案件，止损意识要再加强。";
            case 3:
                return score >= 85 ? "处置支线走得很对：报警、留证据、告诉家长。"
                        : score >= 65 ? "处置基本到位，个别支线还能更稳。"
                        : score >= 40 ? "处置支线选得一般，正确做法还不够熟。"
                        : "遇到事容易自己硬扛，记住报警和告诉家长。";
            case 4:
                return score >= 85 ? "骗局类型覆盖得很全，知识面扎实。"
                        : score >= 65 ? "已覆盖大部分骗局类型。"
                        : score >= 40 ? "还有几类骗局没接触过。"
                        : "书库才刚开始翻，先把六类骗局都走一遍。";
            case 5:
                return score >= 85 ? "复盘习惯很好：看来源、分享、连续打卡。"
                        : score >= 65 ? "复盘做得不错，来源和分享可以再多用。"
                        : score >= 40 ? "复盘投入一般，来源页值得多看看。"
                        : "很少回看来源或分享，复盘力还能涨很多。";
            default:
                return "";
        }
    }

    /** 等级：S≥85 / A≥70 / B≥55 / C<55 */
    private static String gradeOf(int overall) {
        if (overall >= 85) {
            return "S";
        }
        if (overall >= 70) {
            return "A";
        }
        if (overall >= 55) {
            return "B";
        }
        return "C";
    }

    /**
     * 类型标签：取最高维决定。
     * 最高是识破→洞察型；最高是复盘→学习型；否则依次判断 稳健/新芽/冲动，兜底成长型。
     */
    private static String typeLabelOf(Dim[] dims) {
        int top = topIndex(dims);
        if (top == 0) {
            return "洞察型";
        }
        if (top == 5) {
            return "学习型";
        }
        if (dims[1].score >= 60 && dims[2].score >= 60) {
            return "稳健型";
        }
        if (dims[4].score < 40) {
            return "新芽型";
        }
        if (dims[1].score < 50) {
            return "冲动型";
        }
        return "成长型";
    }

    /** 找分数最高的维度下标（平手取定义顺序靠前的） */
    private static int topIndex(Dim[] dims) {
        int top = 0;
        for (int i = 1; i < dims.length; i++) {
            if (dims[i].score > dims[top].score) {
                top = i;
            }
        }
        return top;
    }

    /**
     * 找分数最低的两个维度下标（升序；同分按定义顺序）。
     * summary 的「还有提升空间」和 suggestions 都基于这两个维度。
     */
    private static int[] lowestTwo(Dim[] dims) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < dims.length; i++) {
            idx.add(i);
        }
        Collections.sort(idx, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                int byScore = Integer.compare(dims[a].score, dims[b].score);
                return byScore != 0 ? byScore : Integer.compare(a, b);
            }
        });
        return new int[]{idx.get(0), idx.get(1)};
    }

    /** 总结：最高一维 + 最低两维。全维同分时给均衡文案。 */
    private static String summaryOf(Dim[] dims, int[] lowest) {
        int top = topIndex(dims);
        if (dims[top].score == dims[lowest[0]].score) {
            return "六项能力比较均衡，继续保持现在的警惕。";
        }
        return "你的「" + dims[top].name + "」最强；「" + dims[lowest[0]].name
                + "」和「" + dims[lowest[1]].name + "」还有提升空间。";
    }

    /**
     * 建议：最低两维各一条；最低两维都 ≥80（无明显短板）时给通用鼓励；
     * 知识面的建议会从书库里挑 1~2 本没玩过的剧本/分类来推荐。
     */
    private static List<String> suggestionsOf(Context c, Dim[] dims, int[] lowest, int runCount) {
        List<String> list = new ArrayList<>();
        if (dims[lowest[0]].score >= NO_WEAK_SCORE && dims[lowest[1]].score >= NO_WEAK_SCORE) {
            list.add("六维都比较稳：换个没玩过的分类试试，把没见过的话术也认全。");
            list.add("把这份报告讲给家人听：一起过一遍骗子的常见套路，比一个人练更有效。");
            return list;
        }
        list.add(suggestionFor(c, dims[lowest[0]].id));
        list.add(suggestionFor(c, dims[lowest[1]].id));
        // 防御：去重后不足 2 条时补一条通用建议（正常不会发生，保持契约的 2~3 条）
        if (list.size() < 2) {
            list.add("每局结束花一分钟看复盘：哪一步最险、正确做法是什么。");
        }
        return list;
    }

    /** 单个维度的建议文案 */
    private static String suggestionFor(Context c, String id) {
        switch (id) {
            case "dispose":
                return "复盘时重点看处置支线：报警、保存证据、告诉家长老师，别自己硬扛。";
            case "stoploss":
                return "下次遇到转账要求先停 10 秒，先去原平台/官方热线核实。";
            case "breadth":
                return breadthSuggestion(c);
            case "insight":
                return "开局先把「低价/高薪/限时」当警报，别急着做第一个决定。";
            case "control":
                return "少在对方催促下做决定，先挂断再想。";
            case "review":
                return "复盘后点开来源页对照原文，再分享一张海报给家人。";
            default:
                return "每局结束花一分钟看复盘：哪一步最险、正确做法是什么。";
        }
    }

    /**
     * 知识面建议：用 ScriptRepository 找「还没玩过的剧本」，优先推荐没覆盖的分类。
     * loadAll 读内置剧本走内存缓存，开销小；任何异常都退回通用文案。
     */
    private static String breadthSuggestion(Context c) {
        try {
            Map<String, String> catNames = new HashMap<>();
            for (Category cat : ScriptRepository.loadCategories(c)) {
                if (cat != null && cat.id != null) {
                    catNames.put(cat.id, cat.name == null ? cat.id : cat.name);
                }
            }
            Set<String> doneCats = AchievementStore.getSet(c, AchievementStore.K_COMPLETED_CATEGORIES);
            Set<String> doneScripts = AchievementStore.getSet(c, AchievementStore.K_COMPLETED_BUILTIN);
            List<String> picks = new ArrayList<>();
            for (Script s : ScriptRepository.loadAll(c)) {
                if (s == null || s.id == null || s.id.isEmpty()) {
                    continue;
                }
                boolean catDone = doneCats.contains(s.category);
                boolean scriptDone = doneScripts.contains(s.id);
                if (catDone && scriptDone) {
                    continue;   // 分类和这本都玩过，跳过
                }
                String catName = catNames.containsKey(s.category) ? catNames.get(s.category) : s.category;
                picks.add("「" + catName + "」分类的《" + s.title + "》");
                if (picks.size() >= 2) {
                    break;
                }
            }
            if (!picks.isEmpty()) {
                StringBuilder sb = new StringBuilder("去试试");
                sb.append(picks.get(0));
                if (picks.size() > 1) {
                    sb.append("；还有").append(picks.get(1));
                }
                sb.append("，把没走过的骗局类型补齐。");
                return sb.toString();
            }
        } catch (Exception e) {
            AppLog.e("ANALYSIS", "生成剧本推荐失败，用通用建议兜底", e);
        }
        return "去书库翻一本还没玩过的剧本，把没走过的骗局类型补齐。";
    }

    // ---------------- 空报告与数值工具 ----------------

    /** 一局都没玩时的安全报告：6 个维度齐全、分数 0、enough=false */
    private static Report emptyReport() {
        Dim[] dims = new Dim[6];
        for (int i = 0; i < dims.length; i++) {
            dims[i] = new Dim(DIM_IDS[i], DIM_NAMES[i], 0, false, "样本还不够，多玩几局这项更准。");
        }
        List<String> suggestions = new ArrayList<>();
        suggestions.add("先完成一局反诈剧本：首局结算后，这里就会生成长出第一份能力报告。");
        suggestions.add("玩的时候留意开局前 3 步——那是识破骗局最关键的窗口。");
        return new Report(0, "C", "新芽型", "还没有历史对局，先完成一局，报告就会长出来。",
                dims, 0, true, new ArrayList<Integer>(), new ArrayList<Integer>(),
                suggestions, 0L);
    }

    /** 四舍五入取整并夹到 0..100 */
    private static int clampScore(double v) {
        int n = (int) Math.round(v);
        return Math.max(0, Math.min(100, n));
    }

    /** 小数夹到 0..1 */
    private static double clamp01(double v) {
        return Math.max(0d, Math.min(1d, v));
    }
}
