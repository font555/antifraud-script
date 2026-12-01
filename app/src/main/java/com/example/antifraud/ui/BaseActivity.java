package com.example.antifraud.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;

import com.example.antifraud.R;
import com.example.antifraud.engine.AchievementEngine;
import com.example.antifraud.engine.AppLog;
import com.example.antifraud.engine.SettingsStore;

/**
 * 所有页面的基类：统一应用"字号倍数"和"主题模式"设置，并记录页面访问日志（方便复盘）。
 * 布局里的 sp 会跟着系统 fontScale 缩放，所以改这里就能全局生效。
 *
 * <p><b>谁在用：</b>项目里除 {@link PosterProvider}、{@link Tips}、{@link SharePoster}、
 * {@link Typefaces}、{@link Ui}、{@link TabHost} 这类非页面类之外，其余 Activity
 * （MainActivity、ChatActivity、ReviewActivity ……）全部继承本类。所以"字号设置"和
 * "深色模式"都只需要在这一个地方做，全 App 立刻统一生效，不用每个页面各写一遍。</p>
 *
 * <p><b>它做三件事：</b></p>
 * <ol>
 *   <li>把用户在"设置 → 字体与字号"里选的字号倍数，写进本页面自己的 Configuration.fontScale；</li>
 *   <li>把用户在"设置 → 主题"里选的浅色/深色，写进 Configuration.uiMode（跟随系统就不动），
 *       于是 {@code @color/xxx} 会自动挑 {@code values-night/} 下的深色值；</li>
 *   <li>在 onCreate 里初始化运行日志、刷系统栏配色，并记一条"打开了哪个页面"。</li>
 * </ol>
 *
 * <p><b>⚠ 必须知道的坑：sp 会被"二次放大"</b></p>
 *
 * <p>Android 里所有以 <b>sp</b> 为单位的字号，最终像素大小 =
 * 字号数值 × density × <b>fontScale</b>。本类改了 fontScale，
 * 就等于给全 App 的 sp 文字乘了一次倍数。</p>
 *
 * <p>因此代码里写 {@code setTextSize(15)}（单位 sp）时，<b>不要再自己乘一遍
 * SettingsStore.fontScale()</b>。如果写成
 * {@code setTextSize(15 * fontScale)}，在"超大"档（2.1）下字体实际会被放大
 * 2.1 × 2.1 ≈ 4.4 倍，文字立刻撑破布局、按钮被挤出屏幕——这就是所谓
 * "setTextSize(sp) 二次放大"的坑。正确写法永远是只写基准 sp 值，
 * 让本类的 fontScale 去做唯一的一次放大。</p>
 *
 * <p>反过来说，用 <b>dp</b> 写死的"装文字的容器"（按钮高度、chip 高度、头像、
 * 气泡内边距）不会跟着 fontScale 变，字号一大就会被裁字。这类尺寸要用
 * {@link com.example.antifraud.engine.SettingsStore#scaleBox(Context, int)}
 * 主动放大（内部封顶 1.9 倍），两者分工是：</p>
 * <ul>
 *   <li><b>文字</b>：写 sp，交给 fontScale 自动放大（只放大一次）；</li>
 *   <li><b>容器</b>：写 dp，用 scaleBox 手动放大（封顶 1.9 倍）。</li>
 * </ul>
 */
public class BaseActivity extends Activity {

    /**
     * 在页面"创建之前"替换它使用的 Context，把自定义字号倍数注入 Configuration。
     *
     * <p>为什么要在这里改、而不是 onCreate 里改：Activity 解析布局、取资源、
     * 创建 View 全都在 onCreate 之前就用上了 Context 的 Configuration。
     * 只有 attachBaseContext 这个时机能保证"从第一帧起"就按新字号渲染，
     * 放在 onCreate 里改会先闪一下小字，再变大，观感很差。</p>
     *
     * @param base 系统给的原始 Context（里面的 fontScale 是系统设置里的字体大小，通常 1.0）
     */
    @Override
    protected void attachBaseContext(Context base) {
        // 1) 先复制一份系统当前配置，避免直接改系统对象（那样会污染全局，影响别的页面）
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        // 2) 把字号倍数换成用户在"设置"里挑的档位：标准 1.0 / 大 1.3 / 特大 1.7 / 超大 2.1
        cfg.fontScale = SettingsStore.fontScale(base);
        // 3) 主题模式：浅色/深色强制改 uiMode；「跟随系统」什么都不做，交给系统决定。
        //    改 uiMode 后，@color/xxx 会自动去 values-night/ 取深色值（主题 style 也一样）。
        SettingsStore.applyThemeMode(base, cfg);
        // 4) 用这份改过的配置「生出一个新的 Context」，再交给 Activity 使用。
        //    之后本页面所有 sp 文字都会自动乘上这个 fontScale，颜色也会按主题解析
        super.attachBaseContext(base.createConfigurationContext(cfg));
    }

    /**
     * 页面创建时统一做三件事：刷系统栏配色、初始化日志、记录一次页面访问。
     * 子类覆写时必须先调 super.onCreate，否则日志和对齐逻辑都会失效。
     *
     * @param savedInstanceState 系统恢复用的状态包，本类不使用，原样交给父类
     */
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 初始化日志文件（放在应用私有目录，不联网、不上传），幂等，重复调用无副作用
        AppLog.init(getApplicationContext());
        // 成就引擎预热（幂等，只解析一次成就定义并缓存；读取失败走内置兜底，不抛异常）
        AchievementEngine.init(getApplicationContext());
        // 系统栏：状态栏/导航栏的底色与图标明暗跟着当前主题走（浅色保持原样）。
        // 用 try/catch 兜底：系统栏只是装饰，绝不能因为它让整个页面起不来。
        try {
            applySystemBars();
        } catch (RuntimeException e) {
            AppLog.i("UI", "系统栏主题适配失败（已忽略）：" + e);
        }
        // 记一条「打开 某页面」：出问题时按时间顺序能还原用户走到了哪一步
        AppLog.i("UI", "打开 " + getClass().getSimpleName());
    }

    /**
     * 按当前主题刷新系统状态栏 / 导航栏：底色 + 图标明暗。
     *
     * <p><b>为什么要分版本写：</b></p>
     * <ul>
     *   <li>Android 11（API 30）起推荐用 {@code WindowInsetsController} 控制图标明暗，
     *       原来的 {@code SYSTEM_UI_FLAG_LIGHT_STATUS_BAR} 已经废弃；</li>
     *   <li>Android 15（API 35）起强制"边到边"，{@code setStatusBarColor / setNavigationBarColor}
     *       变成空操作（状态栏/导航栏透明，露出页面自己的底色）。所以 35+ 只调图标明暗，
     *       不去设那两条已经无效的底色，避免误导后来维护的人。</li>
     * </ul>
     *
     * <p><b>深浅两套规则（浅色与改造前保持一致）：</b>
     * 浅色 = 深色状态栏图标（沿用原 windowLightStatusBar=true）+ 浅色导航栏图标；
     * 深色 = 状态栏/导航栏都用浅色图标，压在暖炭木底色上才看得清。</p>
     */
    private void applySystemBars() {
        Window window = getWindow();
        if (window == null) {
            return;
        }
        // 关键：onCreate 里还没 setContentView 时 DecorView 尚未创建，
        // API 30+ 直接调 window.getInsetsController() 会 NPE（2026-11-28 用户真机实测闪退）。
        // 先 getDecorView() 强制把 DecorView 建出来，后面的调用才安全。
        View decor = window.getDecorView();
        if (decor == null) {
            return;
        }
        boolean night = SettingsStore.isNight(this);
        if (Build.VERSION.SDK_INT >= 30) {
            // Android 11+：统一用 InsetsController 调图标明暗
            android.view.WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                // 深色主题：两个标志都清掉（图标变浅色）；浅色主题：只把「状态栏深色图标」打开
                int appearance = night ? 0
                        : android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(appearance, mask);
            }
        } else {
            // Android 7.0 ~ 10：用老的 systemUiVisibility 标志位
            int flags = decor.getSystemUiVisibility();
            if (night) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            // 导航栏在浅色下原本就是黑色底 + 浅色图标，两种主题都保持浅色图标，视觉不跳
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility(flags);
        }
        if (Build.VERSION.SDK_INT < 35) {
            // Android 15 以下这两句才有效；浅色下取到的值和原主题里的 border_dark 完全一致
            window.setStatusBarColor(getColor(R.color.statusbar));
            window.setNavigationBarColor(getColor(R.color.navbar));
        }
    }
}
