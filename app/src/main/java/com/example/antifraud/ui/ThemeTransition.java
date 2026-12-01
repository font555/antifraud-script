package com.example.antifraud.ui;

import android.graphics.Bitmap;
import android.os.SystemClock;

/**
 * 主题切换「圆形扩散过渡」的一次性状态仓库。
 *
 * <p><b>解决什么问题：</b>{@code Activity.recreate()} 切主题时，旧页面会在一帧内被新页面
 * 硬切掉，用户看到的是"卡顿一下 + 突变"。做法是：旧页面在 recreate <b>之前</b>把自己
 * 截成一张 Bitmap 存到这里；新页面创建后把这张旧截图盖在最上层，然后用"圆形擦除"慢慢
 * 擦掉（圆内露出新页面），得到「从按钮位置向四周扩散」的过渡。</p>
 *
 * <p><b>为什么用 static：</b>旧 Activity 销毁、新 Activity 创建是两次不同的对象生命周期，
 * 快照必须跨实例传递。这是进程内的短命状态（只活一次过渡，约半秒）。</p>
 *
 * <p><b>内存安全：</b>快照是整屏 ARGB_8888 Bitmap（1080×2400 约 10MB），所以：</p>
 * <ol>
 *   <li>{@link #put} 前会先 {@link #clear()} 掉上一次没消费的（防覆盖泄漏）；</li>
 *   <li>新页面用 {@link #takeSnapshot()} 取走后立刻清空引用；</li>
 *   <li>动画结束时由 {@link ThemeRevealView} 负责 {@code recycle()}；中途页面销毁也会回收；</li>
 *   <li>任何一步失败（OOM/没消费）都有 {@link #clear()} 兜底回收。</li>
 * </ol>
 *
 * <p><b>谁在用：</b>{@link MainActivity#toggleTheme(float, float)} 写入，
 * {@link MainActivity} 在 onCreate 里消费，{@link ThemeRevealView#show} 播放并回收。</p>
 */
public final class ThemeTransition {

    /** 待播放的旧主题快照；null = 没有待播放的过渡 */
    private static Bitmap snapshot;
    /** 圆形扩散的圆心 x（窗口坐标 = decor 坐标；和快照同一坐标系） */
    private static float centerX;
    /** 圆形扩散的圆心 y */
    private static float centerY;
    /** 是否有待消费的快照 */
    private static boolean pending;
    /** 快照写入时间（uptimeMillis）：超过 {@link #MAX_AGE_MS} 还没被消费就作废，防陈旧/泄漏 */
    private static long putAt;
    /** 快照最长存活时间：正常 recreate 是毫秒级，8 秒已经非常宽松 */
    private static final long MAX_AGE_MS = 8000L;

    /** 纯静态工具类，禁止实例化 */
    private ThemeTransition() {
    }

    /**
     * 保存一张待播放的旧主题快照 + 圆心。
     *
     * <p>会先清掉上一次没消费的快照：正常流程不会走到（动画结束就回收），
     * 但防御"用户连续触发 / recreate 失败"这类异常路径导致的内存泄漏。</p>
     *
     * @param bitmap      旧页面整屏截图（ARGB_8888）；传 null 等于取消过渡
     * @param cx          圆心 x（窗口坐标）
     * @param cy          圆心 y（窗口坐标）
     * @param startUptime 点击开始的 {@code SystemClock.uptimeMillis()}：
     *                    用来在扩散真正开始时打点「点击 → 扩散开始」总耗时
     */
    public static void put(Bitmap bitmap, float cx, float cy, long startUptime) {
        clear();   // 先回收上一次的（如果有）
        if (bitmap == null) {
            return;
        }
        snapshot = bitmap;
        centerX = cx;
        centerY = cy;
        pending = true;
        putAt = startUptime > 0L ? startUptime : SystemClock.uptimeMillis();
    }

    /** 是否有待播放的过渡（快照存在且没被回收） */
    public static boolean isPending() {
        if (!pending || snapshot == null || snapshot.isRecycled()) {
            return false;
        }
        // 超时没消费（例如 recreate 被系统取消、用户按 Home 后很久才回来）：作废并回收，
        // 否则既占着整屏 Bitmap 内存，下次 MainActivity 创建时还会播一段陈旧动画
        if (SystemClock.uptimeMillis() - putAt > MAX_AGE_MS) {
            clear();
            return false;
        }
        return true;
    }

    /** 圆心 x（窗口坐标）。没有过渡时返回 0，调用方会退化成屏幕中心 */
    public static float getCenterX() {
        return centerX;
    }

    /** 圆心 y（窗口坐标）。没有过渡时返回 0，调用方会退化成屏幕中心 */
    public static float getCenterY() {
        return centerY;
    }

    /**
     * 点击开始的 uptime（毫秒）。扩散动画开始时用它算「点击 → 扩散开始」的总耗时（打点用）。
     *
     * @return 点击时间戳；没有待播放过渡时返回 0
     */
    public static long getPutAt() {
        return putAt;
    }

    /**
     * 取走快照：调用后 {@link #isPending()} 变 false，但 Bitmap 本身<b>不回收</b>，
     * 由动画视图在播放结束（或页面销毁）时负责 recycle。
     *
     * @return 旧主题快照；没有待播放过渡时返回 null
     */
    public static Bitmap takeSnapshot() {
        if (!isPending()) {
            clear();
            return null;
        }
        Bitmap b = snapshot;
        snapshot = null;
        pending = false;
        return b;
    }

    /**
     * 清空并回收所有状态。用在：写入新快照前的防御、取快照失败、页面销毁兜底。
     */
    public static void clear() {
        if (snapshot != null) {
            if (!snapshot.isRecycled()) {
                snapshot.recycle();
            }
            snapshot = null;
        }
        pending = false;
        centerX = 0f;
        centerY = 0f;
        putAt = 0L;
    }
}
