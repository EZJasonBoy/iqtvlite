package tv.iqtvlite.app

import android.content.Context

object SourceConfigWebPage {
    internal const val ASSET_PATH = "webui/index.html"
    internal const val PLACEHOLDER_HTML_LANG = "{{HTML_LANG}}"
    internal const val PLACEHOLDER_APP_NAME = "{{APP_NAME}}"
    internal const val PLACEHOLDER_INITIAL_LANG = "{{INITIAL_LANG}}"

    @Volatile
    private var cachedTemplate: String? = null

    fun html(context: Context): String {
        val appName = runCatching { context.getString(R.string.app_name) }.getOrElse { "IQTV Lite" }
        val initialLang = Prefs.getAppLanguage(context).code
        val template = loadTemplate(context)
        return renderTemplate(template, appName, initialLang)
    }

    private fun loadTemplate(context: Context): String {
        cachedTemplate?.let { return it }
        val loaded = context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        cachedTemplate = loaded
        return loaded
    }

    internal fun renderTemplate(template: String, appName: String, initialLang: String): String {
        val safeLang = if (initialLang == "en") "en" else "zh"
        val htmlLang = if (safeLang == "en") "en" else "zh-CN"
        return template
            .replace(PLACEHOLDER_HTML_LANG, htmlLang)
            .replace(PLACEHOLDER_APP_NAME, escapeHtml(appName))
            .replace(PLACEHOLDER_INITIAL_LANG, safeLang)
    }

    private fun escapeHtml(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
}
