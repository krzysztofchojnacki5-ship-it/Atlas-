package pl.atlas.app

/** Redacts common credential formats before any task text is persisted locally. */
object AtlasPrivacy {
    private val providerKey = Regex("(?i)\\b(?:sk-or-v1-|sk-)[A-Za-z0-9_-]{20,}\\b")
    private val bearer = Regex("(?i)(Bearer\\s+)[A-Za-z0-9._~+/-]+=*")
    private val labeledSecret = Regex("(?i)(api[_ -]?key|access[_ -]?token|refresh[_ -]?token|password|hasło|klucz)\\s*[:=]\\s*([^\\s,;]+)")
    private val privateKey = Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----")

    fun redact(value: String): String = value
        .replace(privateKey, "[PRIVATE KEY REDACTED]")
        .replace(providerKey, "[API KEY REDACTED]")
        .replace(bearer) { "${it.groupValues[1]}[REDACTED]" }
        .replace(labeledSecret) { "${it.groupValues[1]}=[REDACTED]" }
}
