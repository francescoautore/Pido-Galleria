package it.pidogalleria.app

import java.math.BigInteger
import java.text.Normalizer
import java.util.Locale

/**
 * Riconosce, dal testo letto in un'immagine, password e accessi, dati di account, documenti
 * d'identità e dati di carte o conti. Prende solo i casi chiari: una schermata di accesso vuota
 * ("Inserisci la password") non basta, serve un valore vero accanto all'etichetta.
 */
internal object SensitiveDetector {
    enum class Category(val label: String) {
        PASSWORD("Password e accessi"),
        ACCOUNT("Dati di account"),
        DOCUMENT("Documenti"),
        CARD("Carte e conti")
    }

    data class Credential(val service: String, val user: String, val password: String)
    data class Analysis(val category: Category?, val reasons: List<String>, val credentials: List<Credential>)

    private val PASSWORD_LABEL = Regex(
        "^\\s*(?:la\\s+tua\\s+|your\\s+|nuova\\s+|new\\s+)?(password\\s+(?:del\\s+)?wi-?fi|wi-?fi\\s+password|chiave\\s+(?:di\\s+rete\\s+)?wi-?fi|password|passwd|passw|pass|pwd|psw|pw|parola\\s+d.ordine|parola\\s+chiave|codice\\s+di\\s+accesso|codice\\s+segreto|passcode|pin)\\b\\s*[:=\\-–>]?\\s*(.*)$"
    )
    private val USER_LABEL = Regex(
        "^\\s*(?:il\\s+tuo\\s+|your\\s+)?(username|user\\s*name|nome\\s+utente|utente|user|login|e-?mail|indirizzo\\s+e-?mail|email\\s+address|account|id\\s+utente|user\\s*id|codice\\s+cliente|codice\\s+utente|numero\\s+cliente|apple\\s+id|id\\s+apple|ssid|nome\\s+rete)\\b\\s*[:=\\-–>]?\\s*(.*)$"
    )
    private val SERVICE_LABEL = Regex("^\\s*(sito|sito\\s+web|site|website|servizio|service|app|portale|url|link)\\b\\s*[:=\\-–>]?\\s*(.+)$")
    private val DOMAIN = Regex("\\b((?:[a-z0-9-]+\\.)+(?:com|it|net|org|eu|io|app|gov|edu|info|de|fr|es|uk|me|tv|co))\\b")
    private val EMAIL = Regex("[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}")
    private val PLACEHOLDER = Regex(
        "^(inserisci|inserire|digita|scrivi|immetti|enter|type|your|la\\s+tua|il\\s+tuo|password\\s+dimenticata|dimenticat|hai\\s+dimenticato|forgot|mostra|show|nascondi|hide|accedi|login|sign|registrati|ricorda|remember|conferma|confirm|almeno|at\\s+least|minimo|obbligatori|required|errat|sbagliat|non\\s|not\\s|modific|cambia|change|reset|reimposta|salv|gestisci|manage|e\\s+sicurezza|and\\s+security|richiest|deve|must|attiv|disattiv|on$|off$|e\\s+account|e\\s+password|impostazioni|settings)"
    )
    private val BACKUP_CODES = listOf(
        "codici di backup", "backup codes", "codici di recupero", "recovery codes", "recovery code", "frase di recupero",
        "seed phrase", "recovery phrase", "chiave di recupero", "recovery key", "secret recovery", "private key", "chiave privata"
    )
    private val STRONG_DOCUMENT = listOf(
        "carta d'identita", "carta di identita", "carta identita", "identity card", "carte d'identite", "passaporto", "passport",
        "patente di guida", "driving licence", "driving license", "tessera sanitaria", "permesso di soggiorno", "residence permit",
        "codice fiscale", "tessera elettorale", "documento di identita", "identity document"
    )
    private val WEAK_DOCUMENT = listOf(
        "repubblica italiana", "ministero dell'interno", "comune di", "cognome", "surname", "given names", "luogo di nascita",
        "data di nascita", "date of birth", "place of birth", "scadenza", "expiry", "rilasciat", "nazionalita", "nationality",
        "sesso", "statura", "cittadinanza", "residenza", "numero documento", "document no"
    )
    private val CARD_WORDS = listOf("visa", "mastercard", "maestro", "american express", "amex", "postepay", "carta di credito", "credit card", "debit", "cvv", "cvc", "scadenza", "valid thru", "exp")
    private val CODICE_FISCALE = Regex("\\b[a-z]{6}\\d{2}[a-z]\\d{2}[a-z]\\d{3}[a-z]\\b")
    private val MRZ = Regex("[a-z0-9<]{10,}<<[a-z0-9<]{5,}")
    private val IBAN = Regex("\\b([a-z]{2}\\d{2}(?:\\s?[a-z0-9]{4}){3,7}(?:\\s?[a-z0-9]{1,4})?)\\b")
    private val CARD_NUMBER = Regex("\\b(?:\\d[ -]?){13,19}\\b")

    fun analyze(rows: List<String>, fileName: String): Analysis {
        val lines = rows.map { normalize(it) }.filter { it.isNotBlank() }
        val text = lines.joinToString("\n")
        val reasons = mutableListOf<String>()

        val credentials = extractCredentials(rows, lines, fileName)
        val backup = BACKUP_CODES.firstOrNull { it in text }
        if (credentials.any { it.password.isNotEmpty() } || backup != null) {
            if (credentials.any { it.password.isNotEmpty() }) reasons += "password visibile"
            if (backup != null) reasons += backup
            return Analysis(Category.PASSWORD, reasons, credentials)
        }

        val strong = STRONG_DOCUMENT.filter { it in text }
        val weak = WEAK_DOCUMENT.filter { it in text }
        val fiscalCode = CODICE_FISCALE.containsMatchIn(text)
        val mrz = MRZ.containsMatchIn(text)
        if (mrz || (strong.isNotEmpty() && (weak.size >= 2 || fiscalCode)) || (fiscalCode && weak.size >= 2)) {
            reasons += (strong + listOfNotNull("codice fiscale".takeIf { fiscalCode }, "zona MRZ".takeIf { mrz })).distinct()
            return Analysis(Category.DOCUMENT, reasons, credentials)
        }

        val iban = IBAN.findAll(text).map { it.value.replace(" ", "") }.firstOrNull { isValidIban(it) }
        val card = CARD_NUMBER.findAll(text).map { it.value.filter(Char::isDigit) }.firstOrNull { it.length in 13..19 && luhn(it) }
        if (iban != null || (card != null && CARD_WORDS.any { it in text })) {
            if (iban != null) reasons += "IBAN"
            if (card != null) reasons += "numero di carta"
            return Analysis(Category.CARD, reasons, credentials)
        }

        // Dati di account: almeno due valori (utente, e-mail, codice cliente…) con le loro etichette.
        val users = credentials.map { it.user }.filter { it.isNotEmpty() }
        val identifier = users.any { value -> '@' in value || value.any(Char::isDigit) }
        val accountWords = listOf("credenziali", "credentials", "dati di accesso", "dati account", "il tuo account", "your account").any { it in text }
        if (identifier && (users.size >= 2 || accountWords)) {
            reasons += "dati di account"
            return Analysis(Category.ACCOUNT, reasons, credentials)
        }
        return Analysis(null, emptyList(), emptyList())
    }

    /** Coppie utente/password con il servizio a cui si riferiscono. */
    private fun extractCredentials(original: List<String>, lines: List<String>, fileName: String): List<Credential> {
        val service = findService(original, lines, fileName)
        val result = mutableListOf<Credential>()
        var pendingUser = ""
        fun valueAfter(index: Int, inline: String, isPassword: Boolean, label: String): String {
            val fromNextLine = inline.isBlank()
            // Etichette generiche ("account", "login", "utente") solo con il valore sulla stessa riga.
            if (fromNextLine && label.trim() in setOf("account", "login", "user", "utente", "pass", "pw")) return ""
            val candidate = inline.trim().ifEmpty {
                lines.getOrNull(index + 1)?.takeIf { next -> !PASSWORD_LABEL.matches(next) && !USER_LABEL.matches(next) }.orEmpty()
            }
            // Dalla riga sotto si accetta solo un valore "secco" (una parola), non una frase dell'interfaccia.
            if (fromNextLine && candidate.trim().contains(' ') && !EMAIL.containsMatchIn(candidate)) return ""
            val value = cleanValue(candidate, isPassword, originalOf(original, lines, candidate))
            if (!isPassword || value.isEmpty()) return value
            val isPin = label.trim() == "pin" || label.contains("passcode")
            return when {
                isPin -> value.takeIf { it.all(Char::isDigit) && it.length in 4..8 }.orEmpty()
                // Una password chiara ha almeno una cifra, un simbolo o una maiuscola interna.
                value.any { it.isDigit() } || value.any { !it.isLetterOrDigit() } || value.drop(1).any { it.isUpperCase() } -> value
                else -> ""
            }
        }
        lines.forEachIndexed { index, line ->
            PASSWORD_LABEL.matchEntire(line)?.let { match ->
                val value = valueAfter(index, match.groupValues[2], isPassword = true, label = match.groupValues[1])
                if (value.isNotEmpty()) {
                    result += Credential(service, pendingUser, value)
                    pendingUser = ""
                }
                return@forEachIndexed
            }
            USER_LABEL.matchEntire(line)?.let { match ->
                val value = valueAfter(index, match.groupValues[2], isPassword = false, label = match.groupValues[1])
                if (value.isNotEmpty()) {
                    if (pendingUser.isNotEmpty()) result += Credential(service, pendingUser, "")
                    pendingUser = value
                }
            }
        }
        if (pendingUser.isNotEmpty()) result += Credential(service, pendingUser, "")
        // Un'e-mail senza etichetta vicino a una password senza utente.
        if (result.any { it.password.isNotEmpty() && it.user.isEmpty() }) {
            val email = EMAIL.find(lines.joinToString("\n"))?.value
            if (email != null) {
                val index = result.indexOfFirst { it.password.isNotEmpty() && it.user.isEmpty() }
                result[index] = result[index].copy(user = email)
            }
        }
        return result.distinct()
    }

    /** Il valore va preso dal testo originale: le password distinguono maiuscole e minuscole. */
    private fun originalOf(original: List<String>, lines: List<String>, normalizedValue: String): String {
        if (normalizedValue.isEmpty()) return ""
        original.forEach { row ->
            val normalizedRow = normalize(row)
            val at = normalizedRow.indexOf(normalizedValue)
            if (at >= 0 && normalizedRow.length == row.length) return row.substring(at, at + normalizedValue.length)
        }
        return normalizedValue
    }

    private fun cleanValue(normalized: String, isPassword: Boolean, original: String): String {
        val value = original.trim().trim(':', '=', '-', '–', '>', '"', '\'', '“', '”').trim()
        val lower = normalized.trim().trim(':', '=', '-', '–', '>', '"', '\'').trim()
        if (value.isEmpty() || PLACEHOLDER.containsMatchIn(lower)) return ""
        // Puntini o asterischi: password nascosta, non c'è nulla da leggere.
        if (value.all { it == '•' || it == '*' || it == '●' || it == '·' || it == '.' || it.isWhitespace() }) return ""
        if (!value.any { it.isLetterOrDigit() }) return ""
        return if (isPassword) {
            // Le password non hanno spazi: si prende il primo pezzo.
            value.split(Regex("\\s+")).first().takeIf { it.length in 3..64 }.orEmpty()
        } else {
            value.take(80).takeIf { it.length >= 3 }.orEmpty()
        }
    }

    private fun findService(original: List<String>, lines: List<String>, fileName: String): String {
        lines.forEach { line -> SERVICE_LABEL.matchEntire(line)?.let { return originalOf(original, lines, it.groupValues[2].trim()).take(60) } }
        lines.forEach { line ->
            DOMAIN.findAll(line).map { it.value }.firstOrNull { domain -> !EMAIL.containsMatchIn(line) || !line.contains("@$domain") }
                ?.let { return it.removePrefix("www.") }
        }
        val first = lines.firstOrNull { line ->
            line.length in 2..30 && !PASSWORD_LABEL.matches(line) && !USER_LABEL.matches(line) && line.any(Char::isLetter) &&
                !Regex("^\\d{1,2}[:.]\\d{2}").containsMatchIn(line)
        }
        return first?.let { originalOf(original, lines, it) } ?: fileName.substringBeforeLast('.')
    }

    fun normalize(text: String): String {
        // Toglie gli accenti senza cambiare la lunghezza della riga (serve per ritrovare il valore originale).
        val stripped = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        val result = if (stripped.length == text.length) stripped else text
        return result.lowercase(Locale.ROOT).replace('’', '\'')
    }

    private fun luhn(number: String): Boolean {
        if (number.toSet().size == 1) return false
        var sum = 0
        number.reversed().forEachIndexed { index, char ->
            var digit = char - '0'
            if (index % 2 == 1) {
                digit *= 2
                if (digit > 9) digit -= 9
            }
            sum += digit
        }
        return sum % 10 == 0
    }

    private fun isValidIban(value: String): Boolean {
        val iban = value.uppercase(Locale.ROOT)
        if (iban.length !in 15..34 || !iban.all { it.isLetterOrDigit() }) return false
        val rearranged = iban.substring(4) + iban.substring(0, 4)
        val numeric = buildString { rearranged.forEach { if (it.isDigit()) append(it) else append(it - 'A' + 10) } }
        return runCatching { BigInteger(numeric).mod(BigInteger.valueOf(97)) == BigInteger.ONE }.getOrDefault(false)
    }
}
