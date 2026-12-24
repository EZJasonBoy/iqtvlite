package tv.iqtvlite.app

/**
 * 覆盖层切换期间的按键防穿透守卫（纯 Kotlin，可 JVM 单测）：
 *
 * 当某次 `ACTION_DOWN` 导致顶层覆盖层发生切换（例如从底部信息卡点击「源 X/Y」打开换源弹窗，
 * 或从快捷键/菜单打开音轨/字幕/搜索/最近观看/设置抽屉），随后松手产生的成对 `ACTION_UP`
 * 绝不能透传给刚挂载并获取初始焦点的新浮层，否则 Compose `Modifier.clickable` 会在本节点从未
 * 收到 `KeyDown` 的情况下直接响应孤立 `KeyUp`，导致弹窗（尤其选项少、首帧快的换源弹窗）
 * 刚弹出便立刻被点击关闭。
 */
internal object OverlayKeyGuard {

    /**
     * 判断本次 `ACTION_DOWN` 引发的覆盖层迁移是否应吞掉随后成对的 `ACTION_UP`。
     */
    fun shouldSwallowMatchingKeyUp(before: PlayerOverlay, after: PlayerOverlay): Boolean {
        if (before === after || before == after) return false
        if (before::class != after::class) return true
        if (before is PlayerOverlay.InfoCard && after is PlayerOverlay.InfoCard) {
            return before.focused != after.focused
        }
        if (before is PlayerOverlay.Settings && after is PlayerOverlay.Settings) {
            return before.page != after.page || before.picker != after.picker
        }
        return false
    }
}
