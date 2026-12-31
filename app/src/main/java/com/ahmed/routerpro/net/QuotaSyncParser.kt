package com.ahmed.routerpro.net

import org.json.JSONObject
import org.json.JSONTokener
import java.util.Calendar
import java.util.Locale
import kotlin.math.round

data class IspPortal(
    val id: String,
    val label: String,
    val url: String
)

data class ParsedQuota(
    val totalGb: Double,
    val usedGb: Double,
    val remainingGb: Double,
    val renewalDay: Int?,
    val renewalDateText: String,
    val planName: String,
    val isRatioAmbiguous: Boolean = false,
    val confidenceNote: String = ""
)

object QuotaSyncParser {

    val ispPortals = listOf(
        IspPortal(id = "WE", label = "WE", url = "https://my.te.eg"),
        IspPortal(id = "Vodafone", label = "فودافون", url = "https://web.vodafone.com.eg"),
        IspPortal(id = "Orange", label = "أورانج", url = "https://www.orange.eg"),
        IspPortal(id = "e&", label = "e& اتصالات", url = "https://www.etisalat.eg")
    )

    fun portalById(id: String): IspPortal {
        return ispPortals.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: ispPortals.first()
    }

    fun detectIspIdFromUrl(url: String): String? {
        val u = url.lowercase(Locale.US)
        return when {
            u.contains("te.eg") -> "WE"
            u.contains("vodafone.com.eg") -> "Vodafone"
            u.contains("orange.eg") -> "Orange"
            u.contains("etisalat.eg") || u.contains("eand.com.eg") -> "e&"
            else -> null
        }
    }

    /**
     * سكريبت استخراج محلي آمن يقرأ النص الظاهر فقط (مع Shadow DOM و iframes من نفس النطاق).
     * لا يقرأ أو يرسل أي كلمات مرور إطلاقاً.
     */
    val extractionJs: String = """
        (function() {
          try {
            var parts = [];
            function collectText(root, depth) {
              if (!root || depth > 4) return;
              try {
                var t = root.innerText || root.textContent || '';
                if (t && t.length > 0) parts.push(t);
              } catch (e) {}
              try {
                var els = root.querySelectorAll ? root.querySelectorAll('*') : [];
                var limit = Math.min(els.length, 600);
                for (var i = 0; i < limit; i++) {
                  if (els[i].shadowRoot) {
                    collectText(els[i].shadowRoot, depth + 1);
                  }
                }
              } catch (e) {}
            }
            collectText(document.body, 0);
            var frames = document.querySelectorAll('iframe');
            for (var f = 0; f < frames.length; f++) {
              try {
                if (frames[f].contentDocument && frames[f].contentDocument.body) {
                  collectText(frames[f].contentDocument.body, 1);
                }
              } catch (e) {}
            }
            var pw = document.querySelector('input[type="password"]');
            var hasVisiblePw = false;
            if (pw) {
              var rect = pw.getBoundingClientRect();
              hasVisiblePw = (rect.width > 0 && rect.height > 0);
            }
            var combined = parts.join('\n').slice(0, 60000);
            return JSON.stringify({
              url: String(window.location.href || ''),
              title: String(document.title || ''),
              isLogin: hasVisiblePw,
              text: combined
            });
          } catch (err) {
            return JSON.stringify({ url: '', title: '', isLogin: false, text: '', error: String(err) });
          }
        })();
    """.trimIndent()

    fun unwrapJsJson(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val parsed = JSONTokener(raw).nextValue()
            when (parsed) {
                is String -> JSONObject(parsed)
                is JSONObject -> parsed
                else -> null
            }
        }.getOrNull()
    }

    private const val NUM_PART = """(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:[.,]\d{1,2})?)"""
    private const val UNIT_PART = """(جيجا\s*بايت|جيجابايت|جيجا|ج\.ب|gb|gigabytes?|ميجا\s*بايت|ميجابايت|ميجا|م\.ب|mb|megabytes?)"""
    private const val UNIT_END = """(?![a-zA-Z\u0621-\u064A])"""
    private const val NUM_UNIT = """$NUM_PART\s*$UNIT_PART$UNIT_END"""

    private val remainingBeforeRegex = Regex(
        """(?:المتبقي|متبقي|الباقي|باقي\s*لك|الرصيد\s*المتبقي|متاح|remaining|left|available)(?:\s+(?:لك|من\s*باقتك|من\s*الباقة|الآن|الرصيد|your|quota|balance|data|is)){0,2}[\s:•\-–—|\n]{0,28}$NUM_UNIT""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val remainingAfterRegex = Regex(
        """$NUM_UNIT[\s:•\-–—|\n]{0,18}(?:متبقي|المتبقي|الباقي|متاح|remaining|left|available)""",
        setOf(RegexOption.IGNORE_CASE)
    )

    private val usedBeforeRegex = Regex(
        """(?:المستهلك|مستهلك|الاستهلاك|تم\s*استهلاك|consumed|used)(?:\s+(?:حتى\s*الآن|من\s*باقتك|من\s*الباقة|data|quota|so\s*far|is)){0,2}[\s:•\-–—|\n]{0,28}$NUM_UNIT""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val usedAfterRegex = Regex(
        """$NUM_UNIT[\s:•\-–—|\n]{0,18}(?:مستهلك|المستهلك|استهلاك|consumed|used)""",
        setOf(RegexOption.IGNORE_CASE)
    )

    private val totalBeforeRegex = Regex(
        """(?:إجمالي\s*الباقة|اجمالي\s*الباقة|الإجمالي|إجمالي|سعة\s*الباقة|الباقة\s*الأساسية|باقتك\s*الحالية|الباقة\s*الحالية|total(?:\s*(?:quota|package|allowance|data))?|current\s*(?:package|plan)|package\s*size|monthly\s*quota)[\s:•\-–—|\n]{0,28}$NUM_UNIT""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val totalAfterRegex = Regex(
        """$NUM_UNIT[\s:•\-–—|\n]{0,18}(?:إجمالي|اجمالي|total|monthly\s*quota)""",
        setOf(RegexOption.IGNORE_CASE)
    )

    private val ratioRegex = Regex(
        """$NUM_PART\s*(جيجا\s*بايت|جيجابايت|جيجا|ج\.ب|gb|gigabytes?|ميجا\s*بايت|ميجابايت|ميجا|م\.ب|mb|megabytes?)?\s*(?:/|من\s*أصل|من\s*اصل|من\s*إجمالي|من\s*اجمالي|من|of)\s*$NUM_UNIT""",
        setOf(RegexOption.IGNORE_CASE)
    )

    private val planNameRegex = Regex(
        """((?:سوبر|ميجا|ألترا|الترا|ماكس|باقة|super|mega|ultra|max|dsl)\s*(?:هوم|home|\+)?\s*\d{2,4}\s*(?:جيجا|gb)?)""",
        setOf(RegexOption.IGNORE_CASE)
    )

    private val renewalContextRegex = Regex(
        """(?:تاريخ\s*التجديد|موعد\s*التجديد|التجديد|تجدد\s*في|يتجدد|تاريخ\s*الانتهاء|ينتهي\s*في|صالح\s*حتى|renew(?:al)?(?:\s*date)?|renews?\s*on|expir(?:es?|y|ation)(?:\s*(?:date|on))?|next\s*bill|cycle\s*end)[\s:•\-–—|\n]{0,24}([^\n]{3,36})""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val isoDateRegex = Regex("""(\d{4})[-/](\d{1,2})[-/](\d{1,2})""")
    private val dmyDateRegex = Regex("""(\d{1,2})[-/](\d{1,2})[-/](\d{2,4})""")
    private val dayMonthRegex = Regex(
        """(\d{1,2})\s+(يناير|فبراير|مارس|إبريل|ابريل|أبريل|مايو|يونيو|يوليو|أغسطس|اغسطس|سبتمبر|أكتوبر|اكتوبر|نوفمبر|ديسمبر|jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val monthDayRegex = Regex(
        """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\s+(\d{1,2})""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val daysLeftRegex = Regex(
        """(?:باقي|يتبقى|متبقي|خلال|تنتهي\s*خلال|تجدد\s*خلال)\s*(\d{1,2})\s*(?:يوم|أيام|ايام)|(\d{1,2})\s*days?\s*(?:left|remaining)|(?:renews?|expires?)\s*in\s*(\d{1,2})\s*days?""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val dualDaysLeftRegex = Regex("""(?:باقي|يتبقى|متبقي|خلال)\s*(?:يومان|يومين)""")

    private val avoidForUsed = listOf("متبقي", "المتبقي", "الباقي", "متاح", "remaining", "left", "available")
    private val avoidForRemaining = listOf("مستهلك", "المستهلك", "استهلاك", "used", "consumed")
    private val avoidForTotal = listOf("إضاف", "اضاف", "هدية", "هديه", "مجان", "extra", "add-on", "addon", "bonus", "gift")

    fun parse(rawText: String, fallbackTotalGb: Double = 140.0): ParsedQuota? {
        if (rawText.isBlank()) return null
        val text = normalizeText(rawText)

        var remaining = findLabeled(text, remainingBeforeRegex, remainingAfterRegex, avoidForRemaining, 0.0)
        var used = findLabeled(text, usedBeforeRegex, usedAfterRegex, avoidForUsed, 0.0)
        var total = findLabeled(text, totalBeforeRegex, totalAfterRegex, avoidForTotal, 1.0)
        var isRatioAmbiguous = false

        val ratioMatch = findBestRatio(text)
        if (ratioMatch != null) {
            val (firstGb, secondGb, ctxHint) = ratioMatch
            if (total == null) total = secondGb
            if (remaining == null && used == null) {
                when (ctxHint) {
                    "used" -> used = firstGb
                    "remaining" -> remaining = firstGb
                    else -> {
                        remaining = firstGb
                        isRatioAmbiguous = true
                    }
                }
            } else if (remaining != null && used == null && ctxHint == "used") {
                used = firstGb
            } else if (used != null && remaining == null && ctxHint == "remaining") {
                remaining = firstGb
            }
        }

        if (remaining == null && used == null) return null

        var confidenceNote = ""
        val finalTotal: Double
        val finalRemain: Double
        val finalUsed: Double

        when {
            total != null && remaining != null -> {
                finalTotal = maxOf(total, remaining)
                finalRemain = remaining
                finalUsed = (finalTotal - finalRemain).coerceAtLeast(0.0)
            }
            total != null && used != null -> {
                finalTotal = maxOf(total, used)
                finalUsed = used
                finalRemain = (finalTotal - finalUsed).coerceAtLeast(0.0)
            }
            remaining != null && used != null -> {
                finalRemain = remaining
                finalUsed = used
                finalTotal = (remaining + used).coerceAtLeast(1.0)
            }
            remaining != null -> {
                finalRemain = remaining
                finalTotal = maxOf(fallbackTotalGb.takeIf { it >= 1.0 } ?: 140.0, remaining)
                finalUsed = (finalTotal - finalRemain).coerceAtLeast(0.0)
                confidenceNote = "تحقق من سعة الباقة الإجمالية"
            }
            else -> {
                val u = used ?: return null
                finalUsed = u
                finalTotal = maxOf(fallbackTotalGb.takeIf { it >= 1.0 } ?: 140.0, u)
                finalRemain = (finalTotal - finalUsed).coerceAtLeast(0.0)
                confidenceNote = "تحقق من سعة الباقة الإجمالية"
            }
        }

        if (finalTotal !in 1.0..5000.0) return null

        if (isRatioAmbiguous) {
            confidenceNote = "لو القيمة الأولى هي المستهلك اضغط زر التبديل بالأسفل"
        }

        val (renewalDay, renewalDateText) = extractRenewal(text)
        val roundedTotal = round2(finalTotal)
        val roundedRemain = round2(finalRemain)
        val roundedUsed = round2((roundedTotal - roundedRemain).coerceAtLeast(0.0))

        val planName = planNameRegex.find(text)?.groupValues?.getOrNull(1)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(28)
            ?: "باقة ${formatCleanGb(roundedTotal)} جيجا"

        return ParsedQuota(
            totalGb = roundedTotal,
            usedGb = roundedUsed,
            remainingGb = roundedRemain,
            renewalDay = renewalDay,
            renewalDateText = renewalDateText,
            planName = planName,
            isRatioAmbiguous = isRatioAmbiguous,
            confidenceNote = confidenceNote
        )
    }

    private fun findLabeled(
        text: String,
        beforeRegex: Regex,
        afterRegex: Regex,
        avoidWords: List<String>,
        minValue: Double
    ): Double? {
        for (m in beforeRegex.findAll(text)) {
            val valGb = toGb(m.groupValues[1], m.groupValues[2]) ?: continue
            if (valGb !in minValue..5000.0) continue
            val snippet = m.value.lowercase(Locale.US)
            if (avoidWords.any { snippet.contains(it) }) continue
            return valGb
        }
        for (m in afterRegex.findAll(text)) {
            val valGb = toGb(m.groupValues[1], m.groupValues[2]) ?: continue
            if (valGb !in minValue..5000.0) continue
            val beforeCtx = text.substring((m.range.first - 22).coerceAtLeast(0), m.range.first).lowercase(Locale.US)
            if (avoidWords.any { beforeCtx.contains(it) }) continue
            return valGb
        }
        return null
    }

    private data class RatioHit(val firstGb: Double, val secondGb: Double, val hint: String)

    private fun findBestRatio(text: String): RatioHit? {
        for (m in ratioRegex.findAll(text)) {
            val u2 = m.groupValues[4]
            val u1 = m.groupValues[2].ifBlank { u2 }
            val firstGb = toGb(m.groupValues[1], u1) ?: continue
            val secondGb = toGb(m.groupValues[3], u2) ?: continue
            if (secondGb !in 1.0..5000.0 || firstGb !in 0.0..(secondGb * 1.15)) continue
            val beforeCtx = text.substring((m.range.first - 32).coerceAtLeast(0), m.range.first).lowercase(Locale.US)
            val afterCtx = text.substring(m.range.last + 1, (m.range.last + 22).coerceAtMost(text.length)).lowercase(Locale.US)
            val ctx = "$beforeCtx $afterCtx"
            val hint = when {
                avoidForRemaining.any { ctx.contains(it) } -> "used"
                avoidForUsed.any { ctx.contains(it) } -> "remaining"
                else -> ""
            }
            return RatioHit(firstGb, secondGb, hint)
        }
        return null
    }

    private fun extractRenewal(text: String): Pair<Int?, String> {
        for (ctxMatch in renewalContextRegex.findAll(text)) {
            val snippet = ctxMatch.groupValues[1]
            isoDateRegex.find(snippet)?.let { d ->
                val y = d.groupValues[1].toIntOrNull()
                val m = d.groupValues[2].toIntOrNull()
                val day = d.groupValues[3].toIntOrNull()
                if (y != null && m in 1..12 && day in 1..31) {
                    return day to String.format(Locale.US, "%02d/%02d/%04d", day, m, y)
                }
            }
            dmyDateRegex.find(snippet)?.let { d ->
                var day = d.groupValues[1].toIntOrNull() ?: return@let
                var month = d.groupValues[2].toIntOrNull() ?: return@let
                val rawYear = d.groupValues[3].toIntOrNull() ?: return@let
                val year = if (rawYear < 100) 2000 + rawYear else rawYear
                if (month > 12 && day in 1..12) {
                    val tmp = day; day = month; month = tmp
                }
                if (month in 1..12 && day in 1..31) {
                    return day to String.format(Locale.US, "%02d/%02d/%04d", day, month, year)
                }
            }
            dayMonthRegex.find(snippet)?.let { d ->
                val day = d.groupValues[1].toIntOrNull()
                val month = monthNameToNumber(d.groupValues[2])
                if (day in 1..31 && month != null) {
                    val year = Calendar.getInstance().get(Calendar.YEAR)
                    return day to String.format(Locale.US, "%02d/%02d/%04d", day, month, year)
                }
            }
            monthDayRegex.find(snippet)?.let { d ->
                val month = monthNameToNumber(d.groupValues[1])
                val day = d.groupValues[2].toIntOrNull()
                if (day in 1..31 && month != null) {
                    val year = Calendar.getInstance().get(Calendar.YEAR)
                    return day to String.format(Locale.US, "%02d/%02d/%04d", day, month, year)
                }
            }
        }

        val daysLeft = daysLeftRegex.find(text)?.let { m ->
            (m.groupValues[1].ifBlank { m.groupValues[2].ifBlank { m.groupValues[3] } }).toIntOrNull()
        } ?: if (dualDaysLeftRegex.containsMatchIn(text)) 2 else null

        if (daysLeft != null && daysLeft in 0..31) {
            val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, daysLeft) }
            val day = cal.get(Calendar.DAY_OF_MONTH)
            val month = cal.get(Calendar.MONTH) + 1
            val year = cal.get(Calendar.YEAR)
            return day to String.format(Locale.US, "%02d/%02d/%04d", day, month, year)
        }

        return null to ""
    }

    private fun monthNameToNumber(raw: String): Int? {
        val m = raw.lowercase(Locale.US)
        return when {
            m.startsWith("يناير") || m.startsWith("jan") -> 1
            m.startsWith("فبراير") || m.startsWith("feb") -> 2
            m.startsWith("مارس") || m.startsWith("mar") -> 3
            m.startsWith("إبريل") || m.startsWith("ابريل") || m.startsWith("أبريل") || m.startsWith("apr") -> 4
            m.startsWith("مايو") || m == "may" -> 5
            m.startsWith("يونيو") || m.startsWith("jun") -> 6
            m.startsWith("يوليو") || m.startsWith("jul") -> 7
            m.startsWith("أغسطس") || m.startsWith("اغسطس") || m.startsWith("aug") -> 8
            m.startsWith("سبتمبر") || m.startsWith("sep") -> 9
            m.startsWith("أكتوبر") || m.startsWith("اكتوبر") || m.startsWith("oct") -> 10
            m.startsWith("نوفمبر") || m.startsWith("nov") -> 11
            m.startsWith("ديسمبر") || m.startsWith("dec") -> 12
            else -> null
        }
    }

    private fun toGb(rawNumber: String, rawUnit: String): Double? {
        val value = parseNumber(rawNumber) ?: return null
        val u = rawUnit.lowercase(Locale.US)
        return if (u.contains("ميجا") || u.contains("م.ب") || u.contains("mb") || u.contains("mega")) {
            value / 1024.0
        } else {
            value
        }
    }

    private fun parseNumber(raw: String): Double? {
        val clean = raw.trim()
        val normalized = when {
            clean.contains(',') && clean.contains('.') -> clean.replace(",", "")
            clean.contains(',') -> {
                val afterComma = clean.substringAfterLast(',')
                if (afterComma.length == 3) clean.replace(",", "") else clean.replace(',', '.')
            }
            else -> clean
        }
        return normalized.toDoubleOrNull()
    }

    private fun normalizeText(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val mapped = when (ch) {
                in '٠'..'٩' -> '0' + (ch - '٠')
                in '۰'..'۹' -> '0' + (ch - '۰')
                '٫' -> '.'
                '٬' -> ','
                '\u00A0' -> ' '
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString().replace(Regex("[ \\t]+"), " ")
    }

    fun round2(v: Double): Double = round(v * 100.0) / 100.0

    fun formatCleanGb(v: Double): String {
        val r = round2(v)
        return if (r == round(r)) r.toInt().toString() else String.format(Locale.US, "%.2f", r).trimEnd('0').trimEnd('.')
    }
}
