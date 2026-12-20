package io.github.wxmyyds.coldfront.data

/** Persisted language codes and their names as shown in the language picker. */
enum class AppLanguage(val code: String, val autonym: String?) {
    SYSTEM("system", null),
    SIMPLIFIED_CHINESE("zh", "简体中文"),
    TRADITIONAL_CHINESE("zh-Hant", "繁體中文"),
    ENGLISH("en", "English"),
    ;

    companion object {
        internal fun fromStoredCode(code: String?): AppLanguage = entries.firstOrNull { it.code == code } ?: SYSTEM
    }
}
