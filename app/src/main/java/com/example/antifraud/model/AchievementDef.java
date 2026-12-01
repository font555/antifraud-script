package com.example.antifraud.model;

/**
 * 一个成就的静态定义，对应 {@code assets/data/achievements.json} 里的一条记录。
 *
 * <p>这个类和 {@link Script} 一样是"数据口袋"：字段就是 JSON 的键，读取方向由
 * {@code engine.AchievementEngine} 负责（解析后缓存在内存里），UI 只读不改。</p>
 *
 * <p><b>为什么字段全是 public final：</b>成就是配置数据，定义来自 assets，运行期不会变。
 * 让所有字段只读，UI 拿到对象后就不可能误改（比如把 target 改小）导致解锁判断错乱；
 * 同时因为只有 9 个字段，写 getter/setter 反而让调用方代码更长，所以契约里
 * 允许"全部 public final + 构造器"这种最简形式。</p>
 *
 * <p><b>哪些字段给谁看：</b></p>
 * <ul>
 *   <li>{@link #id} / {@link #type} / {@link #target} —— 引擎判定用，UI 不参与判定；</li>
 *   <li>{@link #name} / {@link #desc} / {@link #group} / {@link #icon} / {@link #rarity}
 *       / {@link #hidden} —— 成就墙和弹窗展示用（隐藏成就在解锁前由 UI 显示 ???）。</li>
 * </ul>
 */
public class AchievementDef {

    /** 唯一 id，例如 first_play；也是解锁记录（unlocked / pending 集合）里的值 */
    public final String id;
    /** 成就名称，例如「初次翻书」 */
    public final String name;
    /** 解锁后展示的描述文案 */
    public final String desc;
    /** 分组名（入门 / 进度 / 安全 / 收集 / 溯源 / 创作 / 工具 / 习惯 / 隐藏），成就墙按它分节 */
    public final String group;
    /** 像素图标名（book / eye / crown ……），由 MedalView 画成小图标 */
    public final String icon;
    /** 稀有度：bronze / silver / gold / hidden，决定勋章配色 */
    public final String rarity;
    /** 是否隐藏成就：true 时未解锁前成就墙显示 ???，不剧透名字 */
    public final boolean hidden;
    /** 条件类型（plays_total / zero_loss_streak / run_zero_loss ……），判定逻辑在引擎里 */
    public final String type;
    /** 条件目标值：计数型是阈值，事件型固定 1（达到即解锁） */
    public final int target;

    /**
     * 造一条成就定义。只由引擎解析 JSON / 兜底表时调用，其它地方不要 new。
     *
     * @param id     唯一 id
     * @param name   名称
     * @param desc   描述
     * @param group  分组
     * @param icon   图标名
     * @param rarity 稀有度
     * @param hidden 是否隐藏成就
     * @param type   条件类型
     * @param target 目标值
     */
    public AchievementDef(String id, String name, String desc, String group, String icon,
                          String rarity, boolean hidden, String type, int target) {
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name;
        this.desc = desc == null ? "" : desc;
        this.group = group == null ? "" : group;
        this.icon = icon == null ? "" : icon;
        this.rarity = rarity == null ? "" : rarity;
        this.hidden = hidden;
        this.type = type == null ? "" : type;
        this.target = Math.max(1, target);   // 目标值至少 1，避免 target=0 时"一上来就解锁"
    }
}
