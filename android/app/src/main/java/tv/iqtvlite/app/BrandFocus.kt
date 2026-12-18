package tv.iqtvlite.app

import androidx.compose.ui.graphics.Color

/**
 * 焦点/选中语义 token（t41 用户最终确认）：
 * - 焦点态（遥控器光标所在行）= 灰白浅底 #FFFFFF14，不用蓝色；
 * - 选中态（当前播放台）= 文字品牌蓝 #7AA7FF（DrawerUiPolicy.playingNameColor）。
 * 即蓝色只表达"选中"，不再表达"焦点"。无硬边框（圆角 0dp，不启用 border/shadow）。
 *
 * 保留 BLUE/BG 常量兼容历史引用；所有"焦点底色"改用 FocusBgColor（灰白）。
 */
object BrandFocus {
    const val BLUE_LONG = 0xFF7AA7FF
    const val BLUE = BLUE_LONG.toInt()
    /** 浅蓝底 #7AA7FF22（保留兼容；焦点底色不再使用它）。 */
    const val BG = 0x227AA7FF.toInt()
    /** 灰白磨砂焦点底 #30FFFFFF（左右完全对称、清晰易读，纯高亮识别焦点，不加蓝色竖标）。 */
    const val FOCUS_BG = 0x30FFFFFF.toInt()
    /** 可选 3dp 侧蓝条（= BLUE）。 */
    const val BAR = BLUE

    val BlueColor: Color get() = Color(BLUE)
    val BgColor: Color get() = Color(BG)
    /** t41：焦点底色——灰白浅底（不是蓝色）。 */
    val FocusBgColor: Color get() = Color(FOCUS_BG)
    val BarColor: Color get() = Color(BAR)
}
