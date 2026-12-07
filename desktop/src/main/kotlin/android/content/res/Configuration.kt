package android.content.res

/**
 * Desktop stand-in for the part of Android's Configuration the shared glass reads (Glass.kt: is the system in dark
 * mode). On the desktop "the system" is Windows; desktop.ui.theme.PrismDesktopTheme provides it.
 */
class Configuration(
    @JvmField var uiMode: Int = UI_MODE_NIGHT_NO,
    /** The window's height in dp (the phone's screen height): the shared pick sheets are sized from it. */
    @JvmField var screenHeightDp: Int = 800,
) {
    companion object {
        const val UI_MODE_NIGHT_MASK = 0x30
        const val UI_MODE_NIGHT_NO = 0x10
        const val UI_MODE_NIGHT_YES = 0x20
    }
}
