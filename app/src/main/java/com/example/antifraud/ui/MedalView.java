package com.example.antifraud.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import com.example.antifraud.R;
import com.example.antifraud.model.AchievementDef;

/**
 * 像素勋章：纯 Canvas 手绘的「硬币式」勋章，零图片、零第三方依赖。
 *
 * <p><b>外观：</b>0 圆角 + 像素阶梯圆（不是抗锯齿圆），由外到内四层：
 * 硬投影（千禧实色硬投影的像素版）→ 稀有度深色外圈 → 稀有度面色 → bevel 高光/暗边；
 * 中心再用 9×9 像素格画该成就的图标（书本/眼睛/盾牌/王冠/月亮……共 27 种）。</p>
 *
 * <p><b>状态：</b></p>
 * <ul>
 *   <li><b>已解锁</b>：按稀有度上色——bronze 铜 / silver 银 / gold 金 / hidden 紫；</li>
 *   <li><b>未解锁</b>：灰色剪影（{@code medal_lock_bg} 面 + {@code medal_locked} 图标），
 *       深色模式用更低的对比灰，让"还没拿到"一眼可辨，但不至于看不见。</li>
 * </ul>
 *
 * <p><b>颜色从哪来：</b>全部走 {@code res/values(-night)/colors.xml} 的
 * {@code medal_*} token（浅色羊皮纸 / 千禧深色两套），本类<b>不写死</b>任何 ARGB；
 * 内部的高光/暗边不另设 token，用 {@link #blend}/{@link #shade} 按面色的明度现算，
 * 所以以后改稀有度色也自动有 bevel，不会出现"亮色没高光"的断层。</p>
 *
 * <p><b>谁在用：</b>{@link AchievementActivity}（成就墙 3 列网格）、
 * {@link MineTabView}（我的页入口卡片的预览勋章）、
 * {@link AchievementUnlockPresenter}（解锁弹窗）。三处都调 {@link #setAchievement}。</p>
 *
 * <p><b>尺寸：</b>父容器给定尺寸（正方形观感最好）。没给时默认 56dp。
 * 坐标系约定：u = 短边 / 15，是一格「像素」；硬币直径 13u + 投影，四周各留 1u。</p>
 */
public class MedalView extends View {

    /** 像素图标是 9×9 的格子（和 ThemeToggleView / AvatarView 的像素单位思路一致） */
    private static final int GRID = 9;
    /** 画布按 15 个像素格设计：硬币 13 格 + 投影/留白 2 格 */
    private static final float UNITS = 15f;
    /** 没给尺寸时的默认边长（dp） */
    private static final int DEFAULT_DP = 56;
    /** 硬币外圈半径（单位 = 像素格）：6.4 格 → 13×13 的像素阶梯圆 */
    private static final float RING_R = 6.4f;
    /** 面色半径（单位 = 像素格）：比外圈小 1 格多一点，留出深色描边 */
    private static final float FACE_R = 5.2f;

    // ---------------- 27 个图标像素表（9×9，'#' = 亮格） ----------------
    // 键 = achievements.json 的 icon 字段；契约 §1 表里出现的 icon 全部覆盖。
    // 画法都用最朴素的像素块，放大到 2.1 倍字号也不会糊（paint 全程关抗锯齿）。

    /** 初次翻书：摊开的书（两页 + 中缝） */
    private static final String[] ICON_BOOK = {
            ".........",
            ".##...##.",
            "#..#.#..#",
            "#...#...#",
            "#...#...#",
            "#...#...#",
            "#...#...#",
            "#..#.#..#",
            ".##...##."
    };
    /** 入门六局：一摞书（横向书脊堆叠） */
    private static final String[] ICON_BOOKS = {
            ".........",
            ".#######.",
            ".#.....#.",
            ".#######.",
            ".#.....#.",
            ".#######.",
            ".#.....#.",
            ".#######.",
            "........."
    };
    /** 书虫 / 通关书库：双层书架（竖着的书 + 横搁板） */
    private static final String[] ICON_SHELF = {
            ".........",
            ".#.#.#.#.",
            ".#.#.#.#.",
            "#########",
            ".........",
            ".#.#.#.#.",
            ".#.#.#.#.",
            "#########",
            "........."
    };
    /** 六类通读：2×3 六个方块（六类骗局） */
    private static final String[] ICON_SIX = {
            ".........",
            ".........",
            ".##.##.##",
            ".##.##.##",
            ".........",
            ".##.##.##",
            ".##.##.##",
            ".........",
            "........."
    };
    /** 火眼金睛：一只眼睛 + 竖瞳 */
    private static final String[] ICON_EYE = {
            ".........",
            "..#####..",
            ".#.....#.",
            "#..###..#",
            "#..###..#",
            "#..###..#",
            ".#.....#.",
            "..#####..",
            "........."
    };
    /** 全身而退：盾牌 + 中线 */
    private static final String[] ICON_SHIELD = {
            ".........",
            ".#######.",
            ".#######.",
            ".#######.",
            ".#######.",
            "..#####..",
            "..#####..",
            "...###...",
            "....#...."
    };
    /** 三连零损：火苗 */
    private static final String[] ICON_FLAME = {
            ".........",
            "....#....",
            "...##....",
            "..###....",
            "..####...",
            ".######..",
            ".#######.",
            "..#####..",
            "...###..."
    };
    /** 止损达人：竖起的手掌（及时喊停） */
    private static final String[] ICON_HAND = {
            ".........",
            "...#.#.#.",
            "...#.#.#.",
            "...#.#.#.",
            ".#######.",
            ".#.....#.",
            ".#.....#.",
            "..#####..",
            "........."
    };
    /** 又是我 / 老熟人：循环箭头（同一个剧本再来一遍） */
    private static final String[] ICON_REPEAT = {
            ".........",
            "..#####.#",
            ".#....###",
            "#......#.",
            "#........",
            "#........",
            "#......#.",
            ".#.....#.",
            "..#####.."
    };
    /** 结局收藏家：一张扑克牌（带方块花色） */
    private static final String[] ICON_CARDS = {
            ".........",
            "..#####..",
            ".#.....#.",
            ".#..#..#.",
            ".#.###.#.",
            ".#..#..#.",
            ".#.....#.",
            "..#####..",
            "........."
    };
    /** 全结局收藏：王冠 */
    private static final String[] ICON_CROWN = {
            ".........",
            ".........",
            "#...#...#",
            "##..#..##",
            "###.#.###",
            "#########",
            "#.#.#.#.#",
            "#########",
            "........."
    };
    /** 追根溯源：放大镜（圆镜 + 斜手柄） */
    private static final String[] ICON_MAGNIFIER = {
            ".........",
            ".#####...",
            "#.....#..",
            "#.....#..",
            "#.....#..",
            ".#####...",
            ".....##..",
            "......##.",
            ".......#."
    };
    /** 案例精读：书 + 放大镜 */
    private static final String[] ICON_BOOK_MAG = {
            ".........",
            ".######..",
            ".#....#..",
            ".#.##.#..",
            ".#....#..",
            ".######..",
            "......##.",
            ".......#.",
            "........."
    };
    /** 小小编剧：羽毛笔 */
    private static final String[] ICON_QUILL = {
            ".........",
            "......##.",
            ".....##..",
            "....###..",
            "...###...",
            "..###....",
            ".###.....",
            "#.#......",
            "........."
    };
    /** 分享有礼：从托盘里向上分享的箭头 */
    private static final String[] ICON_SHARE = {
            ".........",
            "....#....",
            "...###...",
            "..#.#.#..",
            "....#....",
            ".#######.",
            ".#.....#.",
            ".#.....#.",
            ".#######."
    };
    /** 工坊达人：斜放的锤子 */
    private static final String[] ICON_WORKSHOP = {
            ".........",
            "....####.",
            "....####.",
            ".....##..",
            "....##...",
            "...##....",
            "..##.....",
            ".##......",
            "........."
    };
    /** 搬运工：打包好的纸箱（封箱胶带） */
    private static final String[] ICON_BOX = {
            ".........",
            "..#####..",
            ".#..#..#.",
            "#########",
            ".#..#..#.",
            ".#..#..#.",
            ".#..#..#.",
            ".#######.",
            "........."
    };
    /** 护眼模式：月牙（夜间模式） */
    private static final String[] ICON_MOON = {
            ".........",
            "...####..",
            "..###....",
            ".###.....",
            ".###.....",
            ".###.....",
            "..###....",
            "...####..",
            "........."
    };
    /** 大字阅读：字母 A（字号） */
    private static final String[] ICON_FONT = {
            ".........",
            "....#....",
            "...###...",
            "...#.#...",
            "..#...#..",
            "..#####..",
            ".#.....#.",
            ".#.....#.",
            "........."
    };
    /** 新手毕业：旗子 */
    private static final String[] ICON_FLAG = {
            ".........",
            ".#.......",
            ".#.#####.",
            ".#.#####.",
            ".#.......",
            ".#.......",
            ".#.......",
            ".#.......",
            "........."
    };
    /** 设置探索者：齿轮（四个齿 + 中心孔） */
    private static final String[] ICON_GEAR = {
            ".........",
            "...#.#...",
            "..#####..",
            "#########",
            "###...###",
            "#########",
            "..#####..",
            "...#.#...",
            "........."
    };
    /** 每日反诈：日历（挂环 + 日期格） */
    private static final String[] ICON_CALENDAR = {
            ".........",
            ".#.....#.",
            ".#######.",
            ".#.....#.",
            ".#.#.#.#.",
            ".#.....#.",
            ".#.#.#.#.",
            ".#######.",
            "........."
    };
    /** 周末也不忘：太阳 */
    private static final String[] ICON_WEEKEND = {
            "....#....",
            ".#..#..#.",
            "...###...",
            "##.###.##",
            "...###...",
            ".#..#..#.",
            "....#....",
            ".........",
            "........."
    };
    /** 头铁：牛角 + 牛脸 */
    private static final String[] ICON_HORN = {
            ".........",
            "#.......#",
            "##.....##",
            ".##...##.",
            "..#####..",
            "..#.#.#..",
            "..#####..",
            "...###...",
            "........."
    };
    /** 反向教材：骷髅 */
    private static final String[] ICON_SKULL = {
            ".........",
            "..#####..",
            ".#######.",
            ".##.#.##.",
            ".#######.",
            "..##.##..",
            "..#####..",
            "..#.#.#..",
            "........."
    };
    /** 老熟人：面具（两个眼洞 + 嘴） */
    private static final String[] ICON_MASK = {
            ".........",
            ".#######.",
            "#########",
            "##..#..##",
            "#########",
            "###...###",
            "#########",
            ".#######.",
            "........."
    };
    /** 零损五连：两个扣在一起的链环 */
    private static final String[] ICON_CHAIN = {
            ".........",
            "..#####..",
            "..#...#..",
            "..#...#..",
            "..#####..",
            "..#####..",
            "..#...#..",
            "..#...#..",
            "..#####.."
    };

    private final Paint paint = new Paint();   // 像素风：不抗锯齿，硬边

    // 稀有度面色 + 未解锁灰（全部从资源取，浅色/千禧深色各一套）
    private int cBronze;
    private int cSilver;
    private int cGold;
    private int cHidden;
    private int cLocked;
    private int cLockBg;
    /** 图标墨色：已解锁时压在金属面上用深墨（两套主题都是近黑，对比足够） */
    private int cInk;

    /** 当前图标 key（契约 §1 的 icon 字段，未知值回退成 book） */
    private String icon = "book";
    /** 当前稀有度 key：bronze / silver / gold / hidden */
    private String rarity = "bronze";
    /** 是否已解锁（决定彩色 or 灰色剪影） */
    private boolean unlocked;
    /** 无障碍描述里用的成就名（可为空） */
    private String achievementName = "";

    /** 代码里 new 出来的构造器（成就墙 / 我的页 / 弹窗都用它） */
    public MedalView(Context c) {
        super(c);
        init(c);
    }

    /** XML 里声明的构造器（本项目目前用代码 new，保留完整构造更稳） */
    public MedalView(Context c, AttributeSet a) {
        super(c, a);
        init(c);
    }

    /** XML 带默认 style 的构造器 */
    public MedalView(Context c, AttributeSet a, int defStyleAttr) {
        super(c, a, defStyleAttr);
        init(c);
    }

    /**
     * 统一初始化：取主题色 + 关抗锯齿 + 给一个默认的无障碍可达性。
     *
     * @param c 控件 Context（已带当前主题的 Configuration）
     */
    private void init(Context c) {
        paint.setAntiAlias(false);      // 像素块边缘必须硬
        paint.setStyle(Paint.Style.FILL);   // 全部实心方形
        cBronze = c.getColor(R.color.medal_bronze);
        cSilver = c.getColor(R.color.medal_silver);
        cGold = c.getColor(R.color.medal_gold);
        cHidden = c.getColor(R.color.medal_hidden);
        cLocked = c.getColor(R.color.medal_locked);
        cLockBg = c.getColor(R.color.medal_lock_bg);
        cInk = c.getColor(R.color.border_dark);   // 深墨描边色，压在金属面上当图标
        updateContentDescription();
    }

    /**
     * 给勋章设置成就与解锁状态：成就墙 / 我的页预览 / 解锁弹窗都调这一个。
     *
     * @param def      成就定义（可为 null，此时画成默认「书本 + 铜牌 + 未解锁」）
     * @param unlocked 是否已解锁
     */
    public void setAchievement(AchievementDef def, boolean unlocked) {
        if (def == null) {
            this.icon = "book";
            this.rarity = "bronze";
            this.achievementName = "";
        } else {
            this.icon = def.icon == null ? "book" : def.icon;
            this.rarity = def.rarity == null ? "bronze" : def.rarity;
            this.achievementName = def.name == null ? "" : def.name;
        }
        this.unlocked = unlocked;
        updateContentDescription();
        invalidate();   // 状态变了必须重画
    }

    /** 无障碍文案：读屏用户也能知道这枚勋章叫什么、解没解锁 */
    private void updateContentDescription() {
        String state = unlocked ? "已解锁" : "未解锁";
        String name = achievementName.isEmpty() ? "成就" : achievementName;
        setContentDescription(state + "：" + name + "（" + rarityLabel(rarity) + "）");
    }

    /**
     * 稀有度 → 面色（静态版）：成就墙的稀有度图例、以后别的页面要用同色呼应时走这里。
     *
     * @param c      任意 Context
     * @param rarity 稀有度 key
     * @return 该稀有度对应的金属色资源值
     */
    public static int rarityColor(Context c, String rarity) {
        if ("silver".equals(rarity)) {
            return c.getColor(R.color.medal_silver);
        }
        if ("gold".equals(rarity)) {
            return c.getColor(R.color.medal_gold);
        }
        if ("hidden".equals(rarity)) {
            return c.getColor(R.color.medal_hidden);
        }
        return c.getColor(R.color.medal_bronze);
    }

    /**
     * 稀有度中文名（成就墙 / 弹窗共用，避免两处各写一遍）。
     *
     * @param rarity 稀有度 key
     * @return 中文标签；未知值原样返回
     */
    public static String rarityLabel(String rarity) {
        if ("silver".equals(rarity)) {
            return "白银";
        }
        if ("gold".equals(rarity)) {
            return "黄金";
        }
        if ("hidden".equals(rarity)) {
            return "隐藏";
        }
        if ("bronze".equals(rarity)) {
            return "青铜";
        }
        return rarity == null ? "" : rarity;
    }

    /**
     * 没给尺寸时兜底：默认 56dp 正方形。父容器给了尺寸就按父容器的来（成就墙网格就是定死尺寸）。
     */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int def = Ui.dp(getContext(), DEFAULT_DP);
        setMeasuredDimension(resolveSize(def, widthMeasureSpec), resolveSize(def, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;   // 还没量出尺寸，别画（防止除以 0 / 画到画布外）
        }
        float u = Math.min(w, h) / UNITS;    // 一个像素格的边长
        float cx = w / 2f;                   // 硬币水平中心
        float cy = h / 2f - u * 0.55f;       // 垂直中心略上移，给底部硬投影留位置

        // 面色 / 外圈色：未解锁统一灰色剪影，已解锁按稀有度
        int face;
        int border;
        int iconColor;
        if (unlocked) {
            face = rarityColor(rarity);
            border = shade(face, 0.50f);     // 外圈比面色深一半，像硬币边缘
            iconColor = cInk;
        } else {
            face = cLockBg;
            border = cLocked;
            iconColor = cLocked;             // 图标与剪影同色：低对比、但不至于看不见
        }

        // 1) 硬投影：整枚往下错 1u，颜色再压暗一档（像素版 box-shadow: 0 1px 0）
        drawCoin(canvas, cx, cy + u, u * RING_R, u, shade(border, 0.62f));
        // 2) 硬币本体：外圈 + 面色 + bevel
        drawCoin(canvas, cx, cy, u * RING_R, u, border);
        drawCoin(canvas, cx, cy, u * FACE_R, u, face);
        drawBevel(canvas, cx, cy, u, face);
        // 3) 中心图标
        drawIcon(canvas, cx, cy, u, iconColor);
    }

    /**
     * 用「逐行矩形」拼一个像素阶梯圆（而不是 canvas.drawCircle 的平滑圆，
     * 那样在像素风里会显得脏）。半径按行 dy 用勾股定理算半宽，四舍五入成整数格。
     *
     * @param cx    圆心 x
     * @param cy    圆心 y
     * @param rpx   半径（px）
     * @param u     一格像素的边长
     * @param color 填充色
     */
    private void drawCoin(Canvas canvas, float cx, float cy, float rpx, float u, int color) {
        float r = rpx / u;                         // 半径换算成「格」
        int ri = (int) Math.ceil(r);
        float px = cx - u / 2f;                    // 中心格的左上角 x（奇数宽度对称）
        float py = cy - u / 2f;
        paint.setColor(color);
        for (int dy = -ri; dy <= ri; dy++) {
            double v = (double) r * r - (double) dy * dy;
            if (v < 0) {
                continue;
            }
            int half = (int) Math.round(Math.sqrt(v));
            if (half < 0) {
                continue;
            }
            float y = py + dy * u;
            canvas.drawRect(px - half * u, y, px + (half + 1) * u, y + u, paint);
        }
    }

    /**
     * 在圆形面上加一圈 bevel：上/左弧线 1 格高光、下/右弧线 1 格暗边。
     * 高光色 = 面色向白混 42%，暗边色 = 面色压暗 28%，保证任何稀有度色都有立体感。
     *
     * @param cx   圆心 x
     * @param cy   圆心 y
     * @param u    一格像素边长
     * @param face 面色
     */
    private void drawBevel(Canvas canvas, float cx, float cy, float u, int face) {
        int hi = blend(face, 0xFFFFFFFF, 0.42f);
        int lo = shade(face, 0.72f);
        float r = FACE_R;                      // 与面色圆半径一致，边缘像素才落在面上
        float px = cx - u / 2f;
        float py = cy - u / 2f;
        int ri = (int) Math.ceil(r);
        for (int dy = -ri; dy <= ri; dy++) {
            double v = (double) r * r - (double) dy * dy;
            if (v < 0) {
                continue;
            }
            int half = (int) Math.round(Math.sqrt(v));
            if (half <= 0) {
                continue;                       // 最上一行只有 1 格，留给下面的整行高光
            }
            float y = py + dy * u;
            paint.setColor(dy <= 0 ? hi : lo);
            if (dy <= 0) {
                // 上半圈：只有最顶上那一行整行提亮（顶盖高光），其余行只描最左 1 格
                if (dy <= -5) {
                    canvas.drawRect(px - half * u, y, px + (half + 1) * u, y + u, paint);
                } else {
                    canvas.drawRect(px - half * u, y, px - (half - 1) * u, y + u, paint);
                }
            } else {
                // 下半圈：最右一列压暗
                canvas.drawRect(px + half * u, y, px + (half + 1) * u, y + u, paint);
            }
        }
    }

    /**
     * 画中心的 9×9 像素图标。
     *
     * @param cx        圆心 x
     * @param cy        圆心 y
     * @param u         勋章一格像素边长
     * @param iconColor 图标色（已解锁 = 深墨，未解锁 = 灰色）
     */
    private void drawIcon(Canvas canvas, float cx, float cy, float u, int iconColor) {
        String[] pat = pattern(icon);
        if (pat == null || pat.length < GRID) {
            return;
        }
        // 图标格边长取整，保证像素块落在整像素上（不取整会出现半像素缝）
        float iu = Math.max(1f, Math.round(u * 0.70f));
        float left = cx - iu * GRID / 2f;
        float top = cy - iu * GRID / 2f;
        paint.setColor(iconColor);
        for (int y = 0; y < GRID; y++) {
            String row = pat[y];
            if (row == null) {
                continue;
            }
            int n = Math.min(GRID, row.length());
            for (int x = 0; x < n; x++) {
                if (row.charAt(x) == '#') {
                    canvas.drawRect(left + x * iu, top + y * iu,
                            left + (x + 1) * iu, top + (y + 1) * iu, paint);
                }
            }
        }
    }

    /**
     * icon 字符串 → 9×9 像素表。未知 icon 一律回退成书本，保证任何数据问题都不会画空白。
     *
     * @param key achievements.json 的 icon 字段
     * @return 9 行像素表
     */
    private static String[] pattern(String key) {
        if (key == null) {
            return ICON_BOOK;
        }
        switch (key) {
            case "books":
                return ICON_BOOKS;
            case "shelf":
                return ICON_SHELF;
            case "six":
                return ICON_SIX;
            case "eye":
                return ICON_EYE;
            case "shield":
                return ICON_SHIELD;
            case "flame":
                return ICON_FLAME;
            case "hand":
                return ICON_HAND;
            case "repeat":
                return ICON_REPEAT;
            case "cards":
                return ICON_CARDS;
            case "crown":
                return ICON_CROWN;
            case "magnifier":
                return ICON_MAGNIFIER;
            case "book_mag":
                return ICON_BOOK_MAG;
            case "quill":
                return ICON_QUILL;
            case "share":
                return ICON_SHARE;
            case "workshop":
                return ICON_WORKSHOP;
            case "box":
                return ICON_BOX;
            case "moon":
                return ICON_MOON;
            case "font":
                return ICON_FONT;
            case "flag":
                return ICON_FLAG;
            case "gear":
                return ICON_GEAR;
            case "calendar":
                return ICON_CALENDAR;
            case "weekend":
                return ICON_WEEKEND;
            case "horn":
                return ICON_HORN;
            case "skull":
                return ICON_SKULL;
            case "mask":
                return ICON_MASK;
            case "chain":
                return ICON_CHAIN;
            case "book":
            default:
                return ICON_BOOK;
        }
    }

    /**
     * 稀有度 → 面色。
     *
     * @param r bronze / silver / gold / hidden
     * @return 对应的金属色
     */
    private int rarityColor(String r) {
        if ("silver".equals(r)) {
            return cSilver;
        }
        if ("gold".equals(r)) {
            return cGold;
        }
        if ("hidden".equals(r)) {
            return cHidden;
        }
        return cBronze;   // bronze + 未知值兜底
    }

    /**
     * 颜色混合（通道线性插值，alpha 固定 255）。
     *
     * @param from 起始色
     * @param to   目标色
     * @param t    0 = 全 from，1 = 全 to
     * @return 混合后的不透明颜色
     */
    private static int blend(int from, int to, float t) {
        float k = Math.max(0f, Math.min(1f, t));
        int r = Math.round(((from >> 16) & 0xFF) * (1 - k) + ((to >> 16) & 0xFF) * k);
        int g = Math.round(((from >> 8) & 0xFF) * (1 - k) + ((to >> 8) & 0xFF) * k);
        int b = Math.round((from & 0xFF) * (1 - k) + (to & 0xFF) * k);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /**
     * 整体压暗（乘一个系数），用于外圈 / 暗边 / 硬投影。
     *
     * @param color 原色
     * @param f     亮度系数（0.5 = 压暗一半）
     * @return 压暗后的不透明颜色
     */
    private static int shade(int color, float f) {
        int r = Math.round(((color >> 16) & 0xFF) * f);
        int g = Math.round(((color >> 8) & 0xFF) * f);
        int b = Math.round((color & 0xFF) * f);
        return 0xFF000000 | (Math.min(255, r) << 16) | (Math.min(255, g) << 8) | Math.min(255, b);
    }
}
